// @ts-check
/**
 * Session title generation service.
 * Generates AI titles for sessions using Claude CLI spawning.
 * Follows CLI's generate_session_title flow but runs independently in ai-bridge.
 */

import { appendFile, mkdir, access, open as fsOpen, stat as fsStat, readFile } from 'fs/promises';
import { join, basename } from 'path';
import { spawn } from 'child_process';
import { setupApiKey, loadClaudeSettings, buildCliEnv } from '../config/api-config.js';
import { resolveModelFromSettings } from '../utils/model-utils.js';
import { getClaudeDir, getCodemossDir } from '../utils/path-utils.js';
import { getClaudeCliPathOverride } from '../utils/claude-cli-path.js';
import { isWindowsCmdShim } from '../utils/cli-path.js';
import { appendBounded } from '../utils/bounded-buffer.js';
import { pathToFileURL } from 'node:url';

const DEFAULT_HAIKU_MODEL = 'claude-haiku-4-5-20251001';
const MAX_CONVERSATION_TEXT = 1000;
const MAX_SANITIZED_LENGTH = 200;
// Aligns with Java HistoryDeleteService.SESSION_ID_PATTERN — alphanumeric,
// dot, dash, underscore. Defeats path-traversal payloads in upstream payloads.
const SESSION_ID_PATTERN = /^[A-Za-z0-9._-]+$/;
// Safety net for Haiku calls — avoids hung requests holding bridge resources.
const HAIKU_API_TIMEOUT_MS = 15000;
// 标题本应是短文本:stdout 累积到此上限即停,异常 CLI 持续输出也不在超时窗口内涨数 MB。
const MAX_TITLE_STDOUT_CHARS = 8192;
// stderr 只保留有界滚动 tail 供失败诊断(同 mcp-gateway stdio-client 做法)。
const TITLE_STDERR_TAIL_CHARS = 4096;

// System prompt for the direct API title path (buildSessionTitleRequest).
// The CLI title path (callHaikuApi) embeds its own plain-text variant inline.
const SESSION_TITLE_PROMPT = `Generate a concise title (3-7 words) for this coding session. The title must be in the SAME LANGUAGE as the user's message.

Return JSON: {"title": "..."}

English examples:
{"title": "Fix login button on mobile"}
{"title": "Refactor API error handling"}

Chinese examples:
{"title": "修复登录按钮移动端问题"}
{"title": "重构API错误处理逻辑"}

Bad: {"title": "Code changes"} (too vague)
Bad: {"title": "修复登录按钮在移动设备上不响应的问题"} (too long)`;

/**
 * @param {string | undefined} sessionId
 * @returns {boolean}
 */
function isValidSessionId(sessionId) {
  return typeof sessionId === 'string' && SESSION_ID_PATTERN.test(sessionId);
}

// --- Logging ---
// Title generation runs fire-and-forget after the request completes,
// so activeRequestId is null. Output structured JSON via process.stdout.write
// which the bridge passes through for lines starting with '{'.
// CliSessionTitleService.java handles "title_log" events with appropriate log levels.

/**
 * @param {string} level
 * @param {string} message
 * @returns {void}
 */
function logTitleEvent(level, message) {
  const line = JSON.stringify({
    type: 'daemon',
    event: 'title_log',
    level,
    message
  }) + '\n';
  process.stdout.write(line);
}

/**
 * Emit a title_generated event (protocol type 'daemon' — the literal is part of
 * the Java↔bridge contract and intentionally unchanged) so the Java layer can
 * forward the AI title to the frontend for immediate display in the chat header.
 */
/**
 * @param {string} sessionId
 * @param {string} title
 * @returns {void}
 */
function emitTitleGenerated(sessionId, title) {
  const line = JSON.stringify({
    type: 'daemon',
    event: 'title_generated',
    sessionId,
    title
  }) + '\n';
  process.stdout.write(line);
}

/**
 * Check whether the JSONL session file already contains an ai-title entry.
 * Reads the tail of the file to avoid loading the entire session history.
 * @param {string} sessionFile - Path to the JSONL session file
 * @returns {Promise<boolean>} True if an ai-title entry already exists
 */
async function hasExistingAiTitle(sessionFile) {
  try {
    await access(sessionFile);
    const stat = await fsStat(sessionFile);
    if (stat.size === 0) {
      return false;
    }
    const tailSize = Math.min(stat.size, 4096);
    const fd = await fsOpen(sessionFile, 'r');
    try {
      const buf = Buffer.alloc(tailSize);
      await fd.read(buf, 0, tailSize, stat.size - tailSize);
      const text = buf.toString('utf8');
      // Drop the first segment because it may be a partial line if the read
      // window started mid-line (only safe to parse complete JSONL records).
      const lines = text.split('\n');
      if (stat.size > tailSize) {
        lines.shift();
      }
      for (const line of lines) {
        if (!line) continue;
        try {
          if (JSON.parse(line).type === 'ai-title') {
            return true;
          }
        } catch {
          // Skip non-JSON / partial lines.
        }
      }
      return false;
    } finally {
      await fd.close();
    }
  } catch {
    return false;
  }
}

/**
 * Read the AI title generation toggle from ~/.codemoss/config.json.
 * Defaults to true (enabled) when the config is missing, malformed, or the
 * field is not set, matching the Java CodemossSettingsService default.
 * @returns {Promise<boolean>}
 */
async function isTitleGenerationEnabled() {
  try {
    const configPath = join(getCodemossDir(), 'config.json');
    const text = await readFile(configPath, 'utf8');
    const config = JSON.parse(text);
    if (config && typeof config === 'object' && 'aiTitleGenerationEnabled' in config) {
      return config.aiTitleGenerationEnabled !== false;
    }
    return true;
  } catch {
    return true;
  }
}

// --- Path utilities (matching CLI's sanitizePath logic) ---

/**
 * @param {string} str
 * @returns {number}
 */
function djb2Hash(str) {
  let hash = 0;
  for (let i = 0; i < str.length; i++) {
    hash = ((hash << 5) - hash + str.charCodeAt(i)) | 0;
  }
  return hash;
}

/**
 * @param {string} name
 * @returns {string}
 */
function sanitizePath(name) {
  const sanitized = name.replace(/[^a-zA-Z0-9]/g, '-');
  if (sanitized.length <= MAX_SANITIZED_LENGTH) {
    return sanitized;
  }
  const hash = Math.abs(djb2Hash(name)).toString(36);
  return `${sanitized.slice(0, MAX_SANITIZED_LENGTH)}-${hash}`;
}

/**
 * @param {string} sessionId
 * @param {string | null} [cwd]
 * @returns {string}
 */
function getSessionFilePath(sessionId, cwd) {
  const projectsDir = join(getClaudeDir(), 'projects');
  const sanitizedCwd = sanitizePath(cwd || process.cwd());
  // Use basename as a defensive second layer in case validation is bypassed
  // by future refactors — basename strips any path separators that slip through.
  return join(projectsDir, sanitizedCwd, `${basename(sessionId)}.jsonl`);
}

// --- API ---

/**
 * Resolve the Haiku model ID from settings.json, matching CLI behavior.
 * Uses resolveModelFromSettings which reads settings.env directly,
 * checking ANTHROPIC_DEFAULT_HAIKU_MODEL before falling back to the default.
 * @returns {string} Model ID
 */
function resolveHaikuModel() {
  const settings = loadClaudeSettings();
  return resolveModelFromSettings(DEFAULT_HAIKU_MODEL, settings?.env) || DEFAULT_HAIKU_MODEL;
}

/**
 * Resolve the Claude CLI executable path.
 * @returns {string}
 */
function resolveClaudeCliPath() {
  const override = getClaudeCliPathOverride();
  if (override) return override;

  const envPath = process.env.CLAUDE_CODE_PATH;
  if (envPath && envPath.trim()) return envPath.trim();

  return 'claude';
}

/**
 * Build the one-shot Claude CLI request used for title generation.
 *
 * Keeping this separate from the process lifecycle makes the CLI contract
 * explicit and prevents title generation from drifting away from the normal
 * Claude CLI spawn path.
 *
 * @param {object} params
 * @param {string} params.cliPath
 * @param {string} params.model
 * @param {string} params.prompt
 * @param {string|null|undefined} params.cwd
 * @param {NodeJS.ProcessEnv} [params.env]
 * @returns {{ args: string[], options: import('child_process').SpawnOptionsWithStdioTuple<'ignore', 'pipe', 'pipe'> }}
 */
export function buildTitleCliRequest({ cliPath, model, prompt, cwd, env }) {
  const workingDirectory = typeof cwd === 'string' && cwd.trim() ? cwd : process.cwd();
  const childEnv = {
    ...(env || buildCliEnv()),
    CLAUDE_NO_COLOR: '1',
    NO_COLOR: '1',
    // CLI equivalent of the API path's `thinking: { type: 'disabled' }`: the Haiku
    // alias can be user-mapped to a reasoning model (e.g. DeepSeek via relay), which
    // would otherwise burn the budget on 'thinking' blocks and return an empty title.
    MAX_THINKING_TOKENS: '0',
  };

  return {
    args: [
      '-p', prompt,
      '--output-format', 'text',
      '--model', model,
      '--max-turns', '1',
      '--dangerously-skip-permissions',
    ],
    options: {
      cwd: workingDirectory,
      stdio: ['ignore', 'pipe', 'pipe'],
      env: childEnv,
      detached: process.platform !== 'win32',
      // Windows npm `.cmd`/`.bat` shims cannot be spawned without a shell.
      shell: isWindowsCmdShim(cliPath),
    },
  };
}

/**
 * Call Claude CLI to generate a title.
 * @param {string} userMessage - The user's first message text
 * @param {string|null} cwd - Working directory for the Claude CLI
 * @returns {Promise<string|null>} Generated title or null
 */
async function callHaikuApi(userMessage, cwd) {
  // Synchronize plugin-managed settings into the environment, but let the CLI
  // itself resolve authentication (including CLI login/OAuth and cloud modes).
  setupApiKey();
  const cliPath = resolveClaudeCliPath();
  const model = resolveHaikuModel();
  logTitleEvent('info', 'Calling Claude CLI for title generation, model: ' + model);

  // Build the prompt for title generation. The input may be a single first
  // message or a multi-turn conversation excerpt (regeneration), so the label
  // stays neutral.
  const prompt = `Generate a concise title (3-7 words) for this coding session. The title must be in the SAME LANGUAGE as the user's message.

Conversation:
${userMessage.substring(0, 2000)}

Return ONLY the title text, no JSON formatting, no quotes.`;

  return new Promise((resolve) => {
    const timeoutMs = HAIKU_API_TIMEOUT_MS;
    /** @type {ReturnType<typeof setTimeout> | null} */
    let timeoutId = null;
    let resolved = false;

    const { args, options } = buildTitleCliRequest({
      cliPath,
      model,
      prompt,
      cwd,
    });
    const child = spawn(cliPath, args, options);

    let stdout = '';
    let stderr = '';

    child.stdout?.on('data', (chunk) => {
      // 封顶累积:标题是短文本,超限部分对解析无用;异常 CLI 刷屏不再无界涨内存。
      if (stdout.length >= MAX_TITLE_STDOUT_CHARS) return;
      stdout = (stdout + chunk.toString()).slice(0, MAX_TITLE_STDOUT_CHARS);
    });

    child.stderr?.on('data', (chunk) => {
      // 有界滚动 tail(诊断用),替代无界 +=。
      stderr = appendBounded(stderr, chunk.toString(), TITLE_STDERR_TAIL_CHARS);
    });

    child.on('error', (error) => {
      if (!resolved) {
        resolved = true;
        if (timeoutId) clearTimeout(timeoutId);
        logTitleEvent('error', 'Claude CLI spawn error: ' + (error?.message || String(error)));
        resolve(null);
      }
    });

    child.on('close', (code) => {
      if (!resolved) {
        resolved = true;
        if (timeoutId) clearTimeout(timeoutId);

        if (code !== 0) {
          logTitleEvent('warn', 'Claude CLI exited with code ' + code + ', stderr: ' + stderr.trim().slice(-200));
          resolve(null);
          return;
        }

        const text = stdout.trim();
        if (!text) {
          logTitleEvent('warn', 'Claude CLI returned empty response');
          resolve(null);
          return;
        }

        // Try to parse as JSON first
        try {
          const parsed = JSON.parse(text);
          if (parsed.title && typeof parsed.title === 'string') {
            resolve(parsed.title.trim() || null);
            return;
          }
        } catch {
          // Not JSON, use as plain text
        }

        // Try to extract JSON from text
        const jsonMatch = text.match(/\{[^}]*"title"\s*:\s*"[^"]*"[^}]*\}/);
        if (jsonMatch) {
          try {
            const parsed = JSON.parse(jsonMatch[0]);
            if (parsed.title && typeof parsed.title === 'string') {
              resolve(parsed.title.trim() || null);
              return;
            }
          } catch {
            // fall through
          }
        }

        // Use the text directly as title (strip quotes if present)
        let title = text;
        if (title.startsWith('"') && title.endsWith('"')) {
          title = title.slice(1, -1);
        }
        if (title.startsWith("'") && title.endsWith("'")) {
          title = title.slice(1, -1);
        }

        resolve(title.trim() || null);
      }
    });

    timeoutId = setTimeout(() => {
      if (!resolved) {
        resolved = true;
        child.kill('SIGTERM');
        logTitleEvent('warn', 'Claude CLI call aborted after ' + timeoutMs + 'ms timeout');
        resolve(null);
      }
    }, timeoutMs);
  });
}

/**
 * Build the messages.create() request for title generation.
 * thinking is disabled: the Haiku alias can be user-mapped to a reasoning
 * model (e.g. DeepSeek via relay), which would otherwise burn the 128-token
 * budget on `thinking` blocks and return an empty title.
 * Exposed for tests.
 */
export function buildSessionTitleRequest(model, userMessage) {
  return {
    model,
    max_tokens: 128,
    thinking: { type: 'disabled' },
    messages: [{ role: 'user', content: userMessage }],
    system: SESSION_TITLE_PROMPT,
  };
}

/**
 * Save AI title to the JSONL session file.
 *
 * 落盘(~/.claude/projects/<sanitized-cwd>/<sessionId>.jsonl 追加 ai-title 行)是
 * Claude 会话专属:该 jsonl 由 claude CLI 在轮次中自建。其他 provider 的 sessionId
 * 在该目录没有对应会话文件,若无条件 mkdir+appendFile 会造出只含一行 ai-title 的
 * 孤儿 jsonl —— 被 ClaudeSessionLiteReader 按「文件名即 sessionId」收录成幽灵会话
 * 混进 Claude 历史列表(历史遗留,kimi 首轮即触发)。因此非 claude provider
 * 只经 emitTitleGenerated 下发 UI 标题,不写盘;provider 缺省时同样不写盘
 * (fail-safe:宁可丢一个磁盘标题,不再制造污染)。
 *
 * @param {string} sessionId
 * @param {string} title
 * @param {string|null} cwd
 * @param {string|undefined} provider - 对话 provider id(Java 侧传入);仅 'claude' 落盘
 */
async function saveAiTitle(sessionId, title, cwd, provider) {
  if (provider !== 'claude') {
    emitTitleGenerated(sessionId, title);
    logTitleEvent('info', 'AI title generated (UI-only, provider=' + (provider || 'unknown')
      + '): "' + title + '" for session ' + sessionId);
    return true;
  }
  try {
    const sessionFile = getSessionFilePath(sessionId, cwd);
    const dir = join(sessionFile, '..');

    await mkdir(dir, { recursive: true });

    const entry = {
      type: 'ai-title',
      aiTitle: title,
      sessionId
    };

    await appendFile(sessionFile, JSON.stringify(entry) + '\n', 'utf8');
    logTitleEvent('info', 'Saved AI title: "' + title + '" for session ' + sessionId);

    // Notify the Java layer so it can forward to the frontend for display
    emitTitleGenerated(sessionId, title);
    return true;
  } catch (e) {
    logTitleEvent('error', 'Failed to save AI title: ' + (e instanceof Error ? e.message : String(e)));
    return false;
  }
}

/**
 * Generate and save an AI title for the session.
 * Called when a session turn ends successfully, or on explicit regeneration.
 * Fire-and-forget: errors are logged to IDEA via structured events.
 *
 * @param {string} userMessage - The user's first message text (already extracted)
 * @param {string} sessionId - Session ID
 * @param {string|null} cwd - Working directory
 * @param {string|undefined} [provider] - 对话 provider id;仅 'claude' 落盘 ~/.claude/projects
 * @param {{conversationText?: string, regenerate?: boolean}} [options]
 *   - conversationText: 多轮对话文本;提供时替代 userMessage 作为生成输入(重生成路径)
 *   - regenerate: 显式重生成 → 跳过用户全局开关与已有 ai-title 幂等检查(用户显式覆写意图)
 */
export async function generateSessionTitle(userMessage, sessionId, cwd, provider, options = {}) {
  const { conversationText, regenerate = false } = options;
  const titleInput = (conversationText && conversationText.trim()) || userMessage;
  if (!titleInput || !titleInput.trim() || !sessionId) {
    logTitleEvent('info', 'Skipping title generation: missing conversation input or sessionId');
    // Treat invalid input as "do not retry" — return true so callers don't
    // un-flag titleGenerationAttempted and re-trigger on the next turn.
    return true;
  }

  if (!isValidSessionId(sessionId)) {
    logTitleEvent('warn', 'Skipping title generation: invalid sessionId rejected');
    return true;
  }

  if (!regenerate && !(await isTitleGenerationEnabled())) {
    logTitleEvent('info', 'Skipping title generation: disabled in user settings');
    return true;
  }

  // Defensive: skip if the session already has an AI title (prevents overwrite).
  // The caller guards (!resumeSessionId / !requestedSessionId) normally prevent
  // duplicate calls, but this check protects against edge cases where the guard
  // fails or the session file already has a title from another source.
  // 仅对 claude 有意义(落盘目标即幂等标记);非 claude 不落盘,检查空转。
  // regenerate 路径不受此限:用户显式请求覆写。
  if (!regenerate && provider === 'claude') {
    try {
      const sessionFile = getSessionFilePath(sessionId, cwd);
      if (await hasExistingAiTitle(sessionFile)) {
        logTitleEvent('info', 'Skipping title generation: session already has an AI title');
        return true;
      }
    } catch (e) {
      logTitleEvent('warn', 'Failed to check existing AI title, proceeding: ' + (e instanceof Error ? e.message : String(e)));
    }
  }

  try {
    // Iterate by Unicode code point so we never split a surrogate pair
    // (e.g. CJK extension characters or emoji) when truncating.
    let input = titleInput;
    if (titleInput.length > MAX_CONVERSATION_TEXT) {
      const codePoints = Array.from(titleInput);
      if (codePoints.length > MAX_CONVERSATION_TEXT) {
        input = codePoints.slice(-MAX_CONVERSATION_TEXT).join('');
      }
    }

    const title = await callHaikuApi(input, cwd);
    if (title) {
      // saveAiTitle returning false signals an FS error; don't retry — disk
      // problems are usually persistent and a retry storm helps no one.
      await saveAiTitle(sessionId, title, cwd, provider);
      return true;
    }
    // callHaikuApi returns null for an unavailable CLI or unparseable response.
    // Treat as "already attempted" so the caller does not reset its guard and
    // re-call on the next turn.
    logTitleEvent('info', 'Title generation returned no result for session ' + sessionId);
    return true;
  } catch (e) {
    // Thrown errors come from the CLI / network layer and are typically
    // transient — return false so callers may reset their guard and retry.
    logTitleEvent('error', 'Title generation failed: ' + (e instanceof Error ? e.message : String(e)));
    return false;
  }
}

/**
 * 读取整个 stdin 流为 UTF-8 字符串(与 prompt-enhancer.js 同一模式)。
 * @returns {Promise<string>}
 */
async function readStdin() {
  return new Promise((resolve, reject) => {
    let data = '';
    process.stdin.setEncoding('utf8');
    process.stdin.on('data', (/** @type {string} */ chunk) => {
      data += chunk;
    });
    process.stdin.on('end', () => {
      resolve(data);
    });
    process.stdin.on('error', reject);
  });
}

/**
 * 独立可执行入口:供 CLI 模式由 Java 侧以一次性子进程调用(双重角色,仿 prompt-enhancer.js)。
 *
 * 会话内路径(message-sender.js)通过 import 直接调
 * generateSessionTitle,不会触发此 main —— 由 import.meta.url 守卫隔离。
 *
 * stdin: { userMessage?, sessionId, cwd?, provider?, conversationText?, regenerate? }
 *         userMessage 为首轮用户消息(自动标题路径);conversationText 提供时替代
 *         userMessage 作为生成输入(重生成路径),regenerate=true 时跳过用户开关与
 *         已有标题幂等检查。provider 为对话 provider id(CliSessionTitleService 传
 *         state.getProvider());仅 'claude' 会把 ai-title 落盘 ~/.claude/projects,
 *         其余只下发 UI 标题。
 * stdout: generateSessionTitle 内部经 emitTitleGenerated 写出 title_generated 事件行
 *         ({type:'daemon'} 为前后端契约字面量,保留不变),
 *         Java 侧 PromptEnhancerProcessRunner 的 lineHandler 解析该行并下发 SESSION_TITLE。
 *
 * @returns {Promise<void>}
 */
async function main() {
  try {
    const input = await readStdin();
    const data = JSON.parse(input);
    const { userMessage, sessionId, cwd, provider, conversationText, regenerate } = data;
    await generateSessionTitle(userMessage, sessionId, cwd, provider, { conversationText, regenerate });
    process.exit(0);
  } catch (error) {
    logTitleEvent('error', 'CLI title generation main failed: '
      + (error instanceof Error ? error.message : String(error)));
    process.exit(1);
  }
}

if (process.argv[1] && import.meta.url === pathToFileURL(process.argv[1]).href) {
  main();
}
