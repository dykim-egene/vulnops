import { useMutation, useQuery } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { ApiError } from '../../api/http';
import { fetchVersion, publishWorkflow, type VersionInfo, type WorkflowDefinition } from '../../api/workflow';
import { t } from '../../shared/i18n';
import { JsonDiff } from '../admin/JsonDiff';
import { flatten } from './model';
import styles from './workflow.module.css';

/**
 * 게시 (P-13 §9, admin). 지금 버전과의 차이를 보여 주고 변경 내용을 받는다. 이전 버전을 고르면 그 버전을 새 번호로 다시 게시한다(되돌리기).
 * 초안으로 게시하면 먼저 저장한다.
 */
export function PublishDialog({
  workflowId,
  draft,
  versions,
  currentVersion,
  saveFirst,
  onPublished,
  onClose,
}: {
  workflowId: string;
  draft: WorkflowDefinition;
  versions: VersionInfo[];
  currentVersion: number | null;
  saveFirst: () => Promise<void>;
  onPublished: (v: VersionInfo) => void;
  onClose: () => void;
}) {
  const titleId = useId();
  const [from, setFrom] = useState<number | null>(null);
  const [notes, setNotes] = useState('');
  const current = useQuery({
    queryKey: ['workflow', workflowId, 'version', currentVersion],
    queryFn: () => fetchVersion(workflowId, currentVersion as number),
    enabled: currentVersion !== null,
  });
  const source = useQuery({
    queryKey: ['workflow', workflowId, 'version', from],
    queryFn: () => fetchVersion(workflowId, from as number),
    enabled: from !== null,
  });
  const after = from === null ? draft : source.data?.definition;
  const publish = useMutation({
    mutationFn: async () => {
      if (from === null) await saveFirst();
      return publishWorkflow(workflowId, notes.trim(), from ?? undefined);
    },
    onSuccess: onPublished,
  });

  return (
    <div className={styles.backdrop}>
      <div role="dialog" aria-modal="true" aria-labelledby={titleId} className={styles.dialog}>
        <h2 id={titleId}>{t('workflow.publish.title')}</h2>
        <label>
          {t('workflow.publish.source')}
          <select value={from ?? ''} onChange={(e) => setFrom(e.target.value ? Number(e.target.value) : null)}>
            <option value="">{t('workflow.publish.fromDraft')}</option>
            {versions.map((v) => (
              <option key={v.version} value={v.version}>
                {t('workflow.publish.fromVersion', {
                  version: v.version,
                  notes: v.notes ?? '',
                })}
              </option>
            ))}
          </select>
        </label>
        <h3>{currentVersion === null ? t('workflow.publish.first') : t('workflow.publish.diff', { version: currentVersion })}</h3>
        {(current.isPending && currentVersion !== null) || (from !== null && source.isPending) ? (
          <p className={styles.muted}>{t('page.loading')}</p>
        ) : (
          <JsonDiff before={current.data?.definition ? flatten(current.data.definition) : null} after={after ? flatten(after) : null} />
        )}
        <label>
          {t('workflow.publish.notes')}
          <textarea rows={3} value={notes} onChange={(e) => setNotes(e.target.value)} required />
        </label>
        {publish.isError && (
          <div role="alert">
            <p>{publish.error instanceof ApiError ? publish.error.message : String(publish.error)}</p>
            {publish.error instanceof ApiError && publish.error.errors.length > 0 && (
              <ul>
                {publish.error.errors.map((e) => (
                  <li key={e.field}>
                    <code>{e.field}</code> {e.message}
                  </li>
                ))}
              </ul>
            )}
          </div>
        )}
        <div className={styles.buttons}>
          <button type="button" className={styles.primary} disabled={!notes.trim() || publish.isPending} onClick={() => publish.mutate()}>
            {t('workflow.publish.submit')}
          </button>
          <button type="button" onClick={onClose}>
            {t('common.cancel')}
          </button>
        </div>
      </div>
    </div>
  );
}
