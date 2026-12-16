import type { SlaMeasurement } from '../../api/sla';
import { t } from '../../shared/i18n';

/** 업무 시간의 길이. 하루 근무 시간이 시간표마다 달라 일 단위로 바꾸지 않는다 (P-16 §9) */
export function slaTime(seconds: number): string {
  const minutes = Math.floor(Math.abs(seconds) / 60);
  const h = Math.floor(minutes / 60);
  const m = minutes % 60;
  if (minutes === 0) return t('sla.underMinute');
  if (h === 0) return t('sla.minutes', { m });
  return m === 0 ? t('sla.hours', { h }) : t('sla.hoursMinutes', { h, m });
}

export const isOpen = (m: SlaMeasurement) => m.state === 'running' || m.state === 'paused';

/** 열린 측정은 남은 시간으로, 끝난 측정은 기록된 결과로 판단한다 */
export const isLate = (m: SlaMeasurement) => (isOpen(m) ? m.remaining_seconds <= 0 : m.state === 'completed' && m.breached);

export function slaLabel(m: SlaMeasurement): string {
  if (m.state === 'cancelled') return t('sla.cancelled');
  if (m.state === 'completed') return t(m.breached ? 'sla.missed' : 'sla.met');
  const time = slaTime(m.remaining_seconds);
  if (m.state === 'paused') return t(isLate(m) ? 'sla.pausedOver' : 'sla.pausedLeft', { time });
  return t(isLate(m) ? 'sla.over' : 'sla.left', { time });
}
