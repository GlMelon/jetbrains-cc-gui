import { describe, expect, it } from 'vitest';
import {
  ALL_PROVIDER_IDS,
  NATIVE_CONFIG_ONLY_PROVIDERS,
  NATIVE_PLAN_MODE_PROVIDERS,
  isCliOnlyProvider,
  normalizeCliPermissionMode,
  ompModeForModelId,
} from './cliProviders';
import type { ModelInfo, PermissionMode } from '../../components/ChatInputBox/types';

describe('normalizeCliPermissionMode', () => {
  it('preserves plan/smol/slow for the omp provider (model roles)', () => {
    // smol/slow 是 omp 的 model role(后端 SessionState 白名单含),PermissionMode 静态类型之外,cast 处理。
    expect(normalizeCliPermissionMode('plan', 'omp')).toBe('plan');
    expect(normalizeCliPermissionMode('smol' as PermissionMode, 'omp')).toBe('smol');
    expect(normalizeCliPermissionMode('slow' as PermissionMode, 'omp')).toBe('slow');
    expect(normalizeCliPermissionMode('default', 'omp')).toBe('default');
    expect(normalizeCliPermissionMode('auto', 'omp')).toBe('default');
    expect(normalizeCliPermissionMode('autoEdit', 'omp')).toBe('default');
    expect(normalizeCliPermissionMode('acceptEdits', 'omp')).toBe('acceptEdits');
  });

  it('keeps plan only for the providers whose CLI has the posture, across the whole enum', () => {
    // 穷举 ALL_PROVIDER_IDS(协议 SSOT 派生)而非手抄名单:plan 只在 claude / gemini 直通。
    // 与后端 SessionSendService.resolveEffectivePermissionMode 的保留名单双保险。
    expect([...NATIVE_PLAN_MODE_PROVIDERS].sort()).toEqual(['claude', 'gemini']);
    for (const provider of ALL_PROVIDER_IDS) {
      if (provider === 'omp') continue; // omp 的 plan 是 model role,走专属分支
      expect(normalizeCliPermissionMode('plan', provider)).toBe(NATIVE_PLAN_MODE_PROVIDERS.has(provider) ? 'plan' : 'default');
    }
  });

  it('keeps plan for gemini (native `agy --mode plan`) while still coercing auto', () => {
    expect(normalizeCliPermissionMode('plan', 'gemini')).toBe('plan');
    expect(normalizeCliPermissionMode('auto', 'gemini')).toBe('default');
    expect(normalizeCliPermissionMode('autoEdit', 'gemini')).toBe('acceptEdits');
  });

  it('keeps coercing unsupported plan/auto modes to default for the other CLI providers', () => {
    for (const provider of ['pi', 'kimi', 'opencode']) {
      expect(normalizeCliPermissionMode('plan', provider)).toBe('default');
      expect(normalizeCliPermissionMode('auto', provider)).toBe('default');
      expect(normalizeCliPermissionMode('autoEdit', provider)).toBe('acceptEdits');
    }
  });

  it('preserves auto for grok (native auto-approve alias) while still coercing plan', () => {
    // Mirrors the backend degrade rule in SessionSendService: auto survives on
    // claude/codex/grok only.
    expect(normalizeCliPermissionMode('auto', 'grok')).toBe('auto');
    expect(normalizeCliPermissionMode('plan', 'grok')).toBe('default');
  });

  it('coerces unsupported plan/auto modes to default when no provider is given (legacy callers)', () => {
    expect(normalizeCliPermissionMode('plan')).toBe('default');
    expect(normalizeCliPermissionMode('auto')).toBe('default');
    expect(normalizeCliPermissionMode('default')).toBe('default');
  });

  it('passes non-plan modes through unchanged for other providers', () => {
    expect(normalizeCliPermissionMode('acceptEdits', 'pi')).toBe('acceptEdits');
    expect(normalizeCliPermissionMode('autoEdit', 'pi')).toBe('acceptEdits');
    expect(normalizeCliPermissionMode('bypassPermissions', 'grok')).toBe('bypassPermissions');
  });
});

describe('provider classification', () => {
  it('treats Antigravity as native-config-only, like the CLIs without provider management', () => {
    // Antigravity 走 agy 原生配置(~/.gemini),没有后端 provider 管理协议:供应商下拉只显示
    // 「原生 CLI 配置」固定项,不得去拉 claude 体系的 provider 列表(与 MiniMax 同类)。
    expect(NATIVE_CONFIG_ONLY_PROVIDERS.has('gemini')).toBe(true);
    expect(NATIVE_CONFIG_ONLY_PROVIDERS.has('minimax')).toBe(true);
    expect(NATIVE_CONFIG_ONLY_PROVIDERS.has('claude')).toBe(false);
  });
});

describe('ompModeForModelId', () => {
  // A1:OMP_ROLE_MODELS 静态表已清空;测试显式构造 role fixtures(动态 listModels 形态)。
  const ROLE_FIXTURES: ModelInfo[] = [
    { id: 'smol', identifier: 'smol', label: 'Smol' },
    { id: 'slow', identifier: 'slow', label: 'Slow' },
    { id: 'plan', identifier: 'plan', label: 'Plan' },
  ];

  it('maps static role model ids to the same-named mode', () => {
    expect(ompModeForModelId('smol', ROLE_FIXTURES)).toBe('smol');
    expect(ompModeForModelId('slow', ROLE_FIXTURES)).toBe('slow');
    expect(ompModeForModelId('plan', ROLE_FIXTURES)).toBe('plan');
  });

  it('maps catalog model ids and auto to default', () => {
    expect(ompModeForModelId('github-copilot/claude-fable-5', ROLE_FIXTURES)).toBe('default');
    expect(ompModeForModelId('auto', ROLE_FIXTURES)).toBe('default');
  });

  it('maps a dynamic role to the same-named mode only when present in roles', () => {
    const roles = [...ROLE_FIXTURES, { id: 'designer', identifier: 'designer', label: 'Designer', description: 'opencode-go/deepseek-v4-flash' }];
    expect(ompModeForModelId('designer', roles)).toBe('designer');
    expect(ompModeForModelId('designer', ROLE_FIXTURES)).toBe('default');
  });
});

describe('isCliOnlyProvider', () => {
  it('recognizes omp as a CLI-only provider', () => {
    expect(isCliOnlyProvider('omp')).toBe(true);
    expect(isCliOnlyProvider('pi')).toBe(true);
    expect(isCliOnlyProvider('claude')).toBe(false);
    expect(isCliOnlyProvider(undefined)).toBe(false);
  });
});
