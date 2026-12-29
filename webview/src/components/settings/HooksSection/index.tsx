import { sendAction, subscribeEvent } from '../../../bridge/typed';
import { DOWNSTREAM, UPSTREAM } from '../../../generated/protocol';
import { useCallback, useEffect, useRef, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { useRepaintOnOverlayClose } from '../../../hooks/useRepaintOnOverlayClose';
import { SpinLoader } from '../../react-bits/SpinLoader';
import { AlertIcon, RefreshIcon } from '../../Icons';
import styles from './style.module.less';

interface HookCatalogSource {
  provider: string;
  scope: string;
  location: string;
  exists?: boolean;
  revision?: string;
  validationIssues?: string[];
}

interface HookCatalogItem {
  sourceId: string;
  provider: string;
  scope: string;
  event: string;
  matcher?: string;
  command: string;
  rawLocation: string;
  managedKey?: string;
  enabled: boolean;
  managedToggleSupported: boolean;
  toggleReason?: string;
  format?: string;
  validationIssues?: string[];
  rawPreview?: string;
}

interface HookCatalog {
  schemaVersion: number;
  items: HookCatalogItem[];
  sources: HookCatalogSource[];
  error?: string;
}

interface HookToggleResult {
  success: boolean;
  requestId?: string;
  sourceId?: string;
  enabled?: boolean;
  errorCode?: string;
  location?: string;
}

interface ToggleRequestContext {
  sourceId: string;
  location: string;
  scope: string;
  nextEnabled: boolean;
  needsConfirm: boolean;
}

interface HooksSectionProps {
  isActive: boolean;
}

/** 项目级共享 settings.json 的禁用需显式确认(影响团队所有成员)。 */
function isSharedProjectSettings(scope: string, rawLocation: string): boolean {
  return scope === 'PROJECT' && rawLocation.replace(/\\/g, '/').endsWith('/.claude/settings.json');
}

export default function HooksSection({ isActive }: HooksSectionProps) {
  const { t } = useTranslation();
  const [catalog, setCatalog] = useState<HookCatalog | null>(null);
  const [loading, setLoading] = useState(false);
  const [togglingIds, setTogglingIds] = useState<Set<string>>(new Set());
  const [confirmTarget, setConfirmTarget] = useState<ToggleRequestContext | null>(null);

  useRepaintOnOverlayClose(Boolean(confirmTarget));
  const requestIdRef = useRef(0);
  const pendingRef = useRef<Map<string, ToggleRequestContext>>(new Map());

  const refresh = useCallback(() => {
    setLoading(true);
    const sent = sendAction(UPSTREAM.GET_HOOKS, {});
    if (!sent) {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    if (!isActive) return;
    refresh();
  }, [isActive, refresh]);

  useEffect(() => {
    const unsubs = [
      subscribeEvent(DOWNSTREAM.HOOKS_DATA, (jsonStr: string) => {
        try {
          setCatalog(JSON.parse(jsonStr) as HookCatalog);
        } catch {
          setCatalog({ schemaVersion: 1, items: [], sources: [], error: 'invalid payload' });
        }
        setLoading(false);
      }),
      subscribeEvent(DOWNSTREAM.HOOK_TOGGLE_RESULT, (jsonStr: string) => {
        let result: HookToggleResult | null = null;
        try {
          result = JSON.parse(jsonStr) as HookToggleResult;
        } catch {
          result = null;
        }
        const requestId = result?.requestId;
        const pending = requestId ? pendingRef.current.get(requestId) : undefined;
        if (requestId) pendingRef.current.delete(requestId);
        if (pending) {
          setTogglingIds((prev) => {
            const next = new Set(prev);
            next.delete(pending.sourceId);
            return next;
          });
        }
        if (result?.success) {
          refresh();
        } else if (result && pending) {
          console.warn('[HooksSection] toggle failed:', result.errorCode);
        }
      }),
    ];
    return () => unsubs.forEach((unsub) => unsub());
  }, [refresh]);

  const requestToggle = useCallback((item: HookCatalogItem, nextEnabled: boolean, confirm = false) => {
    const requestId = `hook-toggle-${Date.now()}-${++requestIdRef.current}`;
    pendingRef.current.set(requestId, {
      sourceId: item.sourceId,
      location: item.rawLocation,
      scope: item.scope,
      nextEnabled,
      needsConfirm: confirm,
    });
    setTogglingIds((prev) => new Set(prev).add(item.sourceId));
    const sent = sendAction(UPSTREAM.TOGGLE_HOOK, {
      requestId,
      provider: 'claude',
      location: item.rawLocation,
      scope: item.scope,
      sourceId: item.sourceId,
      managedKey: item.managedKey ?? null,
      expectedRevision: catalogRevision(item),
      enabled: nextEnabled,
      confirmSharedChange: confirm,
    });
    if (!sent) {
      pendingRef.current.delete(requestId);
      setTogglingIds((prev) => {
        const next = new Set(prev);
        next.delete(item.sourceId);
        return next;
      });
    }
  }, [catalog]);

  const handleToggle = useCallback((item: HookCatalogItem) => {
    if (!item.managedToggleSupported || (item.validationIssues ?? []).length > 0) return;
    if (!item.enabled && isSharedProjectSettings(item.scope, item.rawLocation)) {
      setConfirmTarget({
        sourceId: item.sourceId,
        location: item.rawLocation,
        scope: item.scope,
        nextEnabled: true,
        needsConfirm: true,
      });
      return;
    }
    requestToggle(item, !item.enabled, item.enabled && isSharedProjectSettings(item.scope, item.rawLocation));
  }, [requestToggle]);

  const grouped = groupItems(catalog?.items ?? []);

  return (
    <div className={styles.hooksSection}>
      <div className={styles.header}>
        <div>
          <h3 className={styles.title}>{t('settings.hooks.title')}</h3>
          <p className={styles.description}>{t('settings.hooks.description')}</p>
        </div>
        <button type="button" className={styles.refreshBtn} onClick={refresh} disabled={loading}>
          {loading ? <SpinLoader size={14} /> : <RefreshIcon size={14} />}
          {t('settings.hooks.refresh')}
        </button>
      </div>

      {catalog?.error && (
        <div className={styles.errorBanner}>
          <AlertIcon size={14} />
          <span>{t('settings.hooks.loadError', { message: catalog.error })}</span>
        </div>
      )}

      {!loading && !catalog?.error && grouped.length === 0 && (
        <div className={styles.empty}>{t('settings.hooks.empty')}</div>
      )}

      {grouped.map((group) => (
        <div key={group.location + group.scope} className={styles.group}>
          <div className={styles.groupHeader}>
            <span className={styles.scopeBadge} data-scope={group.scope}>
              {t(`settings.hooks.scope.${group.scope}`)}
            </span>
            <span className={styles.groupLocation} title={group.location}>
              {group.location}
            </span>
          </div>
          {group.items.map((item) => (
            <div key={item.sourceId} className={styles.row} data-disabled={!item.enabled}>
              <div className={styles.rowMain}>
                <div className={styles.rowTitle}>
                  <span className={styles.eventBadge}>{item.event}</span>
                  {item.matcher ? <span className={styles.matcherBadge}>{item.matcher}</span> : null}
                  {(item.validationIssues ?? []).length > 0 && (
                    <span className={styles.invalidBadge}>{t('settings.hooks.invalid')}</span>
                  )}
                </div>
                <code className={styles.command} title={item.rawPreview ?? item.command}>
                  {item.rawPreview ?? item.command}
                </code>
                {!item.enabled && (
                  <span className={styles.disabledBadge}>{t('settings.hooks.disabledByApp')}</span>
                )}
              </div>
              <button
                type="button"
                role="switch"
                aria-checked={item.enabled}
                className={styles.toggle}
                data-on={item.enabled}
                disabled={
                  togglingIds.has(item.sourceId)
                  || !item.managedToggleSupported
                  || (item.validationIssues ?? []).length > 0
                }
                onClick={() => handleToggle(item)}
              >
                {togglingIds.has(item.sourceId) ? <SpinLoader size={12} /> : null}
              </button>
            </div>
          ))}
        </div>
      ))}

      {confirmTarget && (
        <div className={styles.dialogOverlay} role="presentation">
          <div className={styles.dialog} role="dialog" aria-modal="true">
            <p className={styles.dialogText}>{t('settings.hooks.sharedConfirm.text')}</p>
            <code className={styles.dialogLocation}>{confirmTarget.location}</code>
            <div className={styles.dialogActions}>
              <button type="button" className={styles.secondaryBtn} onClick={() => setConfirmTarget(null)}>
                {t('common.cancel')}
              </button>
              <button
                type="button"
                className={styles.primaryBtn}
                onClick={() => {
                  const target = confirmTarget;
                  setConfirmTarget(null);
                  const item = (catalog?.items ?? []).find((entry) => entry.sourceId === target.sourceId);
                  if (item) requestToggle(item, true, true);
                }}
              >
                {t('common.confirm')}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

/** 复用条目最新 revision(toggle 的守卫输入;条目在 catalog 数据里)。 */
function catalogRevision(item: HookCatalogItem): string {
  // catalog items 携带 revision 字段(与 source 一致),这里直接透传
  return (item as HookCatalogItem & { revision?: string }).revision ?? '';
}

interface HookItemGroup {
  location: string;
  scope: string;
  items: HookCatalogItem[];
}

function groupItems(items: HookCatalogItem[]): HookItemGroup[] {
  const groups = new Map<string, HookItemGroup>();
  for (const item of items) {
    const key = `${item.scope}|${item.rawLocation}`;
    let group = groups.get(key);
    if (!group) {
      group = { location: item.rawLocation, scope: item.scope, items: [] };
      groups.set(key, group);
    }
    group.items.push(item);
  }
  const order = { GLOBAL: 0, PROJECT: 1, PROJECT_LOCAL: 2 } as Record<string, number>;
  return [...groups.values()].sort((a, b) => (order[a.scope] ?? 9) - (order[b.scope] ?? 9));
}
