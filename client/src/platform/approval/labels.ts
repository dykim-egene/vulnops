import { t, type MessageKey } from '../../shared/i18n';

const STATES: Record<string, MessageKey> = {
  pending: 'approval.state.pending',
  approved: 'approval.state.approved',
  rejected: 'approval.state.rejected',
  withdrawn: 'approval.state.withdrawn',
  cancelled: 'approval.state.cancelled',
  requested: 'approval.state.requested',
  no_longer_required: 'approval.state.no_longer_required',
  reassigned: 'approval.state.reassigned',
  cc: 'approval.state.cc',
  waiting: 'approval.state.waiting',
  skipped: 'approval.state.skipped',
  notified: 'approval.state.notified',
  no_approvers: 'approval.state.no_approvers',
  final_approved: 'approval.state.final_approved',
  opposed: 'approval.state.opposed',
};

/** 합의 칸의 결정은 동의 / 반대로 보인다 (§11) */
const AGREE_STATES: Record<string, MessageKey> = {
  approved: 'approval.state.agreed',
  rejected: 'approval.state.disagreed',
};

const KINDS: Record<string, MessageKey> = {
  approve: 'approval.kind.approve',
  agree: 'approval.kind.agree',
  cc: 'approval.kind.cc',
};

/** 결재 상태 문구. 모르는 상태는 값 그대로. 합의 칸(`kind` = agree)의 결정은 동의 / 반대 */
export function stateLabel(state: string | null | undefined, kind?: string): string {
  if (!state) return '';
  const key = (kind === 'agree' ? AGREE_STATES[state] : undefined) ?? STATES[state];
  return key ? t(key) : state;
}

export function kindLabel(kind: string): string {
  const key = KINDS[kind];
  return key ? t(key) : kind;
}

/** 규칙 문구: 한 명 / 모두 / N명 / N% */
export function ruleLabel(rule: string, value: number | null): string {
  switch (rule) {
    case 'one':
      return t('approval.rule.one');
    case 'all':
      return t('approval.rule.all');
    case 'count':
      return t('approval.rule.count', { n: value ?? '' });
    case 'percent':
      return t('approval.rule.percent', { n: value ?? '' });
    default:
      return rule;
  }
}
