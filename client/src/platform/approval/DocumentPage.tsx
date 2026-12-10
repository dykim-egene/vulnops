import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { Link, useParams } from 'react-router';
import {
  approvalKeys,
  decideApproval,
  fetchApprovalDocument,
  finalApproveApproval,
  withdrawApproval,
  type ApprovalDocument,
  type FieldPair,
} from '../../api/approval';
import { ApiError } from '../../api/http';
import { fetchFormBundle } from '../../api/ui';
import { useDateSettings } from '../../app/shell/queries';
import { usePage } from '../../app/shell/usePage';
import { DEFAULT_DATE_SETTINGS, formatDateTime } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { appPaths, isSysId } from '../../shared/url';
import { kindLabel, ruleLabel, stateLabel } from './labels';
import styles from './approval.module.css';

const errorText = (e: unknown) => (e instanceof ApiError ? e.message : String(e));
const shown = (p: FieldPair | undefined) => p?.display_value ?? p?.value ?? '';

/**
 * `/app/approvals/:id` — 결재 문서 (P-23 §7·§14). 요청 내용, 요청 시점 값과 지금 값, 결재선 진행, 의견, 승인·반려·회수. 브라우저 인쇄에 맞춘다.
 * 볼 수 있는지와 결정할 수 있는지는 서버가 판단한다.
 */
export function DocumentPage() {
  const { id } = useParams();
  const valid = isSysId(id);
  const doc = useQuery({
    queryKey: approvalKeys.document(id ?? ''),
    queryFn: () => fetchApprovalDocument(id ?? ''),
    enabled: valid,
    retry: false,
  });
  const title = usePage(doc.data ? `${doc.data.number} ${doc.data.subject}` : t('approval.document'));

  if (!valid) return <p role="alert">{t('approval.notFound')}</p>;
  if (doc.isPending) return <p className={styles.muted}>{t('page.loading')}</p>;
  if (doc.isError) {
    return <p role="alert">{doc.error instanceof ApiError && doc.error.status === 404 ? t('approval.notFound') : errorText(doc.error)}</p>;
  }
  return <DocumentView doc={doc.data} title={title} />;
}

function DocumentView({ doc, title }: { doc: ApprovalDocument; title: string }) {
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  // 필드 라벨은 대상 레코드를 읽을 수 있을 때만 폼 정의에서 가져온다
  const form = useQuery({
    queryKey: ['approval', 'labels', doc.tableName],
    queryFn: () => fetchFormBundle(doc.tableName, ''),
    enabled: doc.recordReadable && Object.keys(doc.snapshot).length > 0,
    retry: false,
  });
  const label = (f: string) => form.data?.fields[f]?.label ?? f;
  const fields = Object.keys(doc.snapshot);

  return (
    <article className={styles.page} aria-labelledby="approval-title">
      <h1 id="approval-title">{title}</h1>
      <dl className={styles.meta}>
        <dt>{t('approval.state')}</dt>
        <dd>{stateLabel(doc.state)}</dd>
        <dt>{t('approval.template')}</dt>
        <dd>{doc.template}</dd>
        <dt>{t('approval.requestedBy')}</dt>
        <dd>{doc.requestedByName}</dd>
        <dt>{t('approval.requestedOn')}</dt>
        <dd>{formatDateTime(doc.requestedOn, dates)}</dd>
        {doc.decidedOn && (
          <>
            <dt>{t('approval.decidedOn')}</dt>
            <dd>{formatDateTime(doc.decidedOn, dates)}</dd>
          </>
        )}
        <dt>{t('approval.record')}</dt>
        <dd>
          {doc.recordReadable ? (
            <Link to={appPaths.record(doc.tableName, doc.document)}>{t('approval.openRecord')}</Link>
          ) : (
            <span className={styles.muted}>{t('approval.recordUnavailable')}</span>
          )}
        </dd>
      </dl>

      {fields.length > 0 && (
        <section className={styles.section} aria-labelledby="approval-fields">
          <h2 id="approval-fields">{t('approval.fields')}</h2>
          <table className={styles.table}>
            <thead>
              <tr>
                <th>{t('approval.field')}</th>
                <th>{t('approval.atRequest')}</th>
                <th>{t('approval.now')}</th>
              </tr>
            </thead>
            <tbody>
              {fields.map((f) => {
                const before = doc.snapshot[f];
                const now = doc.current[f];
                const changed = now !== undefined && (now.value ?? null) !== (before?.value ?? null);
                return (
                  <tr key={f}>
                    <th scope="row">{label(f)}</th>
                    <td>{shown(before)}</td>
                    <td className={changed ? styles.changed : undefined}>
                      {now === undefined ? <span className={styles.muted}>{t('approval.notReadable')}</span> : shown(now)}
                      {changed && <span className={styles.badge}>{t('approval.changed')}</span>}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </section>
      )}

      <section className={styles.section} aria-labelledby="approval-line">
        <h2 id="approval-line">{t('approval.line')}</h2>
        <ol className={styles.lines}>
          {doc.lines.map((l) => (
            <li key={l.sysId}>
              <strong>
                {t('approval.order', { n: l.order })} · {kindLabel(l.kind)}
              </strong>{' '}
              {l.kind !== 'cc' && <span className={styles.muted}>({ruleLabel(l.rule, l.ruleValue)})</span>}{' '}
              {l.allowFinal && <span className={styles.muted}>{t('approval.allowFinal')} </span>}
              {l.agreeContinue && <span className={styles.muted}>{t('approval.agreeContinue')} </span>}
              <span className={styles.badge}>{stateLabel(l.state)}</span>
              {l.dueOn && (
                <span className={styles.muted}>
                  {' '}
                  {t('approval.due', { at: formatDateTime(l.dueOn, dates) })}
                </span>
              )}
              {l.overdueOn && l.state === 'pending' && <span className={styles.overdue}>{t('approval.overdue')}</span>}
              {l.approvers.length > 0 && (
                <ul className={styles.people}>
                  {l.approvers.map((a) => (
                    <li key={a.approval}>
                      {a.approverName ?? a.approver} — {stateLabel(a.state, l.kind)}
                      {a.decidedByName && (
                        <span className={styles.decidedBy}> {t('approval.decidedBy', { name: a.decidedByName })}</span>
                      )}
                      {a.decidedOn && <span className={styles.muted}> {formatDateTime(a.decidedOn, dates)}</span>}
                      {a.comments && <p>{a.comments}</p>}
                    </li>
                  ))}
                </ul>
              )}
            </li>
          ))}
        </ol>
      </section>

      <Actions doc={doc} />
    </article>
  );
}

type DecisionKind = 'approve' | 'reject' | 'final';

/**
 * 승인·반려(의견)·전결·회수·인쇄. 반려·반대는 의견이 필수다 (P-23 §5·§11). 합의 칸이면 동의 / 반대로 보인다.
 * 위임받은 요청이면 누구를 대신하는지 보인다 (§10).
 */
function Actions({ doc }: { doc: ApprovalDocument }) {
  const client = useQueryClient();
  const [comments, setComments] = useState('');
  const [missing, setMissing] = useState(false);
  const refresh = () => client.invalidateQueries({ queryKey: approvalKeys.all });
  const decide = useMutation({
    mutationFn: (kind: DecisionKind) =>
      kind === 'final'
        ? finalApproveApproval(doc.myApproval ?? '', comments)
        : decideApproval(doc.myApproval ?? '', kind === 'approve', comments),
    onSuccess: () => {
      setComments('');
      void refresh();
    },
  });
  const withdraw = useMutation({ mutationFn: () => withdrawApproval(doc.sysId), onSuccess: () => void refresh() });
  const busy = decide.isPending || withdraw.isPending;
  const error = decide.error ?? withdraw.error;
  const agree = doc.lines.some((l) => l.kind === 'agree' && l.approvers.some((a) => a.approval === doc.myApproval));

  return (
    <section className={`${styles.section} ${styles.noPrint}`} aria-label={t('approval.actions')}>
      {doc.myApproval && (
        <div className={styles.decision}>
          {doc.onBehalfOf && <p>{t('approval.actingFor', { name: doc.onBehalfOf })}</p>}
          <label htmlFor="approval-comments">{t('approval.comments')}</label>
          <textarea
            id="approval-comments"
            value={comments}
            aria-invalid={missing || undefined}
            onChange={(e) => {
              setComments(e.target.value);
              setMissing(false);
            }}
          />
          {missing && <p role="alert">{t(agree ? 'approval.disagreeCommentRequired' : 'approval.commentRequired')}</p>}
          <div className={styles.buttons}>
            <button type="button" className={styles.primary} disabled={busy} onClick={() => decide.mutate('approve')}>
              {t(agree ? 'approval.agree' : 'approval.approve')}
            </button>
            {doc.canFinal && (
              <button
                type="button"
                disabled={busy}
                onClick={() => {
                  if (window.confirm(t('approval.finalConfirm'))) decide.mutate('final');
                }}
              >
                {t('approval.finalApprove')}
              </button>
            )}
            <button
              type="button"
              disabled={busy}
              onClick={() => {
                if (comments.trim() === '') {
                  setMissing(true);
                  return;
                }
                decide.mutate('reject');
              }}
            >
              {t(agree ? 'approval.disagree' : 'approval.reject')}
            </button>
          </div>
        </div>
      )}
      <div className={styles.buttons}>
        {doc.canWithdraw && (
          <button
            type="button"
            disabled={busy}
            onClick={() => {
              if (window.confirm(t('approval.withdrawConfirm'))) withdraw.mutate();
            }}
          >
            {t('approval.withdraw')}
          </button>
        )}
        <button type="button" onClick={() => window.print()}>
          {t('approval.print')}
        </button>
        <Link to="/app/approvals">{t('approval.backToInbox')}</Link>
      </div>
      {error && <p role="alert">{errorText(error)}</p>}
    </section>
  );
}
