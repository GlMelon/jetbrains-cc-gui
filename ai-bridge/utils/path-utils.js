// @ts-check
/**
 * Path utilities module
 * Handles path normalization, temporary directory detection, and working directory selection
 */

import fs from 'fs';
import { dirname, resolve, join } from 'path';
import { fileURLToPath, pathToFileURL } from 'url';
import { homedir, tmpdir, platform } from 'os';

// Cache the resolved home directory path to avoid redundant computation
/** @type {string | null} */
let cachedRealHomeDir = null;

/**
 * Whether the module identified by selfUrl is the process entry script.
 *
 * The naive `import.meta.url === pathToFileURL(process.argv[1]).href` breaks
 * when the entry path crosses a Windows junction/symlink: Node resolves the
 * entry module's URL through realpath, while process.argv[1] keeps the path
 * as given by the launcher. Realpath both sides (falling back to the raw
 * values) before comparing.
 * @param {string} selfUrl - The caller's own import.meta.url
 * @returns {boolean} True when the caller module is the entry script
 */
export function isMainEntryModule(selfUrl) {
  if (!process.argv[1] || !selfUrl) {
    return false;
  }
  try {
    const entryHref = pathToFileURL(fs.realpathSync(process.argv[1])).href;
    const selfHref = pathToFileURL(fs.realpathSync(fileURLToPath(selfUrl))).href;
    return normalizePathForComparison(entryHref) === normalizePathForComparison(selfHref);
  } catch {
    // Unresolvable paths cannot be proven equal; stay on the safe (non-entry) side
    return false;
  }
}

/**
 * Get the real (physical) home directory path.
 * Resolves issues on Windows where the home directory may have been moved
 * or accessed via symlinks/junctions.
 * Uses fs.realpathSync to obtain the physical path, ensuring consistency
 * with the actual filesystem.
 * @returns {string} The resolved physical home directory path
 */
export function getRealHomeDir() {
  if (cachedRealHomeDir) {
    return cachedRealHomeDir;
  }

  const rawHome = homedir();
  try {
    // Use realpathSync to get the real physical path, resolving symlinks/junctions
    cachedRealHomeDir = fs.realpathSync(rawHome);
  } catch {
    // If realpath fails, fall back to the raw path
    console.warn('[path-utils] Failed to resolve real home path, using raw path:', rawHome);
    cachedRealHomeDir = rawHome;
  }

  return cachedRealHomeDir;
}

/**
 * Get the .codemoss configuration directory path.
 * @returns {string} The ~/.codemoss directory path
 */
export function getCodemossDir() {
  return join(getRealHomeDir(), '.codemoss');
}

/**
 * The directory named by CLAUDE_CONFIG_DIR, or null when the variable is unset or blank.
 * @returns {string|null}
 */
function configDirOverride() {
  const override = process.env.CLAUDE_CONFIG_DIR;
  return typeof override === 'string' && override.trim() ? resolve(override.trim()) : null;
}

/**
 * Get the .claude configuration directory path (CLAUDE_CONFIG_DIR when set, ~/.claude by default).
 * The Java side resolves the directory the same way and hands it to this process through
 * CLAUDE_CONFIG_DIR, so both sides read the same Claude data directory.
 * @returns {string} The Claude config directory path
 */
export function getClaudeDir() {
  return configDirOverride() ?? join(getRealHomeDir(), '.claude');
}

/**
 * Path of the Claude CLI's global state file (.claude.json: account, MCP servers, project trust).
 * It sits in the home directory by default and moves into CLAUDE_CONFIG_DIR when that is set.
 * @returns {string}
 */
export function getClaudeJsonPath() {
  const override = configDirOverride();
  return override ? join(override, '.claude.json') : join(getRealHomeDir(), '.claude.json');
}

const CLAUDE_SESSION_ID_PATTERN = /^[A-Za-z0-9._-]+$/;

function encodeClaudeProjectKey(projectPath) {
  return projectPath.replace(/[^a-zA-Z0-9]/g, '-');
}

function getLegacyClaudeProjectKey(projectPath) {
  if (!projectPath || typeof projectPath !== 'string') {
    return '';
  }
  return encodeClaudeProjectKey(projectPath);
}

/**
 * Convert a project path into the directory key used under ~/.claude/projects.
 * Claude Code replaces every non-alphanumeric character with a hyphen and does
 * not truncate long keys.
 *
 * The Claude CLI derives the storage key from realpathSync(process.cwd()), so a
 * session started via a symlinked project path is stored under the physical
 * path's key. Realpath the input here to match; fall back to the raw encoding
 * when the path cannot be resolved (nonexistent/inaccessible), which keeps the
 * previous behavior for ghost paths.
 * @param {string} projectPath
 * @returns {string}
 */
export function getClaudeProjectKey(projectPath) {
  if (!projectPath || typeof projectPath !== 'string') {
    return '';
  }
  let resolved = projectPath;
  try {
    resolved = fs.realpathSync(projectPath);
  } catch {
    // Path does not exist or is inaccessible: encode the raw path as before
  }
  return encodeClaudeProjectKey(resolved);
}

/**
 * Resolve the canonical and legacy Claude session file paths.
 * The legacy path keeps sessions written before symlink-aware keying readable.
 * @param {string} sessionId
 * @param {string|null} cwd
 * @returns {string[]}
 */
export function getClaudeProjectSessionFileCandidates(sessionId, cwd = null) {
  if (typeof sessionId !== 'string' || !CLAUDE_SESSION_ID_PATTERN.test(sessionId)) {
    throw new Error('Invalid session ID');
  }
  const projectsDir = join(getClaudeDir(), 'projects');
  const projectPath = cwd || process.cwd();
  const keys = [getClaudeProjectKey(projectPath), getLegacyClaudeProjectKey(projectPath)];
  return [...new Set(keys)].map((projectKey) => join(projectsDir, projectKey, `${sessionId}.jsonl`));
}

/**
 * Resolve a validated Claude Code JSONL session file path.
 * @param {string} sessionId
 * @param {string|null} cwd
 * @returns {string}
 */
export function getClaudeProjectSessionFilePath(sessionId, cwd = null) {
  return getClaudeProjectSessionFileCandidates(sessionId, cwd)[0];
}

/**
 * Resolve the existing Claude session file, preferring the canonical path.
 * @param {string} sessionId
 * @param {string|null} cwd
 * @returns {string}
 */
export function getExistingClaudeProjectSessionFilePath(sessionId, cwd = null) {
  const candidates = getClaudeProjectSessionFileCandidates(sessionId, cwd);
  return candidates.find((candidate) => fs.existsSync(candidate)) || candidates[0];
}

/**
 * Get the platform-specific path for Claude Code managed settings.
 * Managed settings are typically configured by enterprise IT administrators.
 * - macOS: /Library/Application Support/ClaudeCode/managed-settings.json
 * - Linux: /etc/claude-code/managed-settings.json
 * - Windows: C:\Program Files\ClaudeCode\managed-settings.json
 * @returns {string} The managed-settings.json file path
 */
export function getManagedSettingsPath() {
  const currentPlatform = platform();
  if (currentPlatform === 'win32') {
    return join('C:', 'Program Files', 'ClaudeCode', 'managed-settings.json');
  } else if (currentPlatform === 'darwin') {
    return join('/Library', 'Application Support', 'ClaudeCode', 'managed-settings.json');
  } else {
    return join('/etc', 'claude-code', 'managed-settings.json');
  }
}

/**
 * Get the list of system temporary directory prefixes
 * Supports Windows, macOS, and Linux
 *
 * @returns {string[]} Normalized temp path prefixes (deduplicated).
 */
export function getTempPathPrefixes() {
  const prefixes = [];

  // 1. Get the system temp directory via os.tmpdir()
  const systemTempDir = tmpdir();
  if (systemTempDir) {
    prefixes.push(normalizePathForComparison(systemTempDir));
  }

  // 2. Windows-specific environment variables
  if (process.platform === 'win32') {
    const winTempVars = ['TEMP', 'TMP', 'LOCALAPPDATA'];
    for (const varName of winTempVars) {
      const value = process.env[varName];
      if (value) {
        prefixes.push(normalizePathForComparison(value));
        // Windows Temp is typically at LOCALAPPDATA\Temp
        if (varName === 'LOCALAPPDATA') {
          prefixes.push(normalizePathForComparison(join(value, 'Temp')));
        }
      }
    }
    // Default Windows temp paths
    prefixes.push('c:\\windows\\temp');
    prefixes.push('c:\\temp');
  } else {
    // Unix/macOS temp path prefixes
    prefixes.push('/tmp');
    prefixes.push('/var/tmp');
    prefixes.push('/private/tmp');

    // Environment variables
    if (process.env.TMPDIR) {
      prefixes.push(normalizePathForComparison(process.env.TMPDIR));
    }
  }

  // Deduplicate
  return [...new Set(prefixes)];
}

/**
 * Normalize a path for comparison purposes.
 * On Windows: converts to lowercase and uses forward slashes.
 *
 * @param {string} pathValue - Path to normalize.
 * @returns {string} Normalized path ('' for falsy input).
 */
export function normalizePathForComparison(pathValue) {
  if (!pathValue) return '';
  let normalized = pathValue.replace(/\\/g, '/');
  if (process.platform === 'win32') {
    normalized = normalized.toLowerCase();
  }
  return normalized;
}

/**
 * Sanitize a path candidate.
 * @param {string} candidate - The candidate path
 * @returns {string|null} The normalized path, or null if invalid
 */
export function sanitizePath(candidate) {
  if (!candidate || typeof candidate !== 'string' || candidate.trim() === '') {
    return null;
  }
  try {
    return resolve(candidate.trim());
  } catch {
    return null;
  }
}

/**
 * Check whether a path is inside a temporary directory.
 * @param {string} pathValue - The path to check
 * @returns {boolean}
 */
export function isTempDirectory(pathValue) {
  if (!pathValue) return false;

  const normalizedPath = normalizePathForComparison(pathValue);
  const tempPrefixes = getTempPathPrefixes();

  return tempPrefixes.some(tempPath => {
    if (!tempPath) return false;
    return normalizedPath.startsWith(tempPath) ||
           normalizedPath === tempPath;
  });
}

/**
 * Intelligently select the working directory.
 * @param {string} requestedCwd - The requested working directory
 * @returns {string} The selected working directory
 */
export function selectWorkingDirectory(requestedCwd) {
  const candidates = [];

  const envProjectPath = process.env.IDEA_PROJECT_PATH || process.env.PROJECT_PATH;

  if (requestedCwd && requestedCwd !== 'undefined' && requestedCwd !== 'null') {
    candidates.push(requestedCwd);
  }
  if (envProjectPath) {
    candidates.push(envProjectPath);
  }

  candidates.push(process.cwd());
  candidates.push(getRealHomeDir());

  console.log('[DEBUG] selectWorkingDirectory candidates:', JSON.stringify(candidates));

  for (const candidate of candidates) {
    const normalized = sanitizePath(candidate);
    if (!normalized) continue;

    // Never resolve the working directory to the ai-bridge install dir itself
    // (issue #1343). The daemon launches with process.cwd() === the bridge dir,
    // so an empty requestedCwd + missing IDEA_PROJECT_PATH would otherwise land
    // here and make history persist under a bogus sanitized-bridge-dir project.
    if (isBridgeDirectory(normalized)) {
      console.log('[DEBUG] Skipping ai-bridge directory candidate:', normalized);
      continue;
    }

    if (isTempDirectory(normalized) && envProjectPath) {
      console.log('[DEBUG] Skipping temp directory candidate:', normalized);
      continue;
    }

    try {
      const stats = fs.statSync(normalized);
      if (stats.isDirectory()) {
        console.log('[DEBUG] selectWorkingDirectory resolved:', normalized);
        return normalized;
      }
    } catch {
      // Ignore invalid candidates
      console.log('[DEBUG] Candidate is invalid:', normalized);
    }
  }

  console.log('[DEBUG] selectWorkingDirectory fallback triggered');
  return envProjectPath || getRealHomeDir();
}


/**
 * Resolve the ai-bridge install directory from this module's own location.
 * This file lives at <bridge>/utils/path-utils.js, so the bridge root is one
 * level up from its directory. Deriving it from import.meta.url is reliable
 * regardless of process.cwd(), which the daemon mutates via process.chdir()
 * between turns.
 * @returns {string} The resolved physical ai-bridge directory path
 */
let cachedBridgeDir = null;

function getBridgeDir() {
  if (cachedBridgeDir) {
    return cachedBridgeDir;
  }
  const bridgeDir = resolve(dirname(fileURLToPath(import.meta.url)), '..');
  try {
    // Match getRealHomeDir(): resolve symlinks/junctions so comparisons against
    // a possibly-realpath'd process.cwd() stay consistent.
    cachedBridgeDir = fs.realpathSync(bridgeDir);
  } catch (err) {
    console.warn('[WARN] getBridgeDir: realpathSync failed, using unresolved path:', err.message);
    cachedBridgeDir = bridgeDir;
  }
  return cachedBridgeDir;
}

/**
 * Check whether a path points at the ai-bridge install directory itself.
 *
 * The daemon launches with process.cwd() === the bridge dir, and a per-process
 * worker falls back to it when no valid cwd is supplied. Resolving the working
 * directory to it scatters history into one bogus folder; such a candidate
 * must always be rejected.
 * @param {string} pathValue - The path to check
 * @returns {boolean}
 */
export function isBridgeDirectory(pathValue) {
  if (!pathValue) return false;
  return normalizePathForComparison(pathValue) === normalizePathForComparison(getBridgeDir());
}
