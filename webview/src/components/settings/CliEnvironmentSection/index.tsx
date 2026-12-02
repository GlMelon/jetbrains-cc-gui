import {sendAction, subscribeEvent} from '../../../bridge/typed';
import {DOWNSTREAM, UPSTREAM} from '../../../generated/protocol';
import {useCallback, useEffect, useRef, useState} from 'react';
import {useTranslation} from 'react-i18next';
import {HoverLift} from '../../react-bits/HoverLift';
import {SpinLoader} from '../../react-bits/SpinLoader';
import {ProviderModelIcon} from '../../shared/ProviderModelIcon';
import {AlertIcon, DownloadIcon, ExternalLinkIcon, EyeIcon, EyeOffIcon, RefreshIcon, TrashIcon} from '../../Icons';
import {useHiddenCliProviders} from '../../../hooks/useCliProviderVisibility';
import {setCliProviderHidden} from '../../../utils/cliProviderVisibility';
import styles from './style.module.less';

interface CliEnvironmentStatus {
  name: string;
  displayName: string;
  installed: boolean;
  currentVersion?: string;
  latestVersion?: string;
  installPath?: string;
  installSource?: string;
  npmPackage?: string;
  hasUpdate?: boolean;
  errorMessage?: string;
}

interface CliEnvironmentSectionProps {
  isActive: boolean;
}

interface CliToolConfig {
  id: string;
  nameKey: string;
  description: string;
  icon: string;
  docUrl: string;
}

const CLI_TOOLS: CliToolConfig[] = [
  {
    id: 'claude',
    nameKey: 'settings.cli.claudeName',
    description: 'settings.cli.claudeDescription',
    icon: 'claude',
    docUrl: 'https://code.claude.com/docs/',
  },
  {
    id: 'codex',
    nameKey: 'settings.cli.codexName',
    description: 'settings.cli.codexDescription',
    icon: 'codex',
    docUrl: 'https://developers.openai.com/codex',
  },
  {
    id: 'opencode',
    nameKey: 'settings.cli.opencodeName',
    description: 'settings.cli.opencodeDescription',
    icon: 'opencode',
    docUrl: 'https://github.com/opencode-ai/opencode',
  },
  {
    id: 'grok',
    nameKey: 'settings.cli.grokName',
    description: 'settings.cli.grokDescription',
    icon: 'grok',
    docUrl: 'https://docs.x.ai/build/overview',
  },
  {
    id: 'kimi',
    nameKey: 'settings.cli.kimiName',
    description: 'settings.cli.kimiDescription',
    icon: 'kimi',
    docUrl: 'https://moonshotai.github.io/kimi-code/en/',
  },
  {
    id: 'pi',
    nameKey: 'settings.cli.piName',
    description: 'settings.cli.piDescription',
    icon: 'pi',
    docUrl: 'https://pi.dev/docs/latest',
  },
  {
    id: 'omp',
    nameKey: 'settings.cli.ompName',
    description: 'settings.cli.ompDescription',
    icon: 'omp',
    docUrl: 'https://github.com/can1357/oh-my-pi',
  },
  {
    id: 'dsh',
    nameKey: 'settings.cli.dshName',
    description: 'settings.cli.dshDescription',
    icon: 'dsh',
    docUrl: 'https://github.com/deepseek-ai/deepseek-harness',
  },
  {
    id: 'minimax',
    nameKey: 'settings.cli.tools.minimax.name',
    description: 'settings.cli.tools.minimax.description',
    icon: 'minimax',
    docUrl: 'https://www.npmmirror.com/package/@minimax-ai/code',
  },
  {
    // Antigravity CLI: provider id "gemini", binary "agy" (Google official installer).
    id: 'gemini',
    nameKey: 'settings.cli.tools.gemini.name',
    description: 'settings.cli.tools.gemini.description',
    icon: 'gemini',
    docUrl: 'https://antigravity.google/docs/cli/install/',
  },
];

const CliEnvironmentSection = ({ isActive }: CliEnvironmentSectionProps) => {
  const { t } = useTranslation();
  const [cliStatus, setCliStatus] = useState<Record<string, CliEnvironmentStatus>>({});
  const [loading, setLoading] = useState(true);
  const [checking, setChecking] = useState(false);
  const [lastChecked, setLastChecked] = useState<string>('');
  const [checkingTools, setCheckingTools] = useState<Set<string>>(new Set());
  const [installingTools, setInstallingTools] = useState<Set<string>>(new Set());
  const [updatingTools, setUpdatingTools] = useState<Set<string>>(new Set());
    const [uninstallingTools, setUninstallingTools] = useState<Set<string>>(new Set());
  const isActiveRef = useRef(isActive);
  // 切换菜单可见性(upstream de693952,本地落点从 CliSection 迁到本卡片)
  const hiddenProviders = useHiddenCliProviders();

  useEffect(() => {
    isActiveRef.current = isActive;
  }, [isActive]);

  useEffect(() => {
    const unsubs: Array<() => void> = [];

    unsubs.push(subscribeEvent(DOWNSTREAM.CLI_ENVIRONMENT_STATUS, (jsonStr) => {
      try {
        const status: Record<string, CliEnvironmentStatus> = JSON.parse(jsonStr as string);
        setCliStatus(status);
        setLoading(false);
        setChecking(false);
        setCheckingTools(new Set());
        setLastChecked(new Date().toLocaleString());
      } catch (error) {
        console.error('[CliEnvironmentSection] Failed to parse CLI environment status:', error);
        setLoading(false);
        setChecking(false);
        setCheckingTools(new Set());
      }
    }));

    unsubs.push(subscribeEvent(DOWNSTREAM.CLI_INSTALL_RESULT, (jsonStr) => {
      try {
        const result = JSON.parse(jsonStr as string);
        const { toolId, success, error, status } = result;
        setInstallingTools((prev) => {
          const next = new Set(prev);
          next.delete(toolId);
          return next;
        });
        // 更新与安装共用 CLI_INSTALL_RESULT 回执(后端 UpdateCliToolActionHandler)
        setUpdatingTools((prev) => {
          const next = new Set(prev);
          next.delete(toolId);
          return next;
        });
          // 卸载同样共用 CLI_INSTALL_RESULT 回执(后端 UninstallCliToolActionHandler)
          setUninstallingTools((prev) => {
              const next = new Set(prev);
              next.delete(toolId);
              return next;
          });
        
        if (success && status) {
          setCliStatus((prev) => ({
            ...prev,
            [toolId]: status,
          }));
        } else if (error) {
          console.error(`[CliEnvironmentSection] Install failed for ${toolId}:`, error);
        }
      } catch (error) {
        console.error('[CliEnvironmentSection] Failed to parse install result:', error);
      }
    }));

    return () => {
      unsubs.forEach((u) => u());
    };
  }, []);

  useEffect(() => {
    if (isActive && Object.keys(cliStatus).length === 0) {
      setLoading(true);
      sendAction(UPSTREAM.CHECK_CLI_ENVIRONMENT);
    }
  }, [isActive]);

  const handleRefresh = useCallback(() => {
    setChecking(true);
    setCheckingTools(new Set(CLI_TOOLS.map((t) => t.id)));
    // force=true:手动"刷新检测"绕过后端缓存强制全量重检(用户可能刚安装完 CLI)
    sendAction(UPSTREAM.CHECK_CLI_ENVIRONMENT, { force: true });
  }, []);

  const getStatusInfo = (status: CliEnvironmentStatus) => {
    if (status.installed) {
      if (status.hasUpdate) {
        return {
          text: t('settings.cli.updateAvailable'),
          className: styles.updateAvailable,
        };
      }
      return {
        text: t('settings.cli.installed'),
        className: styles.installed,
      };
    }
    return {
      text: t('settings.cli.notInstalled'),
      className: styles.notInstalled,
    };
  };

  const handleUpdate = useCallback((toolId: string) => {
    setUpdatingTools((prev) => new Set(prev).add(toolId));
    sendAction(UPSTREAM.UPDATE_CLI_TOOL, { toolId });
  }, []);

  const handleInstall = useCallback((toolId: string) => {
    setInstallingTools((prev) => new Set(prev).add(toolId));
    sendAction(UPSTREAM.INSTALL_CLI_TOOL, { toolId });
  }, []);

    const handleUninstall = useCallback((toolId: string) => {
        setUninstallingTools((prev) => new Set(prev).add(toolId));
        sendAction(UPSTREAM.UNINSTALL_CLI_TOOL, {toolId});
    }, []);

  const handleOpenDoc = useCallback((url: string) => {
    window.open(url, '_blank');
  }, []);

  const renderCard = (tool: CliToolConfig, status?: CliEnvironmentStatus, isChecking = false) => {
    const statusInfo = status ? getStatusInfo(status) : null;
    const isToolChecking = isChecking || checkingTools.has(tool.id);
    const isToolInstalling = installingTools.has(tool.id);
    const isToolUpdating = updatingTools.has(tool.id);
      const isToolUninstalling = uninstallingTools.has(tool.id);
      const isToolBusy = isToolInstalling || isToolUpdating || isToolUninstalling;
    const showVersionLoading = isToolChecking && status?.installed;
    const switcherHidden = hiddenProviders.has(tool.id);
    const visibilityLabel = switcherHidden
      ? t('settings.cli.visibility.show', { defaultValue: 'Show in provider switcher' })
      : t('settings.cli.visibility.hide', { defaultValue: 'Hide in provider switcher' });

    return (
      <HoverLift key={tool.id} shadowIntensity={0.5}>
        <div className={`${styles.cliCard} ${isToolChecking ? styles.loading : ''} ${switcherHidden ? styles.switcherHidden : ''}`}>
          {isToolChecking && <div className={styles.loadingBar} />}
          <div className={styles.cliHeader}>
            <div className={`${styles.cliIcon} ${styles[tool.icon]}`}>
              <ProviderModelIcon providerId={tool.icon} size={20} colored />
            </div>
            <div className={styles.cliInfo}>
              <div className={styles.cliName}>
                {t(tool.nameKey)}
                {isToolChecking ? (
                  <span className={`${styles.cliStatus} ${styles.checking}`}>
                    <span className={`${styles.statusDot} ${styles.pulse}`}></span>
                    {t('settings.cli.checking')}
                  </span>
                ) : statusInfo ? (
                  <span className={`${styles.cliStatus} ${statusInfo.className}`}>
                    <span className={styles.statusDot}></span>
                    {statusInfo.text}
                  </span>
                ) : null}
              </div>
              <div className={styles.cliDescription}>{t(tool.description)}</div>
            </div>
            <button
              type="button"
              className={styles.visibilityBtn}
              onClick={() => setCliProviderHidden(tool.id, !switcherHidden)}
              title={visibilityLabel}
              aria-label={visibilityLabel}
              aria-pressed={switcherHidden}
            >
              {switcherHidden ? <EyeOffIcon size={14} /> : <EyeIcon size={14} />}
            </button>
          </div>

          <div className={`${styles.cliDetails} ${isToolChecking ? styles.dimmed : ''}`}>
            {status?.installed && (
              <div className={styles.detailItem}>
                <span className={styles.detailLabel}>{t('settings.cli.currentVersion')}</span>
                <span className={`${styles.detailValue} ${styles.version}`}>
                  {showVersionLoading ? (
                    <span className={styles.inlineLoader}>
                      <SpinLoader variant="ring" size={12} strokeWidth={2} duration={0.8} color="var(--accent-primary)" />
                      <span>{t('settings.cli.checkingVersion')}</span>
                    </span>
                  ) : (
                    <>
                      <span className={styles.versionBadge}>v{status.currentVersion}</span>
                      {status.hasUpdate && status.latestVersion && (
                        <>
                          <span className={styles.versionArrow}>→</span>
                          <span className={styles.updateAvailable}>v{status.latestVersion}</span>
                        </>
                      )}
                    </>
                  )}
                </span>
              </div>
            )}
            {status?.installed && status.installPath && (
              <div className={styles.detailItem}>
                <span className={styles.detailLabel}>{t('settings.cli.installPath')}</span>
                <span className={styles.detailValue}>{status.installPath}</span>
              </div>
            )}
            {status?.installed && status.installSource && (
              <div className={styles.detailItem}>
                <span className={styles.detailLabel}>{t('settings.cli.installSource')}</span>
                <span className={styles.detailValue}>{status.installSource}</span>
              </div>
            )}
            <div className={styles.detailItem}>
              <span className={styles.detailLabel}>{t('settings.cli.docUrl')}</span>
              <span className={styles.detailValue}>
                <a
                  href={tool.docUrl}
                  className={styles.docLink}
                  onClick={(e) => {
                    e.preventDefault();
                    handleOpenDoc(tool.docUrl);
                  }}
                >
                  <ExternalLinkIcon size={14} />
                  {new URL(tool.docUrl).hostname}
                </a>
              </span>
            </div>
          </div>

          {status?.errorMessage && (
            <div className={styles.errorMessage}>
              <AlertIcon size={14} />
              <span>{status.errorMessage}</span>
            </div>
          )}

          {!isToolChecking && (
            <div className={styles.cliActions}>
              {!status?.installed && status?.npmPackage && (
                <button
                  className={`${styles.actionBtn} ${styles.primary}`}
                  onClick={() => handleInstall(tool.id)}
                  disabled={isToolBusy}
                >
                  {isToolInstalling ? (
                    <SpinLoader size={12} />
                  ) : (
                    <DownloadIcon size={14} />
                  )}
                  {isToolInstalling ? t('settings.cli.installing') : t('settings.cli.install')}
                </button>
              )}
              {status?.hasUpdate && status.latestVersion && (
                <button
                  className={`${styles.actionBtn} ${styles.primary}`}
                  onClick={() => handleUpdate(tool.id)}
                  disabled={isToolBusy}
                >
                  {isToolUpdating ? (
                    <SpinLoader size={12} />
                  ) : null}
                  {isToolUpdating
                    ? t('settings.cli.updating')
                    : t('settings.cli.updateToVersion', { version: status.latestVersion })}
                </button>
              )}
                {status?.installed && status?.npmPackage && (
                    <button
                        className={`${styles.actionBtn} ${styles.danger}`}
                        onClick={() => handleUninstall(tool.id)}
                        disabled={isToolBusy}
                    >
                        {isToolUninstalling ? (
                            <SpinLoader size={12}/>
                        ) : (
                            <TrashIcon size={14}/>
                        )}
                        {isToolUninstalling ? t('settings.cli.uninstalling') : t('settings.cli.uninstall')}
                    </button>
              )}
              <button
                className={`${styles.actionBtn} ${styles.secondary}`}
                onClick={() => handleOpenDoc(tool.docUrl)}
              >
                <ExternalLinkIcon size={14} />
                {t('settings.cli.viewDocs')}
              </button>
            </div>
          )}
        </div>
      </HoverLift>
    );
  };

  return (
    <div className={styles.cliEnvironmentSection}>
      <div className={styles.header}>
        <div className={styles.headerLeft}>
          <h3 className={styles.sectionTitle}>{t('settings.cli.title')}</h3>
          <p className={styles.sectionDesc}>{t('settings.cli.description')}</p>
        </div>
        <div className={styles.headerRight}>
          {lastChecked && (
            <span className={styles.lastChecked}>
              {t('settings.cli.lastChecked')}: {lastChecked}
            </span>
          )}
          <button
            className={styles.refreshBtn}
            onClick={handleRefresh}
            disabled={checking}
          >
            {checking ? (
              <SpinLoader size={14} />
            ) : (
              <RefreshIcon size={14} />
            )}
            {t('settings.cli.refreshCheck')}
          </button>
        </div>
      </div>

      <div className={styles.cliList}>
        {loading ? (
          CLI_TOOLS.map((tool) => renderCard(tool, undefined, true))
        ) : (
          CLI_TOOLS.map((tool) => renderCard(tool, cliStatus[tool.id], false))
        )}
      </div>
    </div>
  );
};

export default CliEnvironmentSection;
