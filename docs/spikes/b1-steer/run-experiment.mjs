#!/usr/bin/env node
/**
 * B1 steer spike harness: feeds TWO stream-json user lines to a long-lived
 * `claude -p --input-format stream-json` process while the first turn is still
 * running, and records every stdout NDJSON line with timestamps so the actual
 * behavior (ignore / error / queued next turn / mid-turn steer absorption)
 * can be read off the log afterwards.
 *
 * Usage:
 *   node run-experiment.mjs --claude <path-to-claude> [--cwd <dir>] [--timeout-ms 120000]
 *                           [--outdir .] [--cancel-test]
 *
 * Cost note: runs exactly two cheap generations (a counting prompt and a
 * one-word follow-up). No tools are enabled.
 *
 * What the analysis section decides (the spike questions):
 *   Q1  Does the second line get IGNORED, cause an ERROR, start a SECOND TURN,
 *       or get ABSORBED into the running turn (steer semantics)?
 *   Q2  What does the fold look like on stdout (queued_command attachment,
 *       absorbed_mid_turn markers, user-frame echo)?
 *   Q3  What does cancel_async_message return while the steer is still queued?
 */

import { spawn } from 'node:child_process';
import { mkdtempSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

function parseArgs(argv) {
  const args = { timeoutMs: 120_000, outdir: '.', cancelTest: false };
  for (let i = 2; i < argv.length; i++) {
    const key = argv[i];
    if (key === '--claude') args.claude = argv[++i];
    else if (key === '--cwd') args.cwd = argv[++i];
    else if (key === '--timeout-ms') args.timeoutMs = Number(argv[++i]);
    else if (key === '--outdir') args.outdir = argv[++i];
    else if (key === '--cancel-test') args.cancelTest = true;
    else if (key === '--help') args.help = true;
  }
  return args;
}

const args = parseArgs(process.argv);
if (args.help || !args.claude) {
  console.error('usage: node run-experiment.mjs --claude <path> [--cwd <dir>] [--timeout-ms N] [--outdir DIR] [--cancel-test]');
  process.exit(args.help ? 0 : 1);
}

const t0 = Date.now();
const stamp = (offsetMs) => `${String(offsetMs).padStart(7)}ms`;
const elapsed = () => Date.now() - t0;

const events = [];
function record(kind, detail) {
  const entry = { at: elapsed(), kind, detail };
  events.push(entry);
  console.error(`[${stamp(entry.at)}] ${kind}: ${detail}`);
}

const workDir = args.cwd || mkdtempSync(join(tmpdir(), 'b1-steer-run-'));
record('info', `workdir=${workDir}`);

const cmdArgs = [
  '-p',
  '--input-format', 'stream-json',
  '--output-format', 'stream-json',
  '--verbose',
];

const child = spawn(args.claude, cmdArgs, {
  cwd: workDir,
  stdio: ['pipe', 'pipe', 'pipe'],
});
record('spawn', `pid=${child.pid}, cmd=${args.claude} ${cmdArgs.join(' ')}`);

const rawLog = [];
child.stdout.setEncoding('utf8');
let lineBuf = '';
child.stdout.on('data', (chunk) => {
  lineBuf += chunk;
  let idx;
  while ((idx = lineBuf.indexOf('\n')) >= 0) {
    const line = lineBuf.slice(0, idx).trim();
    lineBuf = lineBuf.slice(idx + 1);
    if (!line) continue;
    rawLog.push({ at: elapsed(), line });
    let type = '(unparsed)';
    try { type = JSON.parse(line).type ?? type; } catch { /* keep placeholder */ }
    record('stdout', `type=${type} :: ${line.slice(0, 220)}`);
  }
});
child.stderr.setEncoding('utf8');
child.stderr.on('data', (chunk) => {
  for (const line of chunk.split('\n')) {
    if (line.trim()) record('stderr', line.slice(0, 220));
  }
});
child.on('exit', (code, signal) => record('exit', `code=${code} signal=${signal}`));

function writeLine(obj, label) {
  const line = JSON.stringify(obj);
  record('stdin', `${label} :: ${line.slice(0, 200)}`);
  child.stdin.write(line + '\n');
}

function userLine(text, extra = {}) {
  return {
    type: 'user',
    message: { role: 'user', content: [{ type: 'text', text }] },
    ...extra,
  };
}

/** Waits until stdout has produced a line whose JSON contains `needle`, or times out. */
function waitForStdoutNeedle(needle, timeoutMs) {
  return new Promise((resolve) => {
    const started = elapsed();
    const timer = setInterval(() => {
      if (rawLog.some((e) => e.line.includes(needle))) {
        clearInterval(timer);
        resolve(true);
      } else if (elapsed() - started > timeoutMs || child.exitCode !== null) {
        clearInterval(timer);
        resolve(false);
      }
    }, 50);
  });
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// Turn 1: a generation long enough that the steer lands mid-turn.
const TURN1_PROMPT = 'Count from 1 to 60, one number per line, no other text.';
// Steer line: verifiable token; if the CLI absorbs it, the same turn should end
// mentioning BANANA in its final result.
const STEER_TEXT = 'After you finish counting, on the same final line also write the word BANANA.';
const STEER_UUID = 'b1-spike-steer-0001';

(async () => {
  writeLine(userLine(TURN1_PROMPT), 'user#1');

  // Inject as soon as the first assistant/stream output shows the turn is live.
  const live = await waitForStdoutNeedle('"type":"assistant"', 45_000)
    || await waitForStdoutNeedle('"type":"stream_event"', 10_000);
  if (!live) record('warn', 'no assistant output observed before injection; injecting anyway');
  await sleep(300);
  writeLine(userLine(STEER_TEXT, { uuid: STEER_UUID, priority: 'next' }), 'user#2(steer)');

  // Optional phase: try cancelling the steer while it should still be queued.
  let cancelResponse = null;
  if (args.cancelTest) {
    await sleep(500);
    writeLine({
      type: 'control_request',
      request_id: 'b1-spike-cancel-1',
      request: { subtype: 'cancel_async_message', message_uuid: STEER_UUID },
    }, 'cancel_async_message');
  }

  // Wait for the first result, then give the CLI a grace window to emit any
  // fold frames or a follow-on turn before stopping.
  await waitForStdoutNeedle('"type":"result"', args.timeoutMs);
  record('info', 'first result observed (or timeout); grace window 8s');
  await sleep(8_000);

  if (child.exitCode === null) {
    record('info', 'closing stdin (EOF) to end the session');
    child.stdin.end();
  }
  const killTimer = setTimeout(() => {
    record('warn', 'kill timer fired; terminating process');
    child.kill('SIGKILL');
  }, 15_000);
  await new Promise((r) => child.on('exit', r));
  clearTimeout(killTimer);

  // ── Analysis ───────────────────────────────────────────────────────────
  const resultLines = rawLog.filter((e) => e.line.includes('"type":"result"'));
  const foldEvidence = rawLog.filter((e) => e.line.includes('queued_command')
    || e.line.includes('absorbed') || e.line.includes('source_uuid'));
  const bananaInTurn1 = rawLog
    .slice(0, resultLines.length ? rawLog.indexOf(resultLines[0]) + 1 : rawLog.length)
    .some((e) => e.line.includes('BANANA'));

  const analysis = {
    observedStdoutLines: rawLog.length,
    resultLineCount: resultLines.length,
    turn1ResultMentionsBanana: bananaInTurn1,
    foldEvidenceLines: foldEvidence.length,
    interpretation: resultLineCount(bananaInTurn1, resultLines.length, foldEvidence.length),
  };
  function resultLineCount(banana, resultCount, folds) {
    if (banana) return 'STEER: steer text answered within turn 1 (absorbed mid-turn).';
    if (resultCount >= 2) return 'QUEUE: second line ran as its own turn after result 1.';
    if (folds > 0) return 'FOLD-EVIDENCE-ONLY: queued_command frames seen but outcome unclear; inspect log.';
    return 'UNKNOWN: no steer, no second result — inspect raw log (ignored or error?).';
  }

  const outFile = join(args.outdir, `b1-steer-${new Date().toISOString().replace(/[:.]/g, '-')}.json`);
  writeFileSync(outFile, JSON.stringify({ args: { ...args, claudePath: args.claude }, analysis, events, rawLog }, null, 2));
  console.error('\n=== ANALYSIS ===');
  console.error(JSON.stringify(analysis, null, 2));
  console.error(`\nfull log written to: ${outFile}`);
  process.exit(0);
})().catch((e) => {
  record('fatal', e.stack || String(e));
  process.exit(1);
});
