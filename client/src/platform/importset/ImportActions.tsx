import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import {
  ACTIVE_STATES,
  cancelImport,
  fetchImportSet,
  importKeys,
  previewImport,
  runImport,
  type ImportSet,
  type Preview,
} from '../../api/importSet';
import { t } from '../../shared/i18n';
import { PreviewView } from './PreviewView';
import { ResultSummary } from './ResultSummary';
import { RowsView } from './RowsView';
import { canCancel, canPreview, canRerunErrors, canRun, errorText } from './importText';
import styles from './importset.module.css';

/** 진행 중이면 상태를 다시 읽는다 */
export const POLL_MS = 2000;

/** 가져오기 한 건. 실행 중이면 {@link POLL_MS}마다 다시 읽는다 */
export function useImportSet(id: string | null) {
  return useQuery({
    queryKey: importKeys.set(id ?? ''),
    queryFn: () => fetchImportSet(id ?? ''),
    enabled: id !== null,
    refetchInterval: (q) => (q.state.data && ACTIVE_STATES.includes(q.state.data.state) ? POLL_MS : false),
  });
}

/**
 * 상태·건수와 [미리 실행]·[실행]·[실패한 행 다시 실행]·[취소], 행별 결과 (P-14 §10). 데이터 가져오기 화면과 가져오기 이력 폼이 같이 쓴다.
 *
 * @param onChanged 상태가 바뀌었을 때 (폼 다시 읽기)
 */
export function ImportActions({ set, onChanged }: { set: ImportSet; onChanged?: () => void }) {
  const queryClient = useQueryClient();
  const [preview, setPreview] = useState<Preview | null>(null);
  const done = (next: ImportSet) => {
    queryClient.setQueryData(importKeys.set(next.sys_id), next);
    void queryClient.invalidateQueries({ queryKey: ['import', 'rows', next.sys_id] });
    setPreview(null);
    onChanged?.();
  };
  const run = useMutation({ mutationFn: (onlyErrors: boolean) => runImport(set.sys_id, onlyErrors), onSuccess: done });
  const cancel = useMutation({ mutationFn: () => cancelImport(set.sys_id), onSuccess: done });
  const check = useMutation({ mutationFn: () => previewImport(set.sys_id), onSuccess: setPreview });
  const busy = run.isPending || cancel.isPending || check.isPending;
  const error = run.error ?? cancel.error ?? check.error;

  return (
    <div className={styles.steps}>
      <ResultSummary set={set} />
      <div className={styles.toolbar}>
        {canPreview(set.state) && (
          <button type="button" disabled={busy} onClick={() => check.mutate()}>
            {check.isPending ? t('import.previewing') : t('import.preview')}
          </button>
        )}
        {canRun(set.state) && (
          <button type="button" disabled={busy} onClick={() => run.mutate(false)}>
            {set.state === 'cancelled' ? t('import.continue') : t('import.run')}
          </button>
        )}
        {canRerunErrors(set.state) && set.errors > 0 && (
          <button type="button" disabled={busy} onClick={() => run.mutate(true)}>
            {t('import.rerunErrors')}
          </button>
        )}
        {canCancel(set.state) && (
          <button type="button" disabled={busy} onClick={() => cancel.mutate()}>
            {t('import.cancel')}
          </button>
        )}
      </div>
      {canCancel(set.state) && <p className={styles.muted}>{t('import.runningNote')}</p>}
      {error && (
        <p role="alert" className={styles.bad}>
          {errorText(error)}
        </p>
      )}
      {preview && <PreviewView preview={preview} />}
      <section className={styles.panel} aria-labelledby="import-rows">
        <h2 id="import-rows">{t('import.rows.title')}</h2>
        <RowsView setId={set.sys_id} version={`${set.state}:${set.pending_rows}`} />
      </section>
    </div>
  );
}
