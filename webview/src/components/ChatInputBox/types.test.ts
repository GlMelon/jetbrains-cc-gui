import { describe, expect, it } from 'vitest';
import {
  CLAUDE_ROLE_MODEL_IDS,
  DEFAULT_CLAUDE_MODEL_ID,
  strip1MContextSuffix,
} from './types';

// 业务归一化(id→role 推导、退役 id 迁移)已于 A3 下沉后端,前端不再持有该逻辑;
// 迁移行为的真相源测试在后端 SessionStateTest(setModelMigratesRetired*/setModelVerbatim*)。
// 此处只测模块现存导出的前端契约。

describe('DEFAULT_CLAUDE_MODEL_ID', () => {
  it('points at the sonnet role id', () => {
    expect(DEFAULT_CLAUDE_MODEL_ID).toBe(CLAUDE_ROLE_MODEL_IDS.sonnet);
  });

  it('stays inside the known role model ids', () => {
    // 默认值必须始终是合法 role id——role 由后端 registry 解析实际请求模型,
    // 前端回退到未知 id 会让后端解析失败。
    expect(Object.values(CLAUDE_ROLE_MODEL_IDS)).toContain(DEFAULT_CLAUDE_MODEL_ID);
  });
});

describe('strip1MContextSuffix', () => {
  it('returns empty for nullish input', () => {
    expect(strip1MContextSuffix(null)).toBe('');
    expect(strip1MContextSuffix(undefined)).toBe('');
    expect(strip1MContextSuffix('')).toBe('');
  });

  it('strips a trailing [1m] suffix case-insensitively', () => {
    expect(strip1MContextSuffix('claude-role-sonnet[1m]')).toBe('claude-role-sonnet');
    expect(strip1MContextSuffix('claude-sonnet-5[1M]')).toBe('claude-sonnet-5');
  });

  it('leaves ids without the suffix untouched', () => {
    expect(strip1MContextSuffix('claude-role-sonnet')).toBe('claude-role-sonnet');
    expect(strip1MContextSuffix('my-relay-model')).toBe('my-relay-model');
  });

  it('does not strip a [1m] that is not at the end', () => {
    expect(strip1MContextSuffix('claude[1m]-sonnet')).toBe('claude[1m]-sonnet');
  });
});
