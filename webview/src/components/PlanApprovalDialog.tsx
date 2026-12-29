import { useEffect, useState, useCallback } from 'react';
import { useTranslation } from 'react-i18next';
import { formatCountdown } from '../utils/helpers';
import { useDialogCountdownTimeout } from '../hooks/useDialogCountdownTimeout';
import { useRepaintOnOverlayClose } from '../hooks/useRepaintOnOverlayClose';
import { DEFAULT_PERMISSION_DIALOG_TIMEOUT_SECONDS } from '../utils/permissionDialogTimeout';
import MarkdownBlock from './MarkdownBlock';
import { useDialogResize } from '../hooks/useDialogResize';
import { isEditableEventTarget } from '../utils/isEditableEventTarget';
import './PlanApprovalDialog.css';
import { ChevronDownIcon, ChevronUpIcon, CircleFilledIcon, CircleIcon, ClockIcon, AlertIcon } from './Icons';
import { ClickSpark, GradientText, ProgressRing } from './react-bits';

export interface PlanApprovalRequest {
  requestId: string;
  toolName: string;
  plan?: string;
  allowedPrompts?: { tool: string; prompt: string }[];
  timestamp?: string;
}

interface PlanApprovalDialogProps {
  isOpen: boolean;
  request: PlanApprovalRequest | null;
  onApprove: (requestId: string, targetMode: string) => void;
  onReject: (requestId: string) => void;
  timeoutSeconds?: number;
}

// Execution modes available after plan approval
const EXECUTION_MODES = [
  { id: 'default', labelKey: 'modes.default.label', descriptionKey: 'modes.default.description' },
  { id: 'acceptEdits', labelKey: 'modes.acceptEdits.label', descriptionKey: 'modes.acceptEdits.description' },
  { id: 'auto', labelKey: 'modes.auto.label', descriptionKey: 'modes.auto.description' },
  { id: 'bypassPermissions', labelKey: 'modes.bypassPermissions.label', descriptionKey: 'modes.bypassPermissions.description' },
];

const PlanApprovalDialog = ({
  isOpen,
  request,
  onApprove,
  onReject,
  timeoutSeconds = DEFAULT_PERMISSION_DIALOG_TIMEOUT_SECONDS,
}: PlanApprovalDialogProps) => {
  const { t } = useTranslation();
  const [selectedMode, setSelectedMode] = useState('default');
  const [isCollapsed, setIsCollapsed] = useState(false);
  const { dialogRef, dialogHeight, setDialogHeight, handleResizeStart } = useDialogResize({ minHeight: 200 });

  useRepaintOnOverlayClose(isOpen);

  const handleTimeout = useCallback(() => {
    if (request) {
      onReject(request.requestId);
    }
  }, [request, onReject]);

  const { remainingSeconds, isTimeWarning, markSubmitted } = useDialogCountdownTimeout({
    isOpen,
    requestKey: request?.requestId,
    timeoutSeconds,
    onTimeout: handleTimeout,
  });

  const handleApprove = useCallback(() => {
    if (!request || !markSubmitted()) return;
    onApprove(request.requestId, selectedMode);
  }, [request, selectedMode, markSubmitted, onApprove]);

  const handleReject = useCallback(() => {
    if (!request || !markSubmitted()) return;
    onReject(request.requestId);
  }, [request, markSubmitted, onReject]);

  useEffect(() => {
    if (isOpen && request) {
      setSelectedMode('default');
      setIsCollapsed(false);
      setDialogHeight(null);
    }
  }, [isOpen, request?.requestId, setDialogHeight]);

  // Keyboard event handling
  useEffect(() => {
    if (isOpen && request) {
      const handleKeyDown = (e: KeyboardEvent) => {
        if (isEditableEventTarget(e.target)) {
          return;
        }

        if (e.key === 'Escape') {
          handleReject();
        } else if (e.key === 'Enter') {
          handleApprove();
        }
      };
      window.addEventListener('keydown', handleKeyDown);
      return () => window.removeEventListener('keydown', handleKeyDown);
    }
  }, [isOpen, request, handleApprove, handleReject]);

  if (!isOpen || !request) {
    return null;
  }

  const handleModeChange = (modeId: string) => {
    setSelectedMode(modeId);
  };

  const ringProgress = timeoutSeconds > 0 ? Math.max(0, remainingSeconds / timeoutSeconds) : 0;
  const ringColor = isTimeWarning
    ? 'var(--text-warning, #e0b341)'
    : 'var(--accent-primary, #6d8cff)';

  // Render collapsed mode
  if (isCollapsed) {
    return (
      <div className="permission-dialog-overlay collapsed-mode">
        <div className="plan-approval-dialog-collapsed">
          <div className="collapsed-header">
            <span className="collapsed-title">
              {t('planApproval.title', '计划已准备就绪')}
            </span>
            <span className={`countdown-timer ${isTimeWarning ? 'warning' : ''}`}>
              <ClockIcon size={16} />
              <span className="countdown-time">{formatCountdown(remainingSeconds)}</span>
            </span>
          </div>
          <button
            className="expand-button"
            onClick={() => setIsCollapsed(false)}
            title={t('common.expand', '展开')}
          >
            <ChevronUpIcon size={16} />
          </button>
        </div>
      </div>
    );
  }

  return (
    <div className={`permission-dialog-overlay ${isTimeWarning ? 'warning-mode' : ''}`}>
      <div
        ref={dialogRef}
        className="plan-approval-dialog"
        style={dialogHeight ? { height: dialogHeight, maxHeight: '90vh' } : undefined}
      >
        <div className="u-aurora-strip" />
        {/* Resize handle at the top edge */}
        <div className="plan-approval-resize-handle" onPointerDown={handleResizeStart} />
        {/* Timeout warning notice */}
        {isTimeWarning && (
          <div className="timeout-warning-banner">
            <AlertIcon size={16} />
            <span>{t('planApproval.timeoutWarning', '请尽快做出选择，对话框将在 {{seconds}} 秒后自动关闭', { seconds: remainingSeconds })}</span>
          </div>
        )}

        {/* Header with collapse button and countdown */}
        <div className="plan-approval-dialog-header">
          <div className="header-left">
            <h3 className="plan-approval-dialog-title">
              <GradientText colors={['#6d8cff', '#b06cff']} angle={90}>
                {t('planApproval.title', '计划已准备就绪')}
              </GradientText>
              <span className="u-badge u-badge--accent" style={{ marginLeft: 8, verticalAlign: 'middle' }}>
                {t('planApproval.badge', '计划')}
              </span>
            </h3>
            <p className="plan-approval-dialog-subtitle">
              {t('planApproval.subtitle', 'Claude 已完成规划，准备执行。')}
            </p>
          </div>
          <div className="header-right">
            {/* Countdown ring (react-bits ProgressRing + overlay number) */}
            <div className="u-ring" style={{ width: 34, height: 34 }} title={formatCountdown(remainingSeconds)}>
              <ProgressRing size={34} strokeWidth={3} progress={ringProgress} color={ringColor} decorative />
              <span className="u-ring-num">{formatCountdown(remainingSeconds)}</span>
            </div>
            {/* Collapse button */}
            <button
              className="collapse-button"
              onClick={() => setIsCollapsed(true)}
              title={t('common.collapse', '收起')}
            >
              <ChevronDownIcon size={16} />
            </button>
          </div>
        </div>

        {/* Plan content (markdown) */}
        {request.plan && (
          <div className="plan-approval-content">
            <MarkdownBlock content={request.plan} isStreaming={false} />
          </div>
        )}

        {/* Execution Mode Selection */}
        <div className="plan-approval-mode-section">
          <h4 className="mode-header">
            {t('planApproval.executionMode', '执行模式')}
          </h4>
          <p className="mode-description">
            {t('planApproval.executionModeDescription', '选择 Claude 执行计划的方式：')}
          </p>
          <div className="mode-options">
            {EXECUTION_MODES.map((mode) => (
              <button
                key={mode.id}
                className={`mode-option ${selectedMode === mode.id ? 'selected' : ''}`}
                onClick={() => handleModeChange(mode.id)}
              >
                <div className="mode-radio">
                  {selectedMode === mode.id ? <CircleFilledIcon size={16} /> : <CircleIcon size={16} />}
                </div>
                <div className="mode-content">
                  <div className="mode-label">{t(mode.labelKey, mode.id)}</div>
                  <div className="mode-option-description">{t(mode.descriptionKey, '')}</div>
                </div>
              </button>
            ))}
          </div>
        </div>

        {/* Actions */}
        <div className="plan-approval-dialog-actions">
          <button
            className="action-button secondary"
            onClick={handleReject}
          >
            {t('planApproval.reject', '拒绝')}
          </button>

          <div className="action-buttons-right">
            <ClickSpark>
              <button
                className="action-button primary"
                onClick={handleApprove}
              >
                {t('planApproval.approve', '批准并执行')}
              </button>
            </ClickSpark>
          </div>
        </div>

        {/* Keyboard hints */}
        <div className="plan-approval-hints">
          <span className="hint">
            <kbd>Enter</kbd> {t('planApproval.toApprove', '批准')}
          </span>
          <span className="hint">
            <kbd>Esc</kbd> {t('planApproval.toReject', '拒绝')}
          </span>
        </div>
      </div>
    </div>
  );
};

export default PlanApprovalDialog;
