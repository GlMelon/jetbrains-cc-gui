import test from 'node:test';
import assert from 'node:assert/strict';
import fs from 'fs';
import { homedir } from 'os';
import { resolve, dirname } from 'path';
import { fileURLToPath } from 'url';
import {
  selectWorkingDirectory,
  isBridgeDirectory,
  normalizePathForComparison,
} from './path-utils.js';

// 本测试位于 <bridge>/utils/,ai-bridge 安装目录即上一级。与 path-utils.js 同样解析符号链接,
// 保证相等比较稳定。
function resolveBridgeDir() {
  const dir = resolve(dirname(fileURLToPath(import.meta.url)), '..');
  try {
    return fs.realpathSync(dir);
  } catch {
    return dir;
  }
}
const BRIDGE_DIR = resolveBridgeDir();

const samePath = (a, b) => normalizePathForComparison(a) === normalizePathForComparison(b);

/**
 * 在清空 IDEA_PROJECT_PATH / PROJECT_PATH 的环境下运行 fn,结束后原样恢复,
 * 使 cwd 解析不受环境里已有项目路径的干扰。
 */
function withProjectEnv(overrides, fn) {
  const keys = ['IDEA_PROJECT_PATH', 'PROJECT_PATH'];
  const saved = Object.fromEntries(keys.map((key) => [key, process.env[key]]));
  for (const key of keys) delete process.env[key];
  Object.assign(process.env, overrides);
  try {
    return fn();
  } finally {
    for (const key of keys) {
      if (saved[key] === undefined) {
        delete process.env[key];
      } else {
        process.env[key] = saved[key];
      }
    }
  }
}

test('isBridgeDirectory matches the ai-bridge install dir', () => {
  assert.equal(isBridgeDirectory(BRIDGE_DIR), true);
});

test('isBridgeDirectory rejects unrelated, empty, and nullish paths', () => {
  assert.equal(isBridgeDirectory(homedir()), false);
  assert.equal(isBridgeDirectory(''), false);
  assert.equal(isBridgeDirectory(null), false);
  assert.equal(isBridgeDirectory(undefined), false);
});

test('selectWorkingDirectory never resolves to the bridge dir (issue #1343)', () => {
  const result = withProjectEnv({}, () => selectWorkingDirectory(BRIDGE_DIR));
  assert.ok(!samePath(result, BRIDGE_DIR), `expected a non-bridge dir, got ${result}`);
});

test('selectWorkingDirectory prefers IDEA_PROJECT_PATH over a bridge-dir request', () => {
  const projectPath = homedir(); // a real, existing dir that is not the bridge dir
  const result = withProjectEnv({ IDEA_PROJECT_PATH: projectPath }, () => selectWorkingDirectory(BRIDGE_DIR));
  assert.ok(samePath(result, projectPath));
});

test('selectWorkingDirectory returns a valid requested cwd unchanged', () => {
  const home = homedir();
  const result = withProjectEnv({}, () => selectWorkingDirectory(home));
  assert.ok(samePath(result, resolve(home)));
});

test('selectWorkingDirectory rejects IDEA_PROJECT_PATH set to the bridge dir (issue #1343)', () => {
  // Simulates a developer working on the bridge itself with IDEA_PROJECT_PATH
  // pointing at the bridge root — the fallback must not return the bridge dir.
  const result = withProjectEnv({ IDEA_PROJECT_PATH: BRIDGE_DIR }, () => selectWorkingDirectory(''));
  assert.ok(!samePath(result, BRIDGE_DIR), `expected non-bridge fallback, got ${result}`);
});

test('selectWorkingDirectory skips bridge dir when it appears as process.cwd() candidate', () => {
  // Only meaningful when the test runner was started from the bridge dir,
  // which is how the channel-manager process is launched.
  if (!samePath(process.cwd(), BRIDGE_DIR)) return;
  const result = withProjectEnv({}, () => selectWorkingDirectory(''));
  assert.ok(!samePath(result, BRIDGE_DIR), `expected non-bridge dir, got ${result}`);
});
