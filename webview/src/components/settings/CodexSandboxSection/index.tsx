import { useTranslation } from 'react-i18next';
import styles from './style.module.less';
import { AlertIcon, InfoIcon, ShieldIcon } from '../../Icons';

interface CodexSandboxSectionProps {
  codexSandboxMode: 'workspace-write' | 'danger-full-access';
  onCodexSandboxModeChange: (mode: 'workspace-write' | 'danger-full-access') => void;
}

/**
 * Codex sandbox mode selector, embedded in the Codex tab of the providers page.
 * Replaces the former standalone "permissions" settings tab (removed placeholder);
 * the read/write pipeline (UPSTREAM.SET_CODEX_SANDBOX_MODE / CodemossSettingsService) is unchanged.
 */
const CodexSandboxSection = ({
  codexSandboxMode,
  onCodexSandboxModeChange,
}: CodexSandboxSectionProps) => {
  const { t } = useTranslation();

  return (
    <div className={styles.panel}>
      <div className={styles.panelHeader}>
        <ShieldIcon size={16} />
        <span>{t('settings.permissionsPanel.codexSandboxTitle')}</span>
      </div>
      <p className={styles.panelDesc}>{t('settings.permissionsPanel.codexSandboxDesc')}</p>

      <div className={styles.options}>
        <label className={styles.option}>
          <input
            type="radio"
            name="codex-sandbox-mode"
            value="workspace-write"
            checked={codexSandboxMode === 'workspace-write'}
            onChange={() => onCodexSandboxModeChange('workspace-write')}
          />
          <div>
            <div className={styles.optionTitle}>{t('settings.permissionsPanel.workspaceWriteTitle')}</div>
            <div className={styles.optionDesc}>{t('settings.permissionsPanel.workspaceWriteDesc')}</div>
          </div>
        </label>

        <label className={styles.option}>
          <input
            type="radio"
            name="codex-sandbox-mode"
            value="danger-full-access"
            checked={codexSandboxMode === 'danger-full-access'}
            onChange={() => onCodexSandboxModeChange('danger-full-access')}
          />
          <div>
            <div className={styles.optionTitle}>{t('settings.permissionsPanel.fullAccessTitle')}</div>
            <div className={styles.optionDesc}>{t('settings.permissionsPanel.fullAccessDesc')}</div>
          </div>
        </label>
      </div>

      <small className={styles.hint}>
        <AlertIcon size={16} />
        <span>{t('settings.permissionsPanel.fireThenAskNotice')}</span>
      </small>

      <small className={styles.hint}>
        <InfoIcon size={16} />
        <span>{t('settings.permissionsPanel.hint')}</span>
      </small>
    </div>
  );
};

export default CodexSandboxSection;
