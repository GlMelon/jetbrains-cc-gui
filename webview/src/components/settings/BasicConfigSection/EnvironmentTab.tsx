import styles from './style.module.less';
import { useTranslation } from 'react-i18next';
import { FolderIcon, InfoIcon, TerminalIcon, AlertIcon } from '../../Icons';
import { UnifiedLoader } from '../../UnifiedLoader';

const EnvironmentTab = ({
  nodePath,
  onNodePathChange,
  onSaveNodePath,
  savingNodePath,
  nodeVersion,
  minNodeVersion = 18,
  workingDirectory = '',
  onWorkingDirectoryChange = () => {},
  onSaveWorkingDirectory = () => {},
  savingWorkingDirectory = false,
  claudeConfigDir = '',
  onClaudeConfigDirChange = () => {},
  onSaveClaudeConfigDir = () => {},
  savingClaudeConfigDir = false,
}: {
  nodePath: string;
  onNodePathChange: (path: string) => void;
  onSaveNodePath: () => void;
  savingNodePath: boolean;
  nodeVersion?: string | null;
  minNodeVersion?: number;
  workingDirectory?: string;
  onWorkingDirectoryChange?: (dir: string) => void;
  onSaveWorkingDirectory?: () => void;
  savingWorkingDirectory?: boolean;
  claudeConfigDir?: string;
  onClaudeConfigDirChange?: (dir: string) => void;
  onSaveClaudeConfigDir?: () => void;
  savingClaudeConfigDir?: boolean;
}) => {
  const { t } = useTranslation();

  // Parse the major version number
  const parseMajorVersion = (version: string | null | undefined): number => {
    if (!version) return 0;
    const versionStr = version.startsWith('v') ? version.substring(1) : version;
    const dotIndex = versionStr.indexOf('.');
    if (dotIndex > 0) {
      return parseInt(versionStr.substring(0, dotIndex), 10) || 0;
    }
    return parseInt(versionStr, 10) || 0;
  };

  const majorVersion = parseMajorVersion(nodeVersion);
  const isVersionTooLow = nodeVersion && majorVersion > 0 && majorVersion < minNodeVersion;

  return (
    <div className={styles.tabContent}>
      {/* Node.js path configuration */}
      <div className={styles.nodePathSection}>
        <div className={styles.fieldHeader}>
          <TerminalIcon size={16} />
          <span className={styles.fieldLabel}>{t('settings.basic.nodePath.label')}</span>
          {nodeVersion && (
            <span className={`${styles.versionBadge} ${isVersionTooLow ? styles.versionBadgeError : styles.versionBadgeOk}`}>
              {nodeVersion}
            </span>
          )}
        </div>
        {isVersionTooLow && (
          <div className={styles.versionWarning}>
            <AlertIcon size={16} />
            {t('settings.basic.nodePath.versionTooLow', { minVersion: minNodeVersion })}
          </div>
        )}
        <div className={styles.nodePathInputWrapper}>
          <input
            type="text"
            className={styles.nodePathInput}
            placeholder={t('settings.basic.nodePath.placeholder')}
            value={nodePath}
            onChange={(e) => onNodePathChange(e.target.value)}
          />
          <button
            className={styles.saveBtn}
            onClick={onSaveNodePath}
            disabled={savingNodePath}
          >
            {savingNodePath && (
              <UnifiedLoader type="spin" size={14} />
            )}
            {t('common.save')}
          </button>
        </div>
        <small className={styles.formHint}>
          <InfoIcon size={16} />
          <span>
            {t('settings.basic.nodePath.hint')} <code>{t('settings.basic.nodePath.hintCommand')}</code> {t('settings.basic.nodePath.hintText')}
          </span>
        </small>
      </div>

      {/* Working directory configuration */}
      <div className={styles.workingDirSection}>
        <div className={styles.fieldHeader}>
          <FolderIcon size={16} />
          <span className={styles.fieldLabel}>{t('settings.basic.workingDirectory.label')}</span>
        </div>
        <div className={styles.nodePathInputWrapper}>
          <input
            type="text"
            className={styles.nodePathInput}
            placeholder={t('settings.basic.workingDirectory.placeholder')}
            value={workingDirectory}
            onChange={(e) => onWorkingDirectoryChange(e.target.value)}
          />
          <button
            className={styles.saveBtn}
            onClick={onSaveWorkingDirectory}
            disabled={savingWorkingDirectory}
          >
            {savingWorkingDirectory && (
              <UnifiedLoader type="spin" size={14} />
            )}
            {t('common.save')}
          </button>
        </div>
        <small className={styles.formHint}>
          <InfoIcon size={16} />
          <span>
            {t('settings.basic.workingDirectory.hint')}
          </span>
        </small>
      </div>

      {/* Claude config directory (CLAUDE_CONFIG_DIR follow) */}
      <div className={styles.workingDirSection}>
        <div className={styles.fieldHeader}>
          <FolderIcon size={16} />
          <span className={styles.fieldLabel}>{t('settings.basic.claudeConfigDir.label')}</span>
        </div>
        <div className={styles.nodePathInputWrapper}>
          <input
            type="text"
            className={styles.nodePathInput}
            placeholder={t('settings.basic.claudeConfigDir.placeholder')}
            value={claudeConfigDir}
            onChange={(e) => onClaudeConfigDirChange(e.target.value)}
          />
          <button
            className={styles.saveBtn}
            onClick={onSaveClaudeConfigDir}
            disabled={savingClaudeConfigDir}
          >
            {savingClaudeConfigDir && (
              <UnifiedLoader type="spin" size={14} />
            )}
            {t('common.save')}
          </button>
        </div>
        <small className={styles.formHint}>
          <InfoIcon size={16} />
          <span>
            {t('settings.basic.claudeConfigDir.hint')}
          </span>
        </small>
      </div>
    </div>
  );
};

export default EnvironmentTab;
