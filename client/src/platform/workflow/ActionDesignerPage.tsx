import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useMemo, useState } from 'react';
import { Link, useParams } from 'react-router';
import { ApiError } from '../../api/http';
import { displayText, getRecord, rawValue } from '../../api/table';
import {
  actionKeys,
  fetchActionDraft,
  fetchActionUsage,
  fetchActionVersions,
  publishAction,
  saveActionDraft,
  validateAction,
  type ActionDraft,
  type Problem,
  type WorkflowDefinition,
} from '../../api/workflow';
import { useCurrentUser } from '../../app/shell/queries';
import { usePage } from '../../app/shell/usePage';
import { t } from '../../shared/i18n';
import { ActionTestDialog } from './ActionTestDialog';
import { DesignerTargetContext } from './designerTarget';
import { actionProblemPath, actionToWorkflow, problemTarget, workflowToAction } from './model';
import { SettingsPanel, type Selection } from './SettingsPanel';
import { StepTree } from './StepTree';
import styles from './workflow.module.css';

const errorText = (e: unknown): string => (e instanceof ApiError ? e.message : String(e));

/** `/app/workflow-action/:id` — 사용자 정의 액션 편집 (P-13 §12·§14.11): 입력·출력, 스텝, 저장·검사·시험·게시, 부르는 워크플로우 */
export function ActionDesignerPage() {
  const { id = '' } = useParams();
  const record = useQuery({
    queryKey: ['record', 'sys_workflow_action', id],
    queryFn: () => getRecord('sys_workflow_action', id),
  });
  const draft = useQuery({ queryKey: actionKeys.draft(id), queryFn: () => fetchActionDraft(id), staleTime: Infinity });
  const versions = useQuery({ queryKey: actionKeys.versions(id), queryFn: () => fetchActionVersions(id) });
  const name = record.data ? displayText(record.data.name) : '';
  const title = usePage(name ? t('workflow.actionDesigner.titleNamed', { name }) : t('workflow.actionDesigner.title'));
  const queryClient = useQueryClient();
  const [generation, setGeneration] = useState(0);
  const [published, setPublished] = useState<number | null>(null);

  if (draft.isError || record.isError) {
    return (
      <section className={styles.page}>
        <h1>{title}</h1>
        <p role="alert">{errorText(draft.error ?? record.error)}</p>
      </section>
    );
  }
  if (!draft.data || !versions.data || !record.data) {
    return (
      <section className={styles.page}>
        <h1>{title}</h1>
        <p className={styles.muted}>{t('page.loading')}</p>
      </section>
    );
  }
  const currentId = rawValue(record.data.current_version);
  const current = versions.data.find((v) => v.sys_id === currentId)?.version ?? null;
  return (
    <DesignerTargetContext.Provider value="action">
      <ActionDesigner
        key={`${id}:${generation}`}
        id={id}
        title={title}
        initial={draft.data}
        currentVersion={current}
        initialNotice={published === null ? null : t('workflow.publish.done', { version: published })}
        onPublished={async (version) => {
          await Promise.all([
            queryClient.refetchQueries({ queryKey: actionKeys.draft(id) }),
            queryClient.refetchQueries({ queryKey: actionKeys.versions(id) }),
            queryClient.refetchQueries({ queryKey: ['record', 'sys_workflow_action', id] }),
          ]);
          void queryClient.invalidateQueries({ queryKey: actionKeys.list });
          setPublished(version);
          setGeneration((g) => g + 1);
        }}
      />
    </DesignerTargetContext.Provider>
  );
}

function ActionDesigner({
  id,
  title,
  initial,
  currentVersion,
  initialNotice,
  onPublished,
}: {
  id: string;
  title: string;
  initial: ActionDraft;
  currentVersion: number | null;
  initialNotice: string | null;
  onPublished: (version: number) => Promise<void>;
}) {
  const me = useCurrentUser();
  const isAdmin = me.data?.roles.includes('admin') ?? false;
  const [definition, setDefinition] = useState<WorkflowDefinition>(() => actionToWorkflow(initial.definition));
  const [modCount, setModCount] = useState(initial.mod_count);
  const [saved, setSaved] = useState(() => JSON.stringify(actionToWorkflow(initial.definition)));
  const [selection, setSelection] = useState<Selection>({ kind: 'trigger' });
  const [problems, setProblems] = useState<Problem[] | null>(null);
  const [notice, setNotice] = useState<string | null>(initialNotice);
  const [testing, setTesting] = useState(false);
  const [publishing, setPublishing] = useState(false);
  const [notes, setNotes] = useState('');
  const dirty = JSON.stringify(definition) !== saved;
  const usage = useQuery({ queryKey: actionKeys.usage(id), queryFn: () => fetchActionUsage(id) });

  const change = (next: WorkflowDefinition) => {
    setDefinition(next);
    setNotice(null);
  };
  const save = useMutation({
    mutationFn: () => saveActionDraft(id, workflowToAction(definition), modCount),
    onSuccess: (d) => {
      setModCount(d.mod_count);
      setSaved(JSON.stringify(actionToWorkflow(d.definition)));
      setNotice(t('workflow.designer.saved'));
    },
  });
  const validate = useMutation({
    mutationFn: () => validateAction(id, workflowToAction(definition)),
    onSuccess: (p) => {
      setProblems(p.map((x) => ({ ...x, path: actionProblemPath(x.path) })));
      setNotice(p.length === 0 ? t('workflow.designer.valid') : null);
    },
  });
  const publish = useMutation({
    mutationFn: async () => {
      if (dirty || modCount === 0) await save.mutateAsync();
      return publishAction(id, notes.trim());
    },
    onSuccess: (v) => onPublished(v.version),
  });

  const flagged = useMemo(() => {
    const out = { trigger: false, stages: new Set<number>(), steps: new Set<string>(), other: [] as Problem[] };
    for (const p of problems ?? []) {
      const target = problemTarget(definition, p.path);
      if (target.kind === 'trigger') out.trigger = true;
      else if (target.kind === 'step') out.steps.add(target.id);
      else out.other.push(p);
    }
    return out;
  }, [problems, definition]);
  const selectedProblems = (problems ?? []).filter((p) => {
    const target = problemTarget(definition, p.path);
    if (selection.kind === 'trigger') return target.kind === 'trigger';
    return selection.kind === 'step' && target.kind === 'step' && target.id === selection.id;
  });

  return (
    <section className={styles.page}>
      <h1>{title}</h1>
      <div className={styles.toolbar}>
        <Link to="/app/workflow-actions">{t('workflow.actionDesigner.back')}</Link>
        <span className={styles.muted}>
          {currentVersion ? t('workflow.designer.current', { version: currentVersion }) : t('workflow.status.draft')}
          {dirty && ` · ${t('workflow.designer.unsaved')}`}
        </span>
        <span className={styles.spacer} />
        <button type="button" className={styles.primary} disabled={save.isPending || (!dirty && modCount > 0)} onClick={() => save.mutate()}>
          {t('workflow.designer.save')}
        </button>
        <button type="button" disabled={validate.isPending} onClick={() => validate.mutate()}>
          {t('workflow.designer.validate')}
        </button>
        <button type="button" onClick={() => setTesting(true)}>
          {t('workflow.actionDesigner.test')}
        </button>
        {isAdmin && (
          <button type="button" onClick={() => setPublishing((v) => !v)}>
            {t('workflow.designer.publish')}
          </button>
        )}
      </div>
      {publishing && (
        <form
          className={styles.inlineForm}
          onSubmit={(e) => {
            e.preventDefault();
            publish.mutate();
          }}
        >
          <label>
            {t('workflow.publish.notes')}
            <input value={notes} onChange={(e) => setNotes(e.target.value)} required />
          </label>
          <button type="submit" className={styles.primary} disabled={!notes.trim() || publish.isPending}>
            {t('workflow.designer.publish')}
          </button>
          <span className={styles.muted}>{t('workflow.actionDesigner.publishHint')}</span>
          {publish.isError && (
            <div role="alert">
              <p>{errorText(publish.error)}</p>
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
        </form>
      )}
      {notice && <p role="status">{notice}</p>}
      {save.isError && (
        <p role="alert">{save.error instanceof ApiError && save.error.status === 409 ? t('workflow.designer.conflict') : errorText(save.error)}</p>
      )}
      {validate.isError && <p role="alert">{errorText(validate.error)}</p>}
      {problems && problems.length > 0 && (
        <div className={styles.problems} role="alert">
          <p>{t('workflow.designer.problemCount', { n: problems.length })}</p>
          {flagged.other.length > 0 && (
            <ul>
              {flagged.other.map((p) => (
                <li key={`${p.path}:${p.code}`}>
                  <code>{p.path}</code> {p.message}
                </li>
              ))}
            </ul>
          )}
        </div>
      )}
      <div className={styles.layout}>
        <StepTree definition={definition} selection={selection} flagged={flagged} passed={new Set()} onChange={change} onSelect={setSelection} />
        <SettingsPanel
          workflowId={id}
          definition={definition}
          selection={selection}
          problems={selectedProblems}
          onChange={change}
          onSelect={setSelection}
        />
      </div>
      <section aria-label={t('workflow.actionDesigner.usedBy')}>
        <h2>{t('workflow.actionDesigner.usedBy')}</h2>
        {usage.data?.length === 0 && <p className={styles.muted}>{t('workflow.actionDesigner.unused')}</p>}
        <ul>
          {(usage.data ?? []).map((w) => (
            <li key={w.sys_id}>
              <Link to={`/app/workflow-designer/${w.sys_id}`}>{w.name}</Link>
            </li>
          ))}
        </ul>
      </section>
      {testing && <ActionTestDialog actionId={id} definition={definition} onClose={() => setTesting(false)} />}
    </section>
  );
}
