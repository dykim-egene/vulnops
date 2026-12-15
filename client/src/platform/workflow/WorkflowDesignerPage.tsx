import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useMemo, useState } from 'react';
import { Link, useParams } from 'react-router';
import { ApiError } from '../../api/http';
import { displayText, getRecord, rawValue } from '../../api/table';
import {
  fetchDraft,
  fetchVersions,
  liveTestKeys,
  liveTestStatus,
  saveDraft,
  validateWorkflow,
  workflowKeys,
  type Draft,
  type Problem,
  type VersionInfo,
  type WorkflowDefinition,
} from '../../api/workflow';
import { useCurrentUser } from '../../app/shell/queries';
import { usePage } from '../../app/shell/usePage';
import { t } from '../../shared/i18n';
import { FlowDiagram } from './FlowDiagram';
import { LiveTestDialog } from './LiveTestDialog';
import { problemTarget } from './model';
import { PublishDialog } from './PublishDialog';
import { SettingsPanel, type Selection } from './SettingsPanel';
import { SimulateDialog } from './SimulateDialog';
import { TestPanel } from './TestPanel';
import { StepTree } from './StepTree';
import styles from './workflow.module.css';

const errorText = (e: unknown): string => (e instanceof ApiError ? e.message : String(e));

/** `/app/workflow-designer/:id` — 워크플로우 설계 (P-13 §12): 위 저장·검사·모의 실행·게시, 왼쪽 카드, 오른쪽 설정, 아래 흐름 그림 */
export function WorkflowDesignerPage() {
  const { id = '' } = useParams();
  const record = useQuery({
    queryKey: ['record', 'sys_workflow', id],
    queryFn: () => getRecord('sys_workflow', id),
  });
  const draft = useQuery({
    queryKey: workflowKeys.draft(id),
    queryFn: () => fetchDraft(id),
    staleTime: Infinity,
  });
  const versions = useQuery({
    queryKey: workflowKeys.versions(id),
    queryFn: () => fetchVersions(id),
  });
  const name = record.data ? displayText(record.data.name) : '';
  const title = usePage(name ? t('workflow.designer.titleNamed', { name }) : t('workflow.designer.title'));
  const queryClient = useQueryClient();
  // 게시하면 서버의 초안·버전이 바뀌므로 새로 읽어 설계 화면을 다시 만든다
  const [generation, setGeneration] = useState(0);
  const [published, setPublished] = useState<number | null>(null);
  const reload = async (version: number) => {
    await Promise.all([
      queryClient.refetchQueries({ queryKey: workflowKeys.draft(id) }),
      queryClient.refetchQueries({ queryKey: workflowKeys.versions(id) }),
      queryClient.refetchQueries({ queryKey: ['record', 'sys_workflow', id] }),
    ]);
    void queryClient.invalidateQueries({ queryKey: workflowKeys.list });
    setPublished(version);
    setGeneration((g) => g + 1);
  };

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
    <Designer
      key={`${id}:${generation}`}
      id={id}
      title={title}
      initial={draft.data}
      versions={versions.data}
      currentVersion={current}
      initialNotice={published === null ? null : t('workflow.publish.done', { version: published })}
      onPublished={(v) => void reload(v.version)}
    />
  );
}

function Designer({
  id,
  title,
  initial,
  versions,
  currentVersion,
  initialNotice,
  onPublished,
}: {
  id: string;
  title: string;
  initial: Draft;
  versions: VersionInfo[];
  currentVersion: number | null;
  initialNotice: string | null;
  onPublished: (v: VersionInfo) => void;
}) {
  const queryClient = useQueryClient();
  const me = useCurrentUser();
  const isAdmin = me.data?.roles.includes('admin') ?? false;
  const [definition, setDefinition] = useState<WorkflowDefinition>(initial.definition);
  const [modCount, setModCount] = useState(initial.mod_count);
  const [saved, setSaved] = useState(JSON.stringify(initial.definition));
  const [selection, setSelection] = useState<Selection>({ kind: 'trigger' });
  const [problems, setProblems] = useState<Problem[] | null>(null);
  const [passed, setPassed] = useState<Set<string>>(new Set());
  const [dialog, setDialog] = useState<'simulate' | 'tests' | 'live' | 'publish' | null>(null);
  const liveTest = useQuery({ queryKey: liveTestKeys.status, queryFn: liveTestStatus, staleTime: 60_000 });
  const [notice, setNotice] = useState<string | null>(initialNotice);
  const dirty = JSON.stringify(definition) !== saved;

  const change = (next: WorkflowDefinition) => {
    setDefinition(next);
    setPassed(new Set());
    setNotice(null);
  };

  const save = useMutation({
    mutationFn: () => saveDraft(id, definition, modCount),
    onSuccess: (d) => {
      setModCount(d.mod_count);
      setSaved(JSON.stringify(d.definition));
      setNotice(t('workflow.designer.saved'));
      void queryClient.invalidateQueries({ queryKey: workflowKeys.list });
    },
  });
  const saveFirst = async () => {
    if (dirty || modCount === 0) await save.mutateAsync();
  };
  const validate = useMutation({
    mutationFn: () => validateWorkflow(id, definition),
    onSuccess: (p) => {
      setProblems(p);
      setNotice(p.length === 0 ? t('workflow.designer.valid') : null);
    },
  });

  const flagged = useMemo(() => {
    const out = {
      trigger: false,
      stages: new Set<number>(),
      steps: new Set<string>(),
      other: [] as Problem[],
    };
    for (const p of problems ?? []) {
      const target = problemTarget(definition, p.path);
      if (target.kind === 'trigger') out.trigger = true;
      else if (target.kind === 'stage') out.stages.add(target.index);
      else if (target.kind === 'step') out.steps.add(target.id);
      else out.other.push(p);
    }
    return out;
  }, [problems, definition]);

  const selectedProblems = (problems ?? []).filter((p) => {
    const target = problemTarget(definition, p.path);
    if (selection.kind === 'trigger') return target.kind === 'trigger';
    if (selection.kind === 'stage') return target.kind === 'stage' && target.index === selection.index;
    return target.kind === 'step' && target.id === selection.id;
  });

  return (
    <section className={styles.page}>
      <h1>{title}</h1>
      <div className={styles.toolbar}>
        <Link to="/app/workflows">{t('workflow.designer.back')}</Link>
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
        <button type="button" onClick={() => setDialog('simulate')}>
          {t('workflow.designer.simulate')}
        </button>
        <button type="button" onClick={() => setDialog('tests')}>
          {t('workflow.tests.open')}
        </button>
        {liveTest.data?.enabled && (
          <button type="button" onClick={() => setDialog('live')}>
            {t('workflow.liveTest.open')}
          </button>
        )}
        {isAdmin && (
          <button type="button" onClick={() => setDialog('publish')}>
            {t('workflow.designer.publish')}
          </button>
        )}
      </div>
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
        <StepTree definition={definition} selection={selection} flagged={flagged} passed={passed} onChange={change} onSelect={setSelection} />
        <SettingsPanel
          workflowId={id}
          definition={definition}
          selection={selection}
          problems={selectedProblems}
          onChange={change}
          onSelect={setSelection}
        />
      </div>
      <FlowDiagram definition={definition} passed={passed} />
      {dialog === 'simulate' && (
        <SimulateDialog
          workflowId={id}
          definition={definition}
          onResult={(r) => setPassed(new Set(r.steps.filter((s) => s.status === 'completed').map((s) => s.step_id)))}
          onClose={() => setDialog(null)}
        />
      )}
      {dialog === 'tests' && <TestPanel workflowId={id} definition={definition} onClose={() => setDialog(null)} />}
      {dialog === 'live' && <LiveTestDialog workflowId={id} definition={definition} beforeStart={saveFirst} onClose={() => setDialog(null)} />}
      {dialog === 'publish' && (
        <PublishDialog
          workflowId={id}
          draft={definition}
          versions={versions}
          currentVersion={currentVersion}
          saveFirst={saveFirst}
          onPublished={(v) => {
            setDialog(null);
            onPublished(v);
          }}
          onClose={() => setDialog(null)}
        />
      )}
    </section>
  );
}
