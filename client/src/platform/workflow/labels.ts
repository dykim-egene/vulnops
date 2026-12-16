import type { ActionName, Step, TriggerType, WorkflowStatus } from '../../api/workflow';
import { t, type MessageKey } from '../../shared/i18n';

const TRIGGERS: Record<TriggerType, MessageKey> = {
  record_created: 'workflow.trigger.record_created',
  record_updated: 'workflow.trigger.record_updated',
  record_created_or_updated: 'workflow.trigger.record_created_or_updated',
  manual: 'workflow.trigger.manual',
  api: 'workflow.trigger.api',
  subflow: 'workflow.trigger.subflow',
  scheduled: 'workflow.trigger.scheduled',
  event: 'workflow.trigger.event',
  sla: 'workflow.trigger.sla',
};

const STATUSES: Record<WorkflowStatus, MessageKey> = {
  draft: 'workflow.status.draft',
  published: 'workflow.status.published',
  inactive: 'workflow.status.inactive',
};

const ACTION_LABELS: Record<ActionName, MessageKey> = {
  lookup_record: 'workflow.action.lookup_record',
  lookup_records: 'workflow.action.lookup_records',
  create_record: 'workflow.action.create_record',
  update_record: 'workflow.action.update_record',
  delete_record: 'workflow.action.delete_record',
  script: 'workflow.action.script',
  rest: 'workflow.action.rest',
  send_notification: 'workflow.action.send_notification',
  fire_event: 'workflow.action.fire_event',
  set_variable: 'workflow.action.set_variable',
  log: 'workflow.action.log',
  assign: 'workflow.action.assign',
};

const RUN_STATES: Record<string, MessageKey> = {
  running: 'workflow.run.running',
  waiting: 'workflow.run.waiting',
  completed: 'workflow.run.completed',
  cancelled: 'workflow.run.cancelled',
  error: 'workflow.run.error',
  needs_check: 'workflow.run.needs_check',
  retrying: 'workflow.run.retrying',
  skipped: 'workflow.run.skipped',
};

export const triggerLabel = (type: TriggerType): string => t(TRIGGERS[type] ?? 'workflow.trigger.api');
export const statusLabel = (s: WorkflowStatus): string => t(STATUSES[s]);
export const actionLabel = (a: ActionName): string => t(ACTION_LABELS[a]);
export const runStateLabel = (s: string | undefined): string => (s && RUN_STATES[s] ? t(RUN_STATES[s]) : (s ?? ''));

/** 카드에 보이는 스텝 이름 */
export function stepLabel(step: Step): string {
  if (step.type === 'if') return t('workflow.step.if');
  if (step.type === 'end') return step.state === 'cancelled' ? t('workflow.step.endCancelled') : t('workflow.step.end');
  if (step.type === 'user_task') return step.label ? `${t('workflow.step.user_task')}: ${step.label}` : t('workflow.step.user_task');
  if (step.type === 'approval') return t('workflow.step.approval');
  if (step.type === 'go_to_stage') return `${t('workflow.step.go_to_stage')} → ${step.stage}`;
  if (step.type === 'try') return t('workflow.step.try');
  if (step.type === 'switch') return t('workflow.step.switch');
  if (step.type === 'for_each') return t('workflow.step.for_each');
  if (step.type === 'until') return t('workflow.step.until');
  if (step.type === 'wait') return t('workflow.step.wait');
  if (step.type === 'parallel') return t('workflow.step.parallel');
  if (step.type === 'sub_tasks') return t('workflow.step.sub_tasks');
  if (step.type === 'custom_action') return step.action ? `${t('workflow.step.custom_action')}: ${step.action}` : t('workflow.step.custom_action');
  if (step.type === 'subflow') return step.workflow ? `${t('workflow.step.subflow')}: ${step.workflow}` : t('workflow.step.subflow');
  return actionLabel(step.action);
}
