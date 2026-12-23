import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { Link } from 'react-router';
import { ApiError } from '../../api/http';
import type { FieldInfo } from '../../api/ui';
import {
  claimTask,
  completeTask,
  fetchRecordWorkflow,
  startWorkflow,
  taskKeys,
  type RunProgress,
  type TaskOutcomeView,
  type WorkflowTask,
} from '../../api/workflow';
import { useDateSettings } from '../../app/shell/queries';
import { DEFAULT_DATE_SETTINGS, formatDateTime } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { ReferenceField } from '../fields/ReferenceField';
import { runStateLabel } from './labels';
import styles from './progress.module.css';

interface Props {
  table: string;
  sysId: string;
  /** 폼에 저장하지 않은 변경이 있는지 (작업을 끝내면 폼을 다시 읽는다) */
  dirty: boolean;
  /** 작업 결과의 필수 필드: 폼에서 바꾼 값 (API 형식) */
  fieldValues: (names: string[]) => Record<string, unknown>;
  /** 작업을 끝내거나 워크플로우를 시작한 뒤 폼을 다시 읽는다 */
  onChanged: () => void;
}

/**
 * 업무 폼 위의 워크플로우 영역 (P-13 §5·§6.1): 진행 표시줄, 열린 작업의 가져가기·결과 버튼, 수동 시작 버튼, 결재 문서 링크.
 * 스텝의 입력·출력은 보이지 않는다 (§13). 권한은 서버가 판단하고 화면은 `can_*`만 따른다.
 */
export function WorkflowBar({ table, sysId, dirty, fieldValues, onChanged }: Props) {
  const client = useQueryClient();
  const status = useQuery({ queryKey: taskKeys.record(table, sysId), queryFn: () => fetchRecordWorkflow(table, sysId) });
  const [error, setError] = useState<string | null>(null);
  const [completing, setCompleting] = useState<{ task: WorkflowTask; outcome: TaskOutcomeView } | null>(null);
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;

  const refresh = () => {
    void client.invalidateQueries({ queryKey: taskKeys.all });
    onChanged();
  };
  const fail = (e: unknown) => setError(e instanceof ApiError ? e.message : String(e));
  const claim = useMutation({
    mutationFn: (id: string) => claimTask(id),
    onSuccess: () => {
      setError(null);
      void client.invalidateQueries({ queryKey: taskKeys.all });
    },
    onError: fail,
  });
  const start = useMutation({
    mutationFn: (workflow: string) => startWorkflow(workflow, table, sysId),
    onSuccess: () => {
      setError(null);
      refresh();
    },
    onError: fail,
  });

  if (!status.data) return null;
  const { progress, tasks, manual } = status.data;
  const open = tasks.filter((x) => x.state === 'open');
  if (!progress && open.length === 0 && manual.length === 0) return null;
  const confirmLeave = () => !dirty || window.confirm(t('form.reloadConfirm'));

  return (
    <section className={styles.bar} aria-label={t('workflow.work.progress')}>
      {progress && <ProgressBar progress={progress} />}
      {open.map((task) => (
        <div key={task.sys_id} className={styles.task}>
          <span className={styles.taskLabel}>{task.label}</span>
          {task.due_on && (
            <span className={task.overdue ? styles.badge : styles.muted}>
              {task.overdue ? t('workflow.work.overdue') : t('workflow.work.due', { time: formatDateTime(task.due_on, dates) })}
            </span>
          )}
          <span className={styles.muted}>
            {task.assigned_to_name
              ? t('workflow.work.assignedTo', { name: task.assigned_to_name })
              : task.assignment_group_name
                ? t('workflow.work.group', { name: task.assignment_group_name })
                : null}
          </span>
          {task.can_claim && (
            <button type="button" disabled={claim.isPending} onClick={() => claim.mutate(task.sys_id)}>
              {t('workflow.work.claim')}
            </button>
          )}
          {task.can_complete &&
            (task.outcomes ?? []).map((o) => (
              <button
                key={o.id}
                type="button"
                className={styles.outcome}
                onClick={() => {
                  if (!confirmLeave()) return;
                  setError(null);
                  setCompleting({ task, outcome: o });
                }}
              >
                {o.label}
              </button>
            ))}
        </div>
      ))}
      {manual.length > 0 && (
        <div className={styles.task}>
          {manual.map((m) => (
            <button
              key={m.sys_id}
              type="button"
              disabled={start.isPending}
              onClick={() => {
                if (confirmLeave()) start.mutate(m.sys_id);
              }}
            >
              {t('workflow.work.start', { name: m.name })}
            </button>
          ))}
        </div>
      )}
      {error && <p role="alert">{error}</p>}
      {completing && (
        <CompleteDialog
          task={completing.task}
          outcome={completing.outcome}
          fieldValues={fieldValues}
          onClose={() => setCompleting(null)}
          onDone={() => {
            setCompleting(null);
            refresh();
          }}
        />
      )}
    </section>
  );
}

/** 진행 표시줄만 (작업·시작 버튼 없음). 읽기 전용 화면용 — 포털의 내 요청 한 건 보기 (P-15 §B.4) */
export function WorkflowProgressOnly({ table, sysId }: { table: string; sysId: string }) {
  const status = useQuery({ queryKey: taskKeys.record(table, sysId), queryFn: () => fetchRecordWorkflow(table, sysId), retry: false });
  const progress = status.data?.progress;
  if (!progress) return null;
  return (
    <section className={styles.bar} aria-label={t('workflow.work.progress')}>
      <ProgressBar progress={progress} />
    </section>
  );
}

function ProgressBar({ progress }: { progress: RunProgress }) {
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const ended = progress.status === 'cancelled' || progress.status === 'error';
  return (
    <div className={styles.progress}>
      <ol className={styles.stages} aria-label={progress.name ?? t('workflow.work.progress')}>
        {progress.stages.map((s) => (
          <li
            key={s.id}
            className={s.state === 'done' ? styles.done : s.state === 'current' ? (ended ? styles.stopped : styles.current) : styles.pending}
            aria-current={s.state === 'current' ? 'step' : undefined}
          >
            <span className={styles.stageLabel}>{s.label}</span>
            {s.state === 'done' && (
              <span className={styles.stageMeta}>{[s.completed_by, formatDateTime(s.completed_on ?? null, dates)].filter(Boolean).join(' · ')}</span>
            )}
            {s.state === 'current' && (
              <span className={styles.stageMeta}>
                {[s.assignee, s.entered_on ? t('workflow.work.since', { time: formatDateTime(s.entered_on, dates) }) : null]
                  .filter(Boolean)
                  .join(' · ')}
              </span>
            )}
          </li>
        ))}
      </ol>
      {progress.status !== 'running' && progress.status !== 'waiting' && (
        <span className={ended ? styles.statusBad : styles.statusOk}>{runStateLabel(progress.status)}</span>
      )}
      {progress.approval && (
        <Link className={styles.approvalLink} to={`/app/approvals/${progress.approval}`}>
          {t('workflow.work.approval')}
        </Link>
      )}
    </div>
  );
}

const REFERENCE: FieldInfo = {
  label: '',
  type: 'reference',
  mandatory: false,
  read_only: false,
  max_length: null,
  choices: null,
  reference: 'sys_user',
  reference_display: 'name',
  attributes: {},
  default_value: null,
  auto_number: false,
  can_read: true,
  can_write: true,
};

function CompleteDialog({
  task,
  outcome,
  fieldValues,
  onClose,
  onDone,
}: {
  task: WorkflowTask;
  outcome: TaskOutcomeView;
  fieldValues: (names: string[]) => Record<string, unknown>;
  onClose: () => void;
  onDone: () => void;
}) {
  const titleId = useId();
  const commentsId = useId();
  const userId = useId();
  const groupId = useId();
  const [comments, setComments] = useState('');
  const [next, setNext] = useState<{ user?: { sysId: string; name: string }; group?: { sysId: string; name: string } }>({});
  const submit = useMutation({
    mutationFn: () =>
      completeTask(task.sys_id, {
        outcome: outcome.id,
        comments: comments.trim() || undefined,
        fields: outcome.mandatory_fields?.length ? fieldValues(outcome.mandatory_fields) : undefined,
        next: outcome.choose_next ? { user: next.user?.sysId, group: next.group?.sysId } : undefined,
      }),
    onSuccess: onDone,
  });
  const missingComment = outcome.comment_required && !comments.trim();
  const missingNext = outcome.choose_next && !next.user && !next.group;
  const fieldErrors = submit.error instanceof ApiError ? (submit.error.errors ?? []) : [];

  return (
    <div className={styles.backdrop}>
      <div role="dialog" aria-modal="true" aria-labelledby={titleId} className={styles.dialog}>
        <h2 id={titleId}>{t('workflow.work.completeTitle', { task: task.label, outcome: outcome.label })}</h2>
        {outcome.mandatory_fields && outcome.mandatory_fields.length > 0 && (
          <p className={styles.muted}>{t('workflow.work.mandatoryHint', { fields: outcome.mandatory_fields.join(', ') })}</p>
        )}
        <label htmlFor={commentsId}>{outcome.comment_required ? t('workflow.work.commentsRequired') : t('workflow.work.comments')}</label>
        <textarea id={commentsId} rows={3} value={comments} onChange={(e) => setComments(e.target.value)} />
        {outcome.choose_next && (
          <>
            <p className={styles.muted}>
              {outcome.groups?.length ? t('workflow.work.nextGroups', { groups: outcome.groups.join(', ') }) : t('workflow.work.nextHint')}
            </p>
            <label htmlFor={userId}>{t('workflow.work.nextUser')}</label>
            <ReferenceField
              id={userId}
              name="next-user"
              info={{ ...REFERENCE, label: t('workflow.work.nextUser') }}
              value={next.user?.sysId ?? ''}
              display={next.user?.name ?? ''}
              readOnly={false}
              mandatory={false}
              invalid={false}
              values={{}}
              dates={DEFAULT_DATE_SETTINGS}
              onChange={(value, display) => {
                const id = typeof value === 'string' ? value : '';
                setNext((n) => ({ ...n, user: id ? { sysId: id, name: display ?? id } : undefined }));
              }}
            />
            <label htmlFor={groupId}>{t('workflow.work.nextGroup')}</label>
            <ReferenceField
              id={groupId}
              name="next-group"
              info={{ ...REFERENCE, reference: 'sys_user_group', label: t('workflow.work.nextGroup') }}
              value={next.group?.sysId ?? ''}
              display={next.group?.name ?? ''}
              readOnly={false}
              mandatory={false}
              invalid={false}
              values={{}}
              dates={DEFAULT_DATE_SETTINGS}
              onChange={(value, display) => {
                const id = typeof value === 'string' ? value : '';
                setNext((n) => ({ ...n, group: id ? { sysId: id, name: display ?? id } : undefined }));
              }}
            />
          </>
        )}
        {submit.error && (
          <div role="alert">
            <p>{submit.error instanceof ApiError ? submit.error.message : String(submit.error)}</p>
            {fieldErrors.length > 0 && (
              <ul>
                {fieldErrors.map((f) => (
                  <li key={`${f.field}:${f.message}`}>
                    {f.field}: {f.message}
                  </li>
                ))}
              </ul>
            )}
          </div>
        )}
        <div className={styles.buttons}>
          <button
            type="button"
            className={styles.primary}
            disabled={missingComment || missingNext || submit.isPending}
            onClick={() => submit.mutate()}
          >
            {outcome.label}
          </button>
          <button type="button" onClick={onClose}>
            {t('common.cancel')}
          </button>
        </div>
      </div>
    </div>
  );
}
