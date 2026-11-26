import { test } from 'node:test';
import assert from 'node:assert/strict';
import os from 'node:os';
import path from 'node:path';

const { getClaudeDir, getClaudeJsonPath } = await import('../../utils/path-utils.js');

const ENV = 'CLAUDE_CONFIG_DIR';

test('getClaudeDir falls back to ~/.claude when CLAUDE_CONFIG_DIR is unset', () => {
  delete process.env[ENV];
  assert.equal(getClaudeDir(), path.join(os.homedir(), '.claude'));
});

test('getClaudeDir follows CLAUDE_CONFIG_DIR when set', () => {
  process.env[ENV] = path.join('D:', 'claude-data');
  try {
    assert.equal(getClaudeDir(), path.resolve('D:\\claude-data'));
  } finally {
    delete process.env[ENV];
  }
});

test('getClaudeDir treats a blank CLAUDE_CONFIG_DIR as unset', () => {
  process.env[ENV] = '   ';
  try {
    assert.equal(getClaudeDir(), path.join(os.homedir(), '.claude'));
  } finally {
    delete process.env[ENV];
  }
});

test('getClaudeJsonPath moves .claude.json into the override directory', () => {
  delete process.env[ENV];
  assert.equal(getClaudeJsonPath(), path.join(os.homedir(), '.claude.json'));

  process.env[ENV] = path.join('D:', 'claude-data');
  try {
    assert.equal(getClaudeJsonPath(), path.join(path.resolve('D:\\claude-data'), '.claude.json'));
  } finally {
    delete process.env[ENV];
  }
});
