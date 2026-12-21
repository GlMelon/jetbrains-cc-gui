import { sendAction } from '../../bridge/typed';
import { UPSTREAM } from '../../generated/protocol';
import { useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { APP_VERSION } from '../../version/version';
import type { CodexProviderConfig, OpenCodeProviderConfig } from '../../types/provider';
import type { AvatarConfig } from '../../types/avatar';
import { ToastContainer } from '../Toast';

// Import split-out components
import SettingsHeader from './SettingsHeader';
import SettingsSidebar, { type SettingsTab } from './SettingsSidebar';
import BasicConfigSection from './BasicConfigSection';
import ProviderTabSection, { type ProviderManageTab } from './ProviderTabSection';
import CliEnvironmentSection from './CliEnvironmentSection';
import HooksSection from './HooksSection';
import PlaceholderSection from './PlaceholderSection';
import PermissionsSection from './PermissionsSection';
import VersionHistorySection from './VersionHistorySection';
import UsageStatistics from '../UsageStatistics/UsageStatistics';
import AgentSection from './AgentSection';
import PromptSection from './PromptSection';
import CommitSection from './CommitSection';
import PromptEnhancerSection from './PromptEnhancerSection';
import OtherSettingsSection from './OtherSettingsSection';
import ModelRegistrySection from './ModelRegistrySection';
import { SkillsSettingsSection } from '../skills';
import SettingsDialogs from './SettingsDialogs';
import { setNewSessionConfirmEnabled as persistNewSessionConfirmEnabled } from '../../utils/skipNewSessionConfirm';

// Import custom hooks
import {
  useAgentManagement,
  useCodexProviderManagement,
  useOpenCodeProviderManagement,
  useProviderManagement,
  useSettingsBasicActions,
  useSettingsPageState,
  useSettingsThemeSync,
  useSettingsWindowCallbacks,
} from './hooks';

import styles from './style.module.less';
import { FadeContent } from '../react-bits';

const BLOCK_STYLE: React.CSSProperties = { display: 'block' };
const NONE_STYLE: React.CSSProperties = { display: 'none' };

const SettingsTabPanel = ({ active, children }: { active: boolean; children: React.ReactNode }) => (
  <FadeContent disabled={!active} duration={180} offset={8}>
    <div style={active ? BLOCK_STYLE : NONE_STYLE}>{children}</div>
  </FadeContent>
);

interface SettingsViewProps {
  onClose: () => void;
  initialTab?: SettingsTab;
  /** Deep link into the Providers tab's sub-tab (claude/codex/cli) */
  initialProviderSubTab?: ProviderManageTab;
  currentProvider: 'claude' | 'codex' | string;
  // Streaming configuration (passed from App.tsx for state sync)
  streamingEnabled?: boolean;
  onStreamingEnabledChange?: (enabled: boolean) => void;
  // Show thinking configuration - 显示思考区开关(跨所有 provider/调用模式)
  showThinkingEnabled?: boolean;
  onShowThinkingEnabledChange?: (enabled: boolean) => void;
  // Send shortcut configuration (passed from App.tsx for state sync)
  sendShortcut?: 'enter' | 'cmdEnter';
  onSendShortcutChange?: (shortcut: 'enter' | 'cmdEnter') => void;
  // Auto open file configuration (passed from App.tsx for state sync)
  autoOpenFileEnabled?: boolean;
  onAutoOpenFileEnabledChange?: (enabled: boolean) => void;
  detailedOutputEnabled?: boolean;
  onDetailedOutputEnabledChange?: (enabled: boolean) => void;
  // Permission dialog timeout configuration (passed from App.tsx for state sync)
  permissionDialogTimeoutSeconds?: number;
  onPermissionDialogTimeoutChange?: (seconds: number) => void;
  avatarConfig?: AvatarConfig | null;
  onAssistantAvatarChange?: (selection: AvatarConfig['assistant']) => void;
  onUserAvatarChange?: (selection: AvatarConfig['user']) => void;
  onUploadAssistantAvatar?: () => void;
  onUploadUserAvatar?: () => void;
}

const SettingsView = ({
  onClose,
  initialTab,
  initialProviderSubTab,
  currentProvider,
  streamingEnabled: streamingEnabledProp,
  onStreamingEnabledChange: onStreamingEnabledChangeProp,
  showThinkingEnabled: showThinkingEnabledProp,
  onShowThinkingEnabledChange: onShowThinkingEnabledChangeProp,
  sendShortcut: sendShortcutProp,
  onSendShortcutChange: onSendShortcutChangeProp,
  autoOpenFileEnabled: autoOpenFileEnabledProp,
  onAutoOpenFileEnabledChange: onAutoOpenFileEnabledChangeProp,
  detailedOutputEnabled: detailedOutputEnabledProp,
  onDetailedOutputEnabledChange: onDetailedOutputEnabledChangeProp,
  permissionDialogTimeoutSeconds: permissionDialogTimeoutSecondsProp,
  onPermissionDialogTimeoutChange: onPermissionDialogTimeoutChangeProp,
  avatarConfig,
  onAssistantAvatarChange,
  onUserAvatarChange,
  onUploadAssistantAvatar,
  onUploadUserAvatar,
}: SettingsViewProps) => {
  const { t } = useTranslation();
  const isCodexMode = currentProvider === 'codex';
  // Codex mode: align with Claude capabilities for settings tabs
  const disabledTabs = useMemo<SettingsTab[]>(() => [], [isCodexMode]);

  // CLI settings deep-link: upstream targets a Providers > 'cli' sub-tab; locally the
  // CLI surface lives in the dependencies tab (CliEnvironmentSection), so reroute it.
  const effectiveInitialTab: SettingsTab | undefined =
    initialProviderSubTab === 'cli' ? 'dependencies' : initialTab;

  // Page state: tabs, toasts, sidebar collapse, alert dialog
  const {
    currentTab,
    toasts,
    alertDialog,
    isCollapsed,
    handleTabChange,
    toggleManualCollapse,
    showAlert,
    closeAlert,
    addToast,
    dismissToast,
  } = useSettingsPageState({ initialTab: effectiveInitialTab, isCodexMode, disabledTabs });

  // Theme sync: theme preference, IDE theme, font size, chat colors
  const {
    themePreference,
    setThemePreference,
    setIdeTheme,
    resolvedTheme,
    fontSizeLevel,
    setFontSizeLevel,
    chatBgColor,
    setChatBgColor,
    userMsgColor,
    setUserMsgColor,
    chatBarColor,
    setChatBarColor,
    diffTheme,
    setDiffTheme,
  } = useSettingsThemeSync();

  // Basic settings actions: node path, working dir, streaming, shortcuts, sound, commit prompt, etc.
  const {
    nodePath,
    setNodePath,
    nodeVersion,
    setNodeVersion,
    minNodeVersion,
    setMinNodeVersion,
    savingNodePath,
    setSavingNodePath,
    workingDirectory,
    setWorkingDirectory,
    savingWorkingDirectory,
    setSavingWorkingDirectory,
    claudeConfigDir,
    setClaudeConfigDir,
    savingClaudeConfigDir,
    setSavingClaudeConfigDir,
    editorFontConfig,
    setEditorFontConfig,
    uiFontConfig,
    setUiFontConfig,
    codeFontConfig,
    setCodeFontConfig,
    setLocalStreamingEnabled,
    setLocalShowThinkingEnabled,
    streamingEnabled,
    showThinkingEnabled,
    codexSandboxMode,
    setCodexSandboxMode,
    setLocalSendShortcut,
    sendShortcut,
    autoOpenFileEnabled,
    promptEnhancerConfig,
    setPromptEnhancerConfig,
    commitPrompt,
    setCommitPrompt,
    savingCommitPrompt,
    setSavingCommitPrompt,
    diffExpandedByDefault,
    bashGroupDefaultCollapsed,
    setBashGroupDefaultCollapsed,
    setDiffExpandedByDefault,
    historyCompletionEnabled,
    setHistoryCompletionEnabled,
    skipNewSessionConfirm,
    setSkipNewSessionConfirm,
    handleSaveNodePath,
    handleSaveWorkingDirectory,
    handleSaveClaudeConfigDir,
    handleUiFontSelectionChange,
    handleSaveUiFontCustomPath,
    handleBrowseUiFontFile,
    handleCodeFontSelectionChange,
    handleSaveCodeFontCustomPath,
    handleBrowseCodeFontFile,
    handleStreamingEnabledChange,
    handleShowThinkingEnabledChange,
    handleCodexSandboxModeChange,
    handleSendShortcutChange,
    handleAutoOpenFileEnabledChange,
    handleSaveCommitPrompt,
    projectCommitPrompt,
    setProjectCommitPrompt,
    savingProjectCommitPrompt,
    setSavingProjectCommitPrompt,
    handleSaveProjectCommitPrompt,
    commitGenerationEnabled,
    setCommitGenerationEnabled,
    handleCommitGenerationEnabledChange,
    mcpGatewayEnabled,
    setMcpGatewayEnabled,
    handleMcpGatewayEnabledChange,
    sessionGitMatchingEnabled,
    handleSessionGitMatchingEnabledChange,
    claudeUltracodeEnabled,
    handleClaudeUltracodeEnabledChange,
    cliPersistentEnabled,
    setCliPersistentEnabled,
    handleCliPersistentEnabledChange,
    aiTitleGenerationEnabled,
    setAiTitleGenerationEnabled,
    handleAiTitleGenerationEnabledChange,
    statusBarWidgetEnabled,
    setStatusBarWidgetEnabled,
    handleStatusBarWidgetEnabledChange,
    taskCompletionNotificationEnabled,
    setTaskCompletionNotificationEnabled,
    handleTaskCompletionNotificationEnabledChange,
    askUserQuestionNotificationEnabled,
    setAskUserQuestionNotificationEnabled,
    handleAskUserQuestionNotificationEnabledChange,
    detailedOutputEnabled,
    handleDetailedOutputEnabledChange,
    permissionDialogTimeoutSeconds,
    handlePermissionDialogTimeoutChange,
    commitAiConfig,
    setCommitAiConfig,
    handleCommitAiProviderChange,
    handleCommitAiModelChange,
    handlePromptEnhancerProviderChange,
    handlePromptEnhancerModelChange,
  } = useSettingsBasicActions({
    streamingEnabledProp,
    onStreamingEnabledChangeProp,
    showThinkingEnabledProp,
    onShowThinkingEnabledChangeProp,
    sendShortcutProp,
    onSendShortcutChangeProp,
    autoOpenFileEnabledProp,
    onAutoOpenFileEnabledChangeProp,
    detailedOutputEnabledProp,
    onDetailedOutputEnabledChangeProp,
    permissionDialogTimeoutSecondsProp,
    onPermissionDialogTimeoutChangeProp,
  });

  // Use provider management hook
  const {
    providers,
    loading,
    providerDialog,
    deleteConfirm,
    loadProviders,
    updateProviders,
    updateActiveProvider,
    handleEditProvider,
    handleAddProvider,
    handleCloseProviderDialog,
    handleSwitchProvider,
    handleDeleteProvider,
    confirmDeleteProvider,
    cancelDeleteProvider,
    syncActiveProviderModelMapping,
    setLoading,
  } = useProviderManagement({
    onError: (msg) => showAlert('error', t('common.error'), msg),
    onSuccess: (msg) => addToast(msg, 'success'),
  });

  // Use Codex provider management hook
  const {
    codexProviders,
    codexLoading,
    codexProviderDialog,
    deleteCodexConfirm,
    loadCodexProviders,
    updateCodexProviders,
    updateActiveCodexProvider,
    updateCurrentCodexConfig,
    handleAddCodexProvider,
    handleEditCodexProvider,
    handleCloseCodexProviderDialog,
    handleSaveCodexProvider,
    handleSwitchCodexProvider,
    handleRevokeCodexLocalConfigAuthorization,
    handleDeleteCodexProvider,
    confirmDeleteCodexProvider,
    cancelDeleteCodexProvider,
    setCodexLoading,
    setCodexConfigLoading,
  } = useCodexProviderManagement({
    onSuccess: (msg) => addToast(msg, 'success'),
  });

  // Use OpenCode provider management hook
  const {
    openCodeProviders,
    openCodeLoading,
    openCodeProviderDialog,
    deleteOpenCodeConfirm,
    loadOpenCodeProviders,
    updateOpenCodeProviders,
    updateActiveOpenCodeProvider,
    updateCurrentOpenCodeConfig,
    handleAddOpenCodeProvider,
    handleEditOpenCodeProvider,
    handleCloseOpenCodeProviderDialog,
    handleSaveOpenCodeProvider,
    handleSwitchOpenCodeProvider,
    handleRevokeOpenCodeLocalConfigAuthorization,
    handleDeleteOpenCodeProvider,
    confirmDeleteOpenCodeProvider,
    cancelDeleteOpenCodeProvider,
    setOpenCodeLoading,
    setOpenCodeConfigLoading,
  } = useOpenCodeProviderManagement({
    onSuccess: (msg) => addToast(msg, 'success'),
  });

  // Use agent management hook
  const {
    agents,
    agentsLoading,
    agentDialog,
    deleteAgentConfirm,
    importPreviewDialog: agentImportPreviewDialog,
    exportDialog: agentExportDialog,
    loadAgents,
    updateAgents,
    cleanupAgentsTimeout,
    handleAddAgent,
    handleEditAgent,
    handleCloseAgentDialog,
    handleDeleteAgent,
    handleSaveAgent,
    confirmDeleteAgent,
    cancelDeleteAgent,
    handleAgentOperationResult,
    handleExportAgents,
    handleCloseExportDialog: handleCloseAgentExportDialog,
    handleConfirmExport: handleConfirmAgentExport,
    handleImportAgentsFile,
    handleAgentImportPreviewResult,
    handleCloseImportPreview: handleCloseAgentImportPreview,
    handleSaveImportedAgents,
    handleAgentImportResult,
  } = useAgentManagement({
    onSuccess: (msg) => addToast(msg, 'success'),
  });

  // Note: Prompt management is now handled internally by PromptSection component

  // Register window callbacks for Java bridge communication
  useSettingsWindowCallbacks({
    setNodePath,
    setNodeVersion,
    setMinNodeVersion,
    setSavingNodePath,
    setWorkingDirectory,
    setSavingWorkingDirectory,
    setClaudeConfigDir,
    setSavingClaudeConfigDir,
    setCommitPrompt,
    setSavingCommitPrompt,
    setCommitAiConfig,
    setPromptEnhancerConfig,
    setProjectCommitPrompt,
    setSavingProjectCommitPrompt,
    setEditorFontConfig,
    setUiFontConfig,
    setCodeFontConfig,
    setIdeTheme,
    setLocalStreamingEnabled,
    setLocalShowThinkingEnabled,
    setCodexSandboxMode,
    setLocalSendShortcut,
    setLoading,
    setCodexLoading,
    setCodexConfigLoading,
    setOpenCodeLoading,
    setOpenCodeConfigLoading,
    updateProviders,
    updateActiveProvider,
    loadProviders,
    loadCodexProviders,
    loadOpenCodeProviders,
    loadAgents,
    updateAgents,
    handleAgentOperationResult,
    handleAgentImportPreviewResult,
    handleAgentImportResult,
    // Note: Prompt-related callbacks are now handled in PromptSection component
    updateCodexProviders,
    updateActiveCodexProvider,
    updateCurrentCodexConfig,
    updateOpenCodeProviders,
    updateActiveOpenCodeProvider,
    updateCurrentOpenCodeConfig,
    cleanupAgentsTimeout,
    showAlert,
    addToast,
    onStreamingEnabledChangeProp,
    onShowThinkingEnabledChangeProp,
    onSendShortcutChangeProp,
    setCommitGenerationEnabled,
    setMcpGatewayEnabled,
    setCliPersistentEnabled,
    setAiTitleGenerationEnabled,
    setStatusBarWidgetEnabled,
    setTaskCompletionNotificationEnabled,
    setAskUserQuestionNotificationEnabled,
  });

  // Save provider (wrapper function with validation logic)
  const handleSaveProviderFromDialog = (data: {
    providerName: string;
    remark: string;
    apiKey: string;
    apiUrl: string;
    jsonConfig: string;
  }) => {
    if (!data.providerName) {
      showAlert('warning', t('common.warning'), t('toast.pleaseEnterProviderName'));
      return;
    }

    // Parse JSON configuration
    let parsedConfig;
    try {
      parsedConfig = JSON.parse(data.jsonConfig || '{}');
    } catch (e) {
      showAlert('error', t('common.error'), t('toast.invalidJsonConfig'));
      return;
    }

    const updates: Record<string, any> = {
      name: data.providerName,
      remark: data.remark,
      websiteUrl: null, // Clear potentially existing legacy field to avoid display confusion
      settingsConfig: parsedConfig,
    };

    const isAdding = !providerDialog.provider;

    if (isAdding) {
      // Add new provider
      const newProvider = {
        id: crypto.randomUUID ? crypto.randomUUID() : Date.now().toString(),
        ...updates,
      };
      sendAction(UPSTREAM.ADD_PROVIDER, JSON.stringify(newProvider));
      addToast(t('toast.providerAdded'), 'success');
    } else {
      // Update existing provider
      if (!providerDialog.provider) return;

      const providerId = providerDialog.provider.id;
      // Check if the currently edited provider is active
      // Prefer the latest state from providers list; fall back to dialog state if not found
      const currentProviderItem =
        providers.find((p) => p.id === providerId) || providerDialog.provider;
      const isActive = currentProviderItem.isActive;

      const updateData = {
        id: providerId,
        updates,
      };
      sendAction(UPSTREAM.UPDATE_PROVIDER, JSON.stringify(updateData));
      addToast(t('toast.providerUpdated'), 'success');

      // If this is the currently active provider, immediately re-apply the configuration after update
      if (isActive) {
        syncActiveProviderModelMapping({
          ...currentProviderItem,
          settingsConfig: parsedConfig,
        });
        // Use setTimeout for a slight delay to ensure update_provider finishes first
        setTimeout(() => {
          sendAction(UPSTREAM.SWITCH_PROVIDER, JSON.stringify({ id: providerId }));
        }, 100);
      }
    }

    handleCloseProviderDialog();
    setLoading(true);
  };

  // Save Codex provider (wrapper function with validation logic)
  const handleSaveCodexProviderFromDialog = (providerData: CodexProviderConfig) => {
    handleSaveCodexProvider(providerData);
  };

  // Save OpenCode provider (wrapper function with validation logic)
  const handleSaveOpenCodeProviderFromDialog = (providerData: OpenCodeProviderConfig) => {
    handleSaveOpenCodeProvider(providerData);
  };

  // Save agent (wrapper function with validation logic)
  const handleSaveAgentFromDialog = (data: { name: string; prompt: string }) => {
    handleSaveAgent(data);
  };

  return (
    <div className={styles.settingsPage}>
      {/* Top header bar */}
      <SettingsHeader onClose={onClose} version={APP_VERSION} />

      {/* Main content */}
      <div className={styles.settingsMain}>
        {/* Sidebar */}
        <SettingsSidebar
          currentTab={currentTab}
          onTabChange={handleTabChange}
          isCollapsed={isCollapsed}
          onToggleCollapse={toggleManualCollapse}
          disabledTabs={disabledTabs}
          onDisabledTabClick={() => addToast(t('settings.codexFeatureUnavailable'), 'warning')}
          providerCount={providers.length}
          agentCount={agents.length}
        />

        {/* Content area */}
        <div
          className={`${styles.settingsContent} ${currentTab === 'providers' ? styles.providerSettingsContent : ''}`}
        >
          {/* Basic configuration */}
          <SettingsTabPanel active={currentTab === 'basic'}>
            <BasicConfigSection
              theme={themePreference}
              onThemeChange={setThemePreference}
              resolvedTheme={resolvedTheme}
              fontSizeLevel={fontSizeLevel}
              onFontSizeLevelChange={setFontSizeLevel}
              nodePath={nodePath}
              onNodePathChange={setNodePath}
              onSaveNodePath={handleSaveNodePath}
              savingNodePath={savingNodePath}
              nodeVersion={nodeVersion}
              minNodeVersion={minNodeVersion}
              workingDirectory={workingDirectory}
              onWorkingDirectoryChange={setWorkingDirectory}
              onSaveWorkingDirectory={handleSaveWorkingDirectory}
              savingWorkingDirectory={savingWorkingDirectory}
              claudeConfigDir={claudeConfigDir}
              onClaudeConfigDirChange={setClaudeConfigDir}
              onSaveClaudeConfigDir={handleSaveClaudeConfigDir}
              savingClaudeConfigDir={savingClaudeConfigDir}
              editorFontConfig={editorFontConfig}
              uiFontConfig={uiFontConfig}
              codeFontConfig={codeFontConfig}
              onUiFontSelectionChange={handleUiFontSelectionChange}
              onSaveUiFontCustomPath={handleSaveUiFontCustomPath}
              onBrowseUiFontFile={handleBrowseUiFontFile}
              onCodeFontSelectionChange={handleCodeFontSelectionChange}
              onSaveCodeFontCustomPath={handleSaveCodeFontCustomPath}
              onBrowseCodeFontFile={handleBrowseCodeFontFile}
              streamingEnabled={streamingEnabled}
              onStreamingEnabledChange={handleStreamingEnabledChange}
              showThinkingEnabled={showThinkingEnabled}
              onShowThinkingEnabledChange={handleShowThinkingEnabledChange}
              sendShortcut={sendShortcut}
              onSendShortcutChange={handleSendShortcutChange}
              autoOpenFileEnabled={autoOpenFileEnabled}
              onAutoOpenFileEnabledChange={handleAutoOpenFileEnabledChange}
              chatBgColor={chatBgColor}
              onChatBgColorChange={setChatBgColor}
              userMsgColor={userMsgColor}
              onUserMsgColorChange={setUserMsgColor}
              chatBarColor={chatBarColor}
              onChatBarColorChange={setChatBarColor}
              diffTheme={diffTheme}
              onDiffThemeChange={setDiffTheme}
              diffExpandedByDefault={diffExpandedByDefault}
              bashGroupDefaultCollapsed={bashGroupDefaultCollapsed}
              onBashGroupDefaultCollapsedChange={setBashGroupDefaultCollapsed}
              onDiffExpandedByDefaultChange={setDiffExpandedByDefault}
              commitGenerationEnabled={commitGenerationEnabled}
              onCommitGenerationEnabledChange={(enabled) => {
                handleCommitGenerationEnabledChange(enabled);
                addToast(t('toast.restartRequired'), 'warning');
              }}
              mcpGatewayEnabled={mcpGatewayEnabled}
              onMcpGatewayEnabledChange={handleMcpGatewayEnabledChange}
              sessionGitMatchingEnabled={sessionGitMatchingEnabled}
              onSessionGitMatchingEnabledChange={handleSessionGitMatchingEnabledChange}
              claudeUltracodeEnabled={claudeUltracodeEnabled}
              onClaudeUltracodeEnabledChange={handleClaudeUltracodeEnabledChange}
              cliPersistentEnabled={cliPersistentEnabled}
              onCliPersistentEnabledChange={handleCliPersistentEnabledChange}
              statusBarWidgetEnabled={statusBarWidgetEnabled}
              onStatusBarWidgetEnabledChange={(enabled) => {
                handleStatusBarWidgetEnabledChange(enabled);
                addToast(t('toast.restartRequired'), 'warning');
              }}
              aiTitleGenerationEnabled={aiTitleGenerationEnabled}
              onAiTitleGenerationEnabledChange={handleAiTitleGenerationEnabledChange}
              newSessionConfirmEnabled={!skipNewSessionConfirm}
              onNewSessionConfirmEnabledChange={(enabled) => {
                // Optimistic local update so the toggle reflects instantly even if
                // the CustomEvent loops back. persistNewSessionConfirmEnabled writes
                // to localStorage and dispatches the sync event for other surfaces.
                setSkipNewSessionConfirm(!enabled);
                persistNewSessionConfirmEnabled(enabled);
              }}
              taskCompletionNotificationEnabled={taskCompletionNotificationEnabled}
              onTaskCompletionNotificationEnabledChange={
                handleTaskCompletionNotificationEnabledChange
              }
              askUserQuestionNotificationEnabled={askUserQuestionNotificationEnabled}
              onAskUserQuestionNotificationEnabledChange={
                handleAskUserQuestionNotificationEnabledChange
              }
              detailedOutputEnabled={detailedOutputEnabled}
              onDetailedOutputEnabledChange={handleDetailedOutputEnabledChange}
              permissionDialogTimeoutSeconds={permissionDialogTimeoutSeconds}
              onPermissionDialogTimeoutChange={handlePermissionDialogTimeoutChange}
              currentProvider={currentProvider}
              avatarConfig={avatarConfig}
              onAssistantAvatarChange={onAssistantAvatarChange}
              onUserAvatarChange={onUserAvatarChange}
              onUploadAssistantAvatar={onUploadAssistantAvatar}
              onUploadUserAvatar={onUploadUserAvatar}
            />
          </SettingsTabPanel>

          {/* Provider management (Claude + Codex internal tab switching) */}
          <SettingsTabPanel active={currentTab === 'providers'}>
            <ProviderTabSection
              currentProvider={currentProvider}
              initialSubTab={initialProviderSubTab}
              providers={providers}
              loading={loading}
              onAddProvider={handleAddProvider}
              onEditProvider={handleEditProvider}
              onDeleteProvider={handleDeleteProvider}
              onSwitchProvider={handleSwitchProvider}
              codexProviders={codexProviders}
              codexLoading={codexLoading}
              onAddCodexProvider={handleAddCodexProvider}
              onEditCodexProvider={handleEditCodexProvider}
              onDeleteCodexProvider={handleDeleteCodexProvider}
              onSwitchCodexProvider={handleSwitchCodexProvider}
              onRevokeCodexLocalConfigAuthorization={handleRevokeCodexLocalConfigAuthorization}
              openCodeProviders={openCodeProviders}
              openCodeLoading={openCodeLoading}
              onAddOpenCodeProvider={handleAddOpenCodeProvider}
              onEditOpenCodeProvider={handleEditOpenCodeProvider}
              onDeleteOpenCodeProvider={handleDeleteOpenCodeProvider}
              onSwitchOpenCodeProvider={handleSwitchOpenCodeProvider}
              onRevokeOpenCodeLocalConfigAuthorization={
                handleRevokeOpenCodeLocalConfigAuthorization
              }
              addToast={addToast}
            />
          </SettingsTabPanel>

          {/* Model registry */}
          <SettingsTabPanel active={currentTab === 'models'}>
            <ModelRegistrySection addToast={addToast} />
          </SettingsTabPanel>

          {/* CLI environment check */}
          <SettingsTabPanel active={currentTab === 'dependencies'}>
            <CliEnvironmentSection isActive={currentTab === 'dependencies'} />
          </SettingsTabPanel>

          {/* Claude hooks management */}
          <SettingsTabPanel active={currentTab === 'hooks'}>
            <HooksSection isActive={currentTab === 'hooks'} />
          </SettingsTabPanel>

          {/* MCP servers */}
          <SettingsTabPanel active={currentTab === 'mcp'}>
            <PlaceholderSection type="mcp" currentProvider={currentProvider} />
          </SettingsTabPanel>

          {/* Permissions configuration */}
          <SettingsTabPanel active={currentTab === 'permissions'}>
            {currentProvider === 'codex' ? (
              <PermissionsSection
                codexSandboxMode={codexSandboxMode}
                onCodexSandboxModeChange={handleCodexSandboxModeChange}
              />
            ) : (
              <PlaceholderSection type="permissions" currentProvider={currentProvider} />
            )}
          </SettingsTabPanel>

          {/* Prompt enhancer configuration */}
          <SettingsTabPanel active={currentTab === 'promptEnhancer'}>
            <PromptEnhancerSection
              promptEnhancerConfig={promptEnhancerConfig}
              onPromptEnhancerProviderChange={handlePromptEnhancerProviderChange}
              onPromptEnhancerModelChange={handlePromptEnhancerModelChange}
            />
          </SettingsTabPanel>

          {/* Commit AI configuration */}
          <SettingsTabPanel active={currentTab === 'commit'}>
            <CommitSection
              commitAiConfig={commitAiConfig}
              onCommitAiProviderChange={handleCommitAiProviderChange}
              onCommitAiModelChange={handleCommitAiModelChange}
              commitPrompt={commitPrompt}
              projectCommitPrompt={projectCommitPrompt}
              onCommitPromptChange={setCommitPrompt}
              onProjectCommitPromptChange={setProjectCommitPrompt}
              onSaveCommitPrompt={handleSaveCommitPrompt}
              onSaveProjectCommitPrompt={handleSaveProjectCommitPrompt}
              savingCommitPrompt={savingCommitPrompt}
              savingProjectCommitPrompt={savingProjectCommitPrompt}
            />
          </SettingsTabPanel>

          {/* Agents */}
          <SettingsTabPanel active={currentTab === 'agents'}>
            <AgentSection
              agents={agents}
              loading={agentsLoading}
              onAdd={handleAddAgent}
              onEdit={handleEditAgent}
              onDelete={handleDeleteAgent}
              onExport={handleExportAgents}
              onImport={handleImportAgentsFile}
            />
          </SettingsTabPanel>

          {/* Prompts */}
          <SettingsTabPanel active={currentTab === 'prompts'}>
            <PromptSection
              currentProvider={currentProvider}
              onSuccess={(msg) => addToast(msg, 'success')}
            />
          </SettingsTabPanel>

          {/* Skills */}
          <SettingsTabPanel active={currentTab === 'skills'}>
            <SkillsSettingsSection currentProvider={currentProvider} />
          </SettingsTabPanel>

          {/* Other settings */}
          <SettingsTabPanel active={currentTab === 'other'}>
            <OtherSettingsSection
              historyCompletionEnabled={historyCompletionEnabled}
              onHistoryCompletionEnabledChange={(enabled) => {
                setHistoryCompletionEnabled(enabled);
                localStorage.setItem('historyCompletionEnabled', enabled.toString());
                // Dispatch custom event for same-tab sync (localStorage 'storage' event only fires for cross-tab)
                window.dispatchEvent(
                  new CustomEvent('historyCompletionChanged', { detail: { enabled } }),
                );
              }}
            />
          </SettingsTabPanel>

          {/* Usage statistics */}
          <SettingsTabPanel active={currentTab === 'usage'}>
            <UsageStatistics />
          </SettingsTabPanel>

          {/* Version History */}
          <SettingsTabPanel active={currentTab === 'versionHistory'}>
            <VersionHistorySection />
          </SettingsTabPanel>
        </div>
      </div>

      {/* All dialogs (alert, confirm, provider, agent, prompt, codex) */}
      <SettingsDialogs
        alertDialog={alertDialog}
        onCloseAlert={closeAlert}
        providerDialog={providerDialog}
        deleteConfirm={deleteConfirm}
        onCloseProviderDialog={handleCloseProviderDialog}
        onSaveProvider={handleSaveProviderFromDialog}
        onDeleteProvider={handleDeleteProvider}
        onConfirmDeleteProvider={confirmDeleteProvider}
        onCancelDeleteProvider={cancelDeleteProvider}
        codexProviderDialog={codexProviderDialog}
        deleteCodexConfirm={deleteCodexConfirm}
        onCloseCodexProviderDialog={handleCloseCodexProviderDialog}
        onSaveCodexProvider={handleSaveCodexProviderFromDialog}
        onConfirmDeleteCodexProvider={confirmDeleteCodexProvider}
        onCancelDeleteCodexProvider={cancelDeleteCodexProvider}
        openCodeProviderDialog={openCodeProviderDialog}
        deleteOpenCodeConfirm={deleteOpenCodeConfirm}
        onCloseOpenCodeProviderDialog={handleCloseOpenCodeProviderDialog}
        onSaveOpenCodeProvider={handleSaveOpenCodeProviderFromDialog}
        onConfirmDeleteOpenCodeProvider={confirmDeleteOpenCodeProvider}
        onCancelDeleteOpenCodeProvider={cancelDeleteOpenCodeProvider}
        agentDialog={agentDialog}
        deleteAgentConfirm={deleteAgentConfirm}
        onCloseAgentDialog={handleCloseAgentDialog}
        onSaveAgent={handleSaveAgentFromDialog}
        onConfirmDeleteAgent={confirmDeleteAgent}
        onCancelDeleteAgent={cancelDeleteAgent}
        agentExportDialog={agentExportDialog}
        agentImportPreviewDialog={agentImportPreviewDialog}
        agents={agents}
        onCloseAgentExportDialog={handleCloseAgentExportDialog}
        onConfirmAgentExport={handleConfirmAgentExport}
        onCloseAgentImportPreview={handleCloseAgentImportPreview}
        onSaveImportedAgents={handleSaveImportedAgents}
        addToast={addToast}
      />

      {/* Toast notifications */}
      <ToastContainer messages={toasts} onDismiss={dismissToast} />
    </div>
  );
};

export default SettingsView;
