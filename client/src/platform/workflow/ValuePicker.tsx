import { useQuery } from '@tanstack/react-query';
import { useEffect, useId, useRef, useState } from 'react';
import { actionKeys, fetchActionValues, fetchValues, workflowKeys, type WorkflowDefinition } from '../../api/workflow';
import { t } from '../../shared/i18n';
import { useDesignerTarget } from './designerTarget';
import { workflowToAction } from './model';
import styles from './workflow.module.css';

/**
 * 값 선택기 (P-13 §3.2): 이 스텝 앞에서 쓸 수 있는 값만 타입과 함께 서버가 준다 (뒤 스텝의 값·비밀 필드는 없다). 고르면 `{{path}}`를 넣는다.
 */
export function ValuePicker({
  workflowId,
  definition,
  step,
  onPick,
}: {
  workflowId: string;
  definition: WorkflowDefinition;
  step: string | null;
  onPick: (path: string) => void;
}) {
  const [open, setOpen] = useState(false);
  const [filter, setFilter] = useState('');
  const listId = useId();
  const ref = useRef<HTMLDivElement>(null);
  const json = JSON.stringify(definition);
  const target = useDesignerTarget();
  const values = useQuery({
    queryKey: target === 'action' ? actionKeys.values(workflowId, step, json) : workflowKeys.values(workflowId, step, json),
    queryFn: () => (target === 'action' ? fetchActionValues(workflowId, workflowToAction(definition), step) : fetchValues(workflowId, definition, step)),
    enabled: open,
    staleTime: 30_000,
  });

  useEffect(() => {
    if (!open) return;
    const close = (e: MouseEvent) => {
      if (ref.current && !ref.current.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener('mousedown', close);
    return () => document.removeEventListener('mousedown', close);
  }, [open]);

  const needle = filter.trim().toLowerCase();
  const shown = (values.data ?? []).filter((v) => !needle || v.path.toLowerCase().includes(needle) || (v.label ?? '').toLowerCase().includes(needle));

  return (
    <div className={styles.picker} ref={ref}>
      <button
        type="button"
        aria-expanded={open}
        aria-controls={listId}
        aria-label={t('workflow.picker.open')}
        title={t('workflow.picker.open')}
        onClick={() => setOpen((o) => !o)}
      >
        {'{ }'}
      </button>
      {open && (
        <div id={listId} className={styles.pickerList} role="dialog" aria-label={t('workflow.picker.title')}>
          <input
            autoFocus
            aria-label={t('workflow.picker.filter')}
            placeholder={t('workflow.picker.filter')}
            value={filter}
            onChange={(e) => setFilter(e.target.value)}
            onKeyDown={(e) => {
              if (e.key === 'Escape') setOpen(false);
            }}
          />
          {values.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
          {values.isError && <p role="alert">{t('admin.loadFailed')}</p>}
          {values.data && shown.length === 0 && <p className={styles.muted}>{t('workflow.picker.empty')}</p>}
          <ul>
            {shown.map((v) => (
              <li key={v.path}>
                <button
                  type="button"
                  onClick={() => {
                    onPick(v.path);
                    setOpen(false);
                  }}
                >
                  <code>{v.path}</code> <span className={styles.muted}>{v.reference ? `${v.type} → ${v.reference}` : v.type}</span>
                  {v.label && <div className={styles.muted}>{v.label}</div>}
                </button>
              </li>
            ))}
          </ul>
        </div>
      )}
    </div>
  );
}
