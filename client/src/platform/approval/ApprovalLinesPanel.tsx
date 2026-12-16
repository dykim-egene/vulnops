import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { ApiError } from '../../api/http';
import { createRecord, deleteRecord, queryValues, updateRecord, type RecordValues } from '../../api/table';
import { t, type MessageKey } from '../../shared/i18n';
import styles from './approval.module.css';

const TABLE = 'sys_approval_template_line';

const KINDS = ['approve', 'agree', 'cc'] as const;
const TYPES = ['user', 'group', 'role', 'field', 'requester'] as const;
const RULES = ['one', 'all', 'count', 'percent'] as const;
const REJECT_RULES = ['any', 'impossible'] as const;

const TYPE_LABELS: Record<(typeof TYPES)[number], MessageKey> = {
  user: 'approval.lines.type.user',
  group: 'approval.lines.type.group',
  role: 'approval.lines.type.role',
  field: 'approval.lines.type.field',
  requester: 'approval.lines.type.requester',
};
const KIND_LABELS: Record<(typeof KINDS)[number], MessageKey> = {
  approve: 'approval.kind.approve',
  agree: 'approval.kind.agree',
  cc: 'approval.kind.cc',
};
const RULE_LABELS: Record<(typeof RULES)[number], MessageKey> = {
  one: 'approval.lines.rule.one',
  all: 'approval.lines.rule.all',
  count: 'approval.lines.rule.count',
  percent: 'approval.lines.rule.percent',
};
const REJECT_LABELS: Record<(typeof REJECT_RULES)[number], MessageKey> = {
  any: 'approval.lines.reject.any',
  impossible: 'approval.lines.reject.impossible',
};

/** 결재선 한 칸 (편집 중인 값) */
export interface LineDraft {
  sys_id?: string;
  order: number;
  kind: string;
  approver_type: string;
  approvers: string;
  rule: string;
  rule_value: string;
  reject_rule: string;
  due_hours: string;
  calendar: string;
  allow_final: boolean;
  agree_continue: boolean;
}

const str = (v: unknown) => (v === null || v === undefined ? '' : String(v));
const bool = (v: unknown) => v === true || v === 'true';

function toDraft(r: RecordValues): LineDraft {
  return {
    sys_id: str(r.sys_id),
    order: Number(r.order ?? 0),
    kind: str(r.kind) || 'approve',
    approver_type: str(r.approver_type) || 'user',
    approvers: str(r.approvers),
    rule: str(r.rule) || 'one',
    rule_value: str(r.rule_value),
    reject_rule: str(r.reject_rule) || 'any',
    due_hours: str(r.due_hours),
    calendar: str(r.calendar),
    allow_final: bool(r.allow_final),
    agree_continue: bool(r.agree_continue),
  };
}

/** 저장할 값. 칸 종류에 맞지 않는 설정은 끈다 (전결은 결재 칸, 반대해도 진행은 합의 칸에서만 — 서버도 검사한다) */
function toValues(d: LineDraft, template: string): RecordValues {
  const num = (s: string) => (s.trim() === '' ? null : Number(s));
  return {
    template,
    order: d.order,
    kind: d.kind,
    approver_type: d.approver_type,
    approvers: d.approver_type === 'requester' ? null : d.approvers.trim() || null,
    rule: d.kind === 'cc' ? 'one' : d.rule,
    rule_value: d.rule === 'count' || d.rule === 'percent' ? num(d.rule_value) : null,
    reject_rule: d.reject_rule,
    due_hours: num(d.due_hours),
    calendar: num(d.due_hours) === null ? null : d.calendar || null,
    allow_final: d.kind === 'approve' && d.allow_final,
    agree_continue: d.kind === 'agree' && d.agree_continue,
  };
}

/** 키 하나를 뺀 사본 */
function without<T>(map: Record<string, T>, key: string): Record<string, T> {
  return Object.fromEntries(Object.entries(map).filter(([k]) => k !== key));
}

const errorText = (e: unknown) => (e instanceof ApiError ? e.message : String(e));

/**
 * 결재 양식 폼의 결재선 편집 패널 (P-23 §7·§8). 칸 추가·삭제·순서 바꾸기와 칸별 설정을 편집한다. 저장은 Table API로 하므로 ACL·검증·
 * Update Set 캡처가 그대로 적용된다. 차수는 양식 안에서 고유해서 순서를 바꿀 때는 비어 있는 차수를 거쳐 맞바꾼다.
 */
export function ApprovalLinesPanel({ template, canWrite }: { template: string; canWrite: boolean }) {
  const client = useQueryClient();
  const key = ['approval', 'template-lines', template];
  const lines = useQuery({
    queryKey: key,
    queryFn: () => queryValues(TABLE, { query: `template=${template}^ORDERBYorder`, limit: 200 }).then((p) => p.rows.map(toDraft)),
  });
  const [drafts, setDrafts] = useState<Record<string, LineDraft>>({});
  const [adding, setAdding] = useState<LineDraft | null>(null);
  const refresh = () => client.invalidateQueries({ queryKey: key });

  const save = useMutation({
    mutationFn: (d: LineDraft) =>
      d.sys_id ? updateRecord(TABLE, d.sys_id, toValues(d, template)) : createRecord(TABLE, toValues(d, template)),
    onSuccess: (_r, d) => {
      if (d.sys_id) {
        setDrafts((cur) => without(cur, d.sys_id as string));
      } else {
        setAdding(null);
      }
      void refresh();
    },
  });
  const remove = useMutation({
    mutationFn: (id: string) => deleteRecord(TABLE, id),
    onSuccess: () => void refresh(),
  });
  const move = useMutation({
    mutationFn: async ({ a, b, spare }: { a: LineDraft; b: LineDraft; spare: number }) => {
      await updateRecord(TABLE, a.sys_id as string, { order: spare });
      await updateRecord(TABLE, b.sys_id as string, { order: a.order });
      await updateRecord(TABLE, a.sys_id as string, { order: b.order });
    },
    onSettled: () => void refresh(),
  });
  const busy = save.isPending || remove.isPending || move.isPending;
  const error = save.error ?? remove.error ?? move.error;

  if (lines.isPending) return <p className={styles.muted}>{t('page.loading')}</p>;
  if (lines.isError) return <p role="alert">{t('admin.loadFailed')}</p>;
  const rows = lines.data;
  const maxOrder = rows.reduce((m, l) => Math.max(m, l.order), 0);

  return (
    <section aria-label={t('approval.lines.title')} className={styles.linesPanel}>
      {rows.length === 0 && !adding && <p className={styles.muted}>{t('approval.lines.empty')}</p>}
      <ol className={styles.lines}>
        {rows.map((saved, i) => {
          const id = saved.sys_id as string;
          const d = drafts[id] ?? saved;
          const dirty = drafts[id] !== undefined;
          const above = rows[i - 1];
          const below = rows[i + 1];
          return (
            <li key={id}>
              <LineEditor
                draft={d}
                disabled={!canWrite || busy}
                onChange={(next) => setDrafts((cur) => ({ ...cur, [id]: next }))}
              />
              {canWrite && (
                <div className={styles.buttons}>
                  <button type="button" disabled={!dirty || busy} onClick={() => save.mutate(d)}>
                    {t('approval.lines.save')}
                  </button>
                  {dirty && (
                    <button type="button" disabled={busy} onClick={() => setDrafts((cur) => without(cur, id))}>
                      {t('approval.lines.revert')}
                    </button>
                  )}
                  <button
                    type="button"
                    disabled={!above || dirty || busy}
                    aria-label={t('approval.lines.moveUp', { n: saved.order })}
                    onClick={() => above && move.mutate({ a: saved, b: above, spare: maxOrder + 1 })}
                  >
                    ↑
                  </button>
                  <button
                    type="button"
                    disabled={!below || dirty || busy}
                    aria-label={t('approval.lines.moveDown', { n: saved.order })}
                    onClick={() => below && move.mutate({ a: saved, b: below, spare: maxOrder + 1 })}
                  >
                    ↓
                  </button>
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() => {
                      if (window.confirm(t('approval.lines.deleteConfirm', { n: saved.order }))) remove.mutate(id);
                    }}
                  >
                    {t('approval.lines.delete')}
                  </button>
                </div>
              )}
            </li>
          );
        })}
        {adding && (
          <li>
            <LineEditor draft={adding} disabled={busy} onChange={setAdding} />
            <div className={styles.buttons}>
              <button type="button" className={styles.primary} disabled={busy} onClick={() => save.mutate(adding)}>
                {t('approval.lines.save')}
              </button>
              <button type="button" disabled={busy} onClick={() => setAdding(null)}>
                {t('approval.cancel')}
              </button>
            </div>
          </li>
        )}
      </ol>
      {canWrite && !adding && (
        <button
          type="button"
          disabled={busy}
          onClick={() =>
            setAdding({
              order: maxOrder + 1,
              kind: 'approve',
              approver_type: 'user',
              approvers: '',
              rule: 'one',
              rule_value: '',
              reject_rule: 'any',
              due_hours: '',
              calendar: '',
              allow_final: false,
              agree_continue: false,
            })
          }
        >
          {t('approval.lines.add')}
        </button>
      )}
      {error && <p role="alert">{errorText(error)}</p>}
    </section>
  );
}

/** 한 칸의 설정. 칸 종류·결재자 지정·규칙에 따라 필요한 입력만 보인다 */
function LineEditor({ draft, disabled, onChange }: { draft: LineDraft; disabled: boolean; onChange: (d: LineDraft) => void }) {
  const set = <K extends keyof LineDraft>(k: K, v: LineDraft[K]) => onChange({ ...draft, [k]: v });
  const idp = `line-${draft.sys_id ?? 'new'}`;
  const decides = draft.kind !== 'cc';
  const calendars = useQuery({
    queryKey: ['table', 'sys_work_calendar', '', ['sys_id', 'name']],
    queryFn: () =>
      queryValues('sys_work_calendar', { query: 'ORDERBYname', fields: ['sys_id', 'name'], limit: 200 }).then((p) =>
        p.rows.map((r) => ({ id: str(r.sys_id), name: str(r.name) })),
      ),
    enabled: decides && draft.due_hours !== '',
    staleTime: 60_000,
  });
  return (
    <fieldset className={styles.lineEditor} disabled={disabled}>
      <legend>{t('approval.order', { n: draft.order })}</legend>
      <label htmlFor={`${idp}-kind`}>{t('approval.lines.kind')}</label>
      <select id={`${idp}-kind`} value={draft.kind} onChange={(e) => set('kind', e.target.value)}>
        {KINDS.map((k) => (
          <option key={k} value={k}>
            {t(KIND_LABELS[k])}
          </option>
        ))}
      </select>

      <label htmlFor={`${idp}-type`}>{t('approval.lines.type')}</label>
      <select id={`${idp}-type`} value={draft.approver_type} onChange={(e) => set('approver_type', e.target.value)}>
        {TYPES.map((k) => (
          <option key={k} value={k}>
            {t(TYPE_LABELS[k])}
          </option>
        ))}
      </select>

      {draft.approver_type !== 'requester' && (
        <>
          <label htmlFor={`${idp}-approvers`}>{t('approval.lines.approvers')}</label>
          <input
            id={`${idp}-approvers`}
            value={draft.approvers}
            aria-describedby={`${idp}-approvers-hint`}
            onChange={(e) => set('approvers', e.target.value)}
          />
          <span id={`${idp}-approvers-hint`} className={styles.muted}>
            {t('approval.lines.approversHint')}
          </span>
        </>
      )}

      {decides && (
        <>
          <label htmlFor={`${idp}-rule`}>{t('approval.lines.rule')}</label>
          <select id={`${idp}-rule`} value={draft.rule} onChange={(e) => set('rule', e.target.value)}>
            {RULES.map((k) => (
              <option key={k} value={k}>
                {t(RULE_LABELS[k])}
              </option>
            ))}
          </select>
          {(draft.rule === 'count' || draft.rule === 'percent') && (
            <>
              <label htmlFor={`${idp}-value`}>{t(draft.rule === 'count' ? 'approval.lines.count' : 'approval.lines.percent')}</label>
              <input
                id={`${idp}-value`}
                type="number"
                min={1}
                max={draft.rule === 'percent' ? 100 : undefined}
                value={draft.rule_value}
                onChange={(e) => set('rule_value', e.target.value)}
              />
            </>
          )}
          <label htmlFor={`${idp}-reject`}>{t('approval.lines.rejectRule')}</label>
          <select id={`${idp}-reject`} value={draft.reject_rule} onChange={(e) => set('reject_rule', e.target.value)}>
            {REJECT_RULES.map((k) => (
              <option key={k} value={k}>
                {t(REJECT_LABELS[k])}
              </option>
            ))}
          </select>
          <label htmlFor={`${idp}-due`}>{t('approval.lines.dueHours')}</label>
          <input id={`${idp}-due`} type="number" min={1} value={draft.due_hours} onChange={(e) => set('due_hours', e.target.value)} />
          {draft.due_hours !== '' && (
            <>
              <label htmlFor={`${idp}-calendar`}>{t('approval.lines.calendar')}</label>
              <select id={`${idp}-calendar`} value={draft.calendar} onChange={(e) => set('calendar', e.target.value)}>
                <option value="">{t('approval.lines.calendarNone')}</option>
                {(calendars.data ?? []).map((c) => (
                  <option key={c.id} value={c.id}>
                    {c.name}
                  </option>
                ))}
                {draft.calendar !== '' && !calendars.data?.some((c) => c.id === draft.calendar) && <option value={draft.calendar}>{draft.calendar}</option>}
              </select>
            </>
          )}
        </>
      )}
      {draft.kind === 'approve' && (
        <label className={styles.check}>
          <input type="checkbox" checked={draft.allow_final} onChange={(e) => set('allow_final', e.target.checked)} />
          {t('approval.allowFinal')}
        </label>
      )}
      {draft.kind === 'agree' && (
        <label className={styles.check}>
          <input type="checkbox" checked={draft.agree_continue} onChange={(e) => set('agree_continue', e.target.checked)} />
          {t('approval.agreeContinue')}
        </label>
      )}
    </fieldset>
  );
}
