import { useTranslation } from 'react-i18next';
import { InfoIcon, TerminalIcon } from '../../Icons';
import GeminiIdleReapCard from '../GeminiIdleReapCard';
import styles from './style.module.less';

interface GeminiProviderSectionProps {
  showHeader?: boolean;
}

/**
 * Gemini(Antigravity)provider 管理面板 —— CLI-only provider 简化版(对称 MiniMaxProviderSection)。
 * Antigravity 使用原生 CLI 配置(~/.gemini),不支持 plugin 内 provider CRUD。
 * 本组件仅展示 CLI 环境信息,无 provider 列表管理。
 */
const GeminiProviderSection = ({ showHeader = true }: GeminiProviderSectionProps) => {
  const { t } = useTranslation();

  return (
    <div className={styles.configSection}>
      {showHeader && (
        <>
          <h3 className={styles.sectionTitle}>{t('settings.geminiProvider.title', 'Antigravity Provider')}</h3>
          <p className={styles.sectionDesc}>{t('settings.geminiProvider.description', 'Antigravity CLI (agy) provider configuration')}</p>
        </>
      )}

      <div className={styles.cliInfoCard}>
        <div className={styles.cliInfoIcon}>
          <TerminalIcon size={20} />
        </div>
        <div className={styles.cliInfoContent}>
          <div className={styles.cliInfoTitle}>{t('settings.geminiProvider.cliConfig', 'Native CLI Configuration')}</div>
          <div className={styles.cliInfoDesc}>
            {t('settings.geminiProvider.cliConfigDesc', 'Antigravity uses native CLI configuration (~/.gemini). Provider settings are managed through the agy CLI directly.')}
          </div>
        </div>
      </div>

      <div className={styles.infoSection}>
        <InfoIcon size={16} />
        <p>{t('settings.geminiProvider.info', 'Antigravity is a CLI-only provider. Authentication is handled by the agy CLI tool. To sign in, run "agy" once in your terminal and follow the Google login flow; the plugin does not handle Google login itself.')}</p>
      </div>

      <GeminiIdleReapCard />
    </div>
  );
};

export default GeminiProviderSection;
