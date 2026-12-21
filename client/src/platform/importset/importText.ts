import { ApiError } from '../../api/http';
import type { ImportSet, ImportState, MapResult, RowState } from '../../api/importSet';
import { t } from '../../shared/i18n';

/** 서버 오류의 사용자 문구. 필드 오류가 있으면 함께 보인다 */
export function errorText(e: unknown): string {
  if (!(e instanceof ApiError)) return String(e);
  return e.errors.length > 0 ? [e.message, ...e.errors.map((x) => x.message)].join(' ') : e.message;
}

export const stateLabel = (state: ImportState): string => t(`import.state.${state}`);
export const rowStateLabel = (state: RowState): string => t(`import.rowState.${state}`);
export const actionLabel = (action: MapResult['action']): string => t(`import.action.${action}`);

/** 처리한 행의 비율 (0~100). 실행 전이면 0 */
export function progress(set: ImportSet): number {
  if (set.total_rows === 0) return 100;
  return Math.round(((set.total_rows - set.pending_rows) / set.total_rows) * 100);
}

export const canRun = (s: ImportState) => s === 'loaded' || s === 'cancelled';
export const canRerunErrors = (s: ImportState) => s === 'completed_with_errors' || s === 'failed' || s === 'cancelled';
export const canCancel = (s: ImportState) => s === 'queued' || s === 'running';
export const canPreview = (s: ImportState) => !canCancel(s);
