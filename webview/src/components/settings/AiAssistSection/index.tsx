import { useTranslation } from 'react-i18next';
import PromptEnhancerSection from '../PromptEnhancerSection';
import CommitSection from '../CommitSection';
import type { PromptEnhancerConfig, PromptEnhancerProvider } from '../../../types/promptEnhancer';
import type { CommitAiConfig, CommitAiProvider } from '../../../types/aiFeatureConfig';
import styles from './style.module.less';

interface AiAssistSectionProps {
  // Prompt enhancer props (transparent pass-through)
  promptEnhancerConfig?: PromptEnhancerConfig;
  onPromptEnhancerProviderChange?: (provider: PromptEnhancerProvider) => void;
  onPromptEnhancerModelChange?: (model: string) => void;
  // Commit AI props (transparent pass-through)
  commitAiConfig?: CommitAiConfig;
  onCommitAiProviderChange?: (provider: CommitAiProvider) => void;
  onCommitAiModelChange?: (model: string) => void;
  commitPrompt: string;
  projectCommitPrompt: string;
  onCommitPromptChange: (prompt: string) => void;
  onProjectCommitPromptChange: (prompt: string) => void;
  onSaveCommitPrompt: () => void;
  onSaveProjectCommitPrompt: () => void;
  savingCommitPrompt: boolean;
  savingProjectCommitPrompt: boolean;
}

/**
 * Merged "AI assist" settings page: prompt enhancer + Commit AI cards.
 * Pure UI consolidation — each capability keeps its own independent config
 * store (promptEnhancerConfig / commitAiConfig) and protocol pipeline.
 */
const AiAssistSection = ({
  promptEnhancerConfig,
  onPromptEnhancerProviderChange,
  onPromptEnhancerModelChange,
  commitAiConfig,
  onCommitAiProviderChange,
  onCommitAiModelChange,
  commitPrompt,
  projectCommitPrompt,
  onCommitPromptChange,
  onProjectCommitPromptChange,
  onSaveCommitPrompt,
  onSaveProjectCommitPrompt,
  savingCommitPrompt,
  savingProjectCommitPrompt,
}: AiAssistSectionProps) => {
  const { t } = useTranslation();

  return (
    <div className={styles.configSection}>
      <h3 className={styles.sectionTitle}>{t('settings.aiAssist.title')}</h3>
      <p className={styles.sectionDesc}>{t('settings.aiAssist.description')}</p>

      <PromptEnhancerSection
        promptEnhancerConfig={promptEnhancerConfig}
        onPromptEnhancerProviderChange={onPromptEnhancerProviderChange}
        onPromptEnhancerModelChange={onPromptEnhancerModelChange}
      />
      <CommitSection
        commitAiConfig={commitAiConfig}
        onCommitAiProviderChange={onCommitAiProviderChange}
        onCommitAiModelChange={onCommitAiModelChange}
        commitPrompt={commitPrompt}
        projectCommitPrompt={projectCommitPrompt}
        onCommitPromptChange={onCommitPromptChange}
        onProjectCommitPromptChange={onProjectCommitPromptChange}
        onSaveCommitPrompt={onSaveCommitPrompt}
        onSaveProjectCommitPrompt={onSaveProjectCommitPrompt}
        savingCommitPrompt={savingCommitPrompt}
        savingProjectCommitPrompt={savingProjectCommitPrompt}
      />
    </div>
  );
};

export default AiAssistSection;
