import { useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import { Link, useLocation, useNavigate } from 'react-router';
import { fetchCurrentUser } from '../../api/navigation';
import { ApiError } from '../../api/http';
import {
  createRecord,
  deleteRecord,
  getRecord,
  queryValues,
  updateRecord,
  type DisplayRecord,
  type FieldValue,
} from '../../api/table';
import { fetchFormBundle, type FormBundle } from '../../api/ui';
import { useDateSettings } from '../../app/shell/queries';
import { usePage } from '../../app/shell/usePage';
import { dateKind, DEFAULT_DATE_SETTINGS, formatDateValue, type DateSettings } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { appPaths, isSysId } from '../../shared/url';
import { FormSections } from './FormSections';
import { formExtensions } from '../admin/formExtensions';
import { isTranslated } from '../fields/types';
import { RequestButton } from '../approval/ApprovalTab';
import { SlaBar } from '../sla/SlaBar';
import { WorkflowBar } from '../workflow/WorkflowBar';
import { RecordTabs } from './RecordTabs';
import { changedValues, fromRecord, isDirty, layoutFields, newRecordValues, validate, type FormValues } from './formState';
import styles from './form.module.css';
import { TranslationDialog } from './TranslationDialog';
import { useDynamicForm } from './useDynamicForm';
import { useLeaveGuard } from './useLeaveGuard';

interface FormViewProps {
  table: string;
  /** null이면 새 레코드 */
  sysId: string | null;
  view: string;
  /** 새 레코드 초기값 (`a=1^b=2`) */
  query: string | null;
}

/** 범용 폼 (P-08 §6). 메타데이터는 번들 API, 값은 Table API. 테이블 이름으로 분기하지 않는다. */
export function FormView({ table, sysId, view, query }: FormViewProps) {
  const bundle = useQuery({
    queryKey: ['ui', 'form', table, view, sysId],
    queryFn: () => fetchFormBundle(table, view, sysId ?? undefined),
  });
  const record = useQuery({
    queryKey: ['record', table, sysId],
    queryFn: () => getRecord(table, sysId ?? ''),
    enabled: sysId !== null,
  });
  const dateSettings = useDateSettings();
  // 다시 불러오면 FormEditor가 새로 만들어지므로 저장 안내는 여기서 들고 넘긴다
  const [notice, setNotice] = useState<Banner>(null);
  // 편집 상태는 명시적으로 다시 불러올 때(저장·충돌 해결)만 새로 만든다. 백그라운드 재조회(재연결 등)로
  // 바뀐 record는 편집 중인 값을 덮지 않는다
  const [generation, setGeneration] = useState(0);

  const error = bundle.error ?? record.error;
  if (error) return <LoadError error={error} />;
  // 날짜시간 입력을 UTC로 바꿀 TZ가 정해지기 전에는 편집 화면을 열지 않는다 (기본 UTC로 저장되는 것 방지)
  if (!bundle.data || (sysId !== null && !record.data) || dateSettings.isPending) return <p className={styles.muted}>{t('page.loading')}</p>;
  return (
    <FormEditor
      key={`${table}/${sysId ?? 'new'}/${generation}`}
      bundle={bundle.data}
      record={record.data ?? null}
      sysId={sysId}
      view={view}
      query={query}
      dates={dateSettings.data ?? DEFAULT_DATE_SETTINGS}
      notice={notice}
      onNoticeShown={() => setNotice(null)}
      onReload={(next = null) => {
        setNotice(next);
        // 권한(저장 버튼·필드 쓰기)은 레코드 값에 따른 ACL 조건이라 번들도 함께 다시 읽는다
        void Promise.all([record.refetch(), bundle.refetch()]).then(() => setGeneration((g) => g + 1));
      }}
    />
  );
}

function LoadError({ error }: { error: Error }) {
  const status = error instanceof ApiError ? error.status : 0;
  const message = status === 403 ? t('form.noTableAccess') : status === 404 ? t('form.recordNotFound') : t('form.loadFailed');
  usePage(message, { record: false });
  return (
    <section className={styles.form}>
      <h1>{message}</h1>
    </section>
  );
}

interface EditorProps {
  bundle: FormBundle;
  record: DisplayRecord | null;
  sysId: string | null;
  view: string;
  query: string | null;
  dates: DateSettings;
  /** 다시 만들어질 때 처음 보여 줄 안내 (저장 완료) */
  notice: Banner;
  onNoticeShown: () => void;
  onReload: (notice?: Banner) => void;
}

type Banner = { kind: 'error' | 'info'; text: string; conflict?: boolean } | null;

function FormEditor({ bundle, record, sysId, view, query, dates, notice, onNoticeShown, onReload }: EditorProps) {
  const isNew = sysId === null;
  const navigate = useNavigate();
  const location = useLocation();
  const queryClient = useQueryClient();
  /** 저장 후 닫기: 앱 안에서 온 경우만 뒤로. 새 탭·붙여 넣은 링크로 열었으면(첫 항목) 리스트로 (앱 밖으로 나가지 않게) */
  const goBack = () => {
    if (location.key !== 'default') navigate(-1);
    else navigate(appPaths.list(bundle.table, '', view));
  };
  // 마운트 시점 값으로 고정 (이후 props가 바뀌어도 dirty 비교 기준이 흔들리지 않게)
  const [initial] = useState<FormValues>(() => (record ? fromRecord(record) : newRecordValues(bundle, query)));
  const [values, setValues] = useState(initial.values);
  const [displays, setDisplays] = useState(initial.displays);
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [banner, setBanner] = useState<Banner>(notice);
  const [saving, setSaving] = useState(false);
  const [translating, setTranslating] = useState<string | null>(null);
  const formRef = useRef<HTMLFormElement>(null);
  const names = useMemo(() => layoutFields(bundle.layout, bundle.fields), [bundle]);
  const dirty = isDirty(initial.values, values);
  // 패널 동작·버전 복원처럼 서버 쪽에서 레코드가 바뀐 뒤: 편집 중이면 입력을 지키고 [다시 불러오기]만 안내한다
  const reloadAfterServerChange = (next: Banner) => {
    if (!dirty) {
      onReload(next);
      return;
    }
    const prefix = next?.text ?? t('form.serverChanged');
    setBanner({ kind: 'info', text: t('form.serverChangedKeepEdits', { message: prefix }), conflict: true });
  };
  useLeaveGuard(dirty && !saving);

  // 넘겨받은 안내는 한 번만 (이후 다른 이유로 다시 불러와도 반복하지 않는다)
  useEffect(() => {
    if (notice) onNoticeShown();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- 마운트 시 1회
  }, []);

  // 새 레코드의 미리 채운 참조 값(관련 목록 "새로 만들기")은 표시값을 따로 읽는다
  const prefilled = useMemo(() => {
    if (!isNew) return [];
    return Object.entries(bundle.fields).flatMap(([name, info]) => {
      const v = initial.values[name];
      // URL(`?query=`) 값이라 sys_id 형식만 조회한다 (`^OR…`을 넣어 다른 레코드 이름이 보이게 하는 것 방지)
      if (info.type !== 'reference' || !info.reference || !info.reference_display || typeof v !== 'string' || !isSysId(v)) return [];
      return [{ name, table: info.reference, field: info.reference_display, query: `sys_id=${v}` }];
    });
  }, [isNew, bundle, initial]);
  const prefilledLabels = useQueries({
    queries: prefilled.map((x) => ({
      queryKey: ['table', x.table, x.query, [x.field], 1],
      queryFn: () => queryValues(x.table, { query: x.query, fields: [x.field], limit: 1 }),
      staleTime: 60_000,
    })),
  });
  // 사용자가 값을 바꾸지 않은 미리 채운 참조만 조회한 표시값으로 보여 준다
  const shownDisplays = { ...displays };
  prefilled.forEach((x, i) => {
    const label = prefilledLabels[i]?.data?.rows[0]?.[x.field];
    if (typeof label === 'string' && !displays[x.name] && values[x.name] === initial.values[x.name]) shownDisplays[x.name] = label;
  });

  const displayValue = bundle.display_field ? (record?.[bundle.display_field]?.display_value ?? initial.displays[bundle.display_field] ?? String(initial.values[bundle.display_field] ?? '')) : '';
  const title = `${bundle.label} – ${isNew ? t('form.newRecord') : displayValue || sysId}`;
  usePage(title);

  const modCount = typeof initial.values.sys_mod_count === 'number' ? initial.values.sys_mod_count : undefined;
  const canSave = isNew ? bundle.permissions.create : bundle.permissions.write;

  const applyValue = useCallback((name: string, value: FieldValue, given?: string) => {
    setValues((v) => ({ ...v, [name]: value }));
    // 스크립트가 표시값 없이 넣은 날짜도 화면과 같은 형식으로 (client-script-api getDisplayValue)
    const kind = dateKind(bundle.fields[name]?.type);
    const display = given ?? (kind ? formatDateValue(kind, typeof value === 'string' ? value : '', dates) : undefined);
    if (display !== undefined) setDisplays((d) => ({ ...d, [name]: display }));
    // 원문을 고치면 이전 값의 번역은 더 이상 맞지 않는다 (P-19)
    else if (isTranslated(bundle.fields[name])) setDisplays((d) => Object.fromEntries(Object.entries(d).filter(([k]) => k !== name)));
    setErrors((e) => (e[name] ? Object.fromEntries(Object.entries(e).filter(([k]) => k !== name)) : e));
  }, [bundle.fields, dates]);
  // 세션 동안 바뀌지 않는 현재 사용자 (셸과 같은 쿼리 키, P-09 §5)
  const me = useQuery({ queryKey: ['ui', 'me'], queryFn: fetchCurrentUser, staleTime: Infinity, gcTime: Infinity });
  const isAdmin = me.data?.roles.includes('admin') ?? false;
  const dyn = useDynamicForm({
    bundle,
    sysId,
    view,
    values,
    displays: shownDisplays,
    readOnlyForm: !canSave,
    user: me.data,
    setValue: applyValue,
  });

  /** 사용자 입력: 값 반영 → UI Policy 재평가(렌더) → 그 필드 onChange */
  const setField = (name: string, value: FieldValue, display?: string) => {
    const old = values[name];
    applyValue(name, value, display);
    dyn.onUserChange(name, old, value);
  };

  const focusField = (name: string) => {
    const el = formRef.current?.querySelector<HTMLElement>(`[name="${CSS.escape(name)}"]`);
    el?.focus();
  };

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['table', bundle.table] });
    void queryClient.invalidateQueries({ queryKey: ['record', bundle.table, sysId] });
  };

  /** 저장된 원문 (번역은 저장한 원문에만 붙인다) */
  const original = (name: string) => {
    const v = initial.values[name];
    return typeof v === 'string' ? v : '';
  };

  function translated() {
    setTranslating(null);
    invalidate();
    // 메뉴 제목도 번역 필드다
    void queryClient.invalidateQueries({ queryKey: ['ui', 'navigator'] });
    // 폼은 원문을 보여 주므로 편집 상태를 다시 만들지 않는다 (제목만 새로 읽은 record로 바뀐다)
    setBanner({ kind: 'info', text: t('translate.saved') });
  }

  async function save(close: boolean) {
    const clientErrors = validate(bundle, names, values, dates, dyn.states);
    if (Object.keys(clientErrors).length > 0) {
      setErrors(clientErrors);
      const first = names.find((n) => clientErrors[n]);
      if (first) focusField(first);
      return;
    }
    setSaving(true);
    setBanner(null);
    try {
      // onSubmit 스크립트 (false → 저장 안 함, 예외·시간 초과 → 저장 중단, P-08 §8.1·§14 Q3)
      const scripted = await dyn.submit(isNew ? 'insert' : 'update');
      if (scripted === 'cancel') return;
      if (scripted === 'error') {
        setBanner({ kind: 'error', text: t('form.scriptSubmitError') });
        return;
      }
      // 스크립트가 바꾼 값까지 반영하려고 onSubmit 뒤의 최신 값을 쓴다
      const changes = changedValues(bundle, initial.values, dyn.currentValues(), dates, isNew);
      if (isNew) {
        const created = await createRecord(bundle.table, changes);
        invalidate();
        const id = String(created.sys_id);
        if (close) goBack();
        else navigate(appPaths.record(bundle.table, id, view), { replace: true });
        return;
      }
      if (Object.keys(changes).length > 0) {
        await updateRecord(bundle.table, sysId, changes, modCount);
        invalidate();
      }
      if (close) {
        goBack();
        return;
      }
      const saved: Banner = { kind: 'info', text: t('form.saved') };
      setBanner(saved);
      onReload(saved);
    } catch (e) {
      handleError(e);
    } finally {
      setSaving(false);
    }
  }

  function handleError(e: unknown) {
    if (!(e instanceof ApiError)) {
      setBanner({ kind: 'error', text: t('form.error.unknown', { message: e instanceof Error ? e.message : String(e) }) });
      return;
    }
    const fieldErrors = e.errors.filter((x) => x.field);
    if ((e.status === 400 || e.status === 403 || e.status === 422) && fieldErrors.length > 0) {
      const next: Record<string, string> = {};
      const unknown: string[] = [];
      for (const fe of fieldErrors) {
        if (bundle.fields[fe.field] && names.includes(fe.field)) next[fe.field] = fe.message;
        else unknown.push(`${fe.field}: ${fe.message}`);
      }
      setErrors(next);
      if (unknown.length > 0) setBanner({ kind: 'error', text: unknown.join(' / ') });
      const first = names.find((n) => next[n]);
      if (first) focusField(first);
      return;
    }
    if (e.status === 403) {
      setBanner({ kind: 'error', text: t('form.forbidden') });
    } else if (e.status === 409 && e.code === 'MOD_COUNT_CONFLICT') {
      setBanner({ kind: 'error', text: t('form.conflict'), conflict: true });
    } else {
      // BR abort 등: 서버 detail을 텍스트로만 표시
      setBanner({ kind: 'error', text: e.message });
    }
  }

  async function remove() {
    if (!sysId || !window.confirm(t('form.deleteConfirm'))) return;
    setSaving(true);
    try {
      await deleteRecord(bundle.table, sysId);
      invalidate();
      navigate(appPaths.list(bundle.table, '', view), { replace: true });
    } catch (e) {
      handleError(e);
      setSaving(false);
    }
  }

  return (
    <section className={styles.form} aria-labelledby="form-title">
      <header className={styles.header}>
        <h1 id="form-title">{title}</h1>
        <div className={styles.buttons}>
          {canSave && (
            <>
              <button type="button" className={styles.primary} disabled={saving} onClick={() => void save(false)}>
                {saving ? t('form.saving') : t('form.save')}
              </button>
              <button type="button" disabled={saving} onClick={() => void save(true)}>
                {t('form.saveAndClose')}
              </button>
            </>
          )}
          {!isNew && sysId && bundle.tabs.approval && <RequestButton table={bundle.table} sysId={sysId} />}
          {isAdmin && (
            <Link className={styles.headerLink} to={appPaths.designer(bundle.table, bundle.view)}>
              {t('designer.open')}
            </Link>
          )}
          {!isNew && bundle.permissions.delete && (
            <button type="button" className={styles.danger} disabled={saving} onClick={() => void remove()}>
              {t('form.delete')}
            </button>
          )}
        </div>
      </header>
      {banner && (
        <div role={banner.kind === 'error' ? 'alert' : 'status'} className={banner.kind === 'error' ? styles.error : styles.info}>
          <span>{banner.text}</span>
          {banner.conflict && (
            <button
              type="button"
              onClick={() => {
                if (!dirty || window.confirm(t('form.reloadConfirm'))) onReload(null);
              }}
            >
              {t('form.reload')}
            </button>
          )}
        </div>
      )}
      {dyn.messages.length > 0 && (
        <div className={styles.messages}>
          {dyn.messages.map((m, i) => (
            // 스크립트 메시지는 일반 텍스트로만 렌더링 (P-08 §8.2)
            <div key={i} role={m.kind === 'error' ? 'alert' : 'status'} className={m.kind === 'error' ? styles.error : styles.info}>
              {m.text}
            </div>
          ))}
        </div>
      )}
      {isAdmin && dyn.scriptErrors.length > 0 && (
        <div role="alert" className={styles.warning}>
          <ul>
            {dyn.scriptErrors.map((e, i) => (
              <li key={i}>
                {e.timeout
                  ? t('form.scriptTimeout', { name: e.name })
                  : t('form.scriptError', { name: e.name, message: e.line ? `${e.message} (line ${e.line})` : e.message })}
              </li>
            ))}
          </ul>
        </div>
      )}
      {!isNew && sysId && bundle.tabs.workflow && (
        <WorkflowBar
          table={bundle.table}
          sysId={sysId}
          dirty={dirty}
          fieldValues={(names) => {
            const changed = changedValues(bundle, initial.values, dyn.currentValues(), dates, false);
            return Object.fromEntries(names.filter((n) => n in changed).map((n) => [n, changed[n]]));
          }}
          onChanged={() => onReload(null)}
        />
      )}
      {!isNew && sysId && bundle.tabs.sla && <SlaBar table={bundle.table} sysId={sysId} />}
      <form
        ref={formRef}
        noValidate
        onSubmit={(e) => {
          e.preventDefault();
          if (canSave) void save(false);
        }}
      >
        <FormSections
          bundle={bundle}
          values={values}
          displays={shownDisplays}
          errors={errors}
          readOnlyForm={!canSave}
          dates={dates}
          onChange={setField}
          states={dyn.states}
          choicesOf={dyn.choicesOf}
          fieldMessages={dyn.fieldMessages}
          onTranslate={isAdmin && !isNew ? setTranslating : undefined}
          canTranslate={(name) => original(name) !== '' && values[name] === initial.values[name]}
        />
      </form>
      {sysId && translating && bundle.fields[translating] && (
        <TranslationDialog
          info={bundle.fields[translating]}
          target={{
            table: bundle.table,
            owner: bundle.fields[translating].table ?? bundle.table,
            field: translating,
            type: bundle.fields[translating].type,
            sysId,
            original: original(translating),
          }}
          onClose={() => setTranslating(null)}
          onSaved={translated}
        />
      )}
      {!isNew &&
        sysId &&
        record &&
        formExtensions(bundle.table).map((Panel, i) => (
          <Panel key={i} table={bundle.table} sysId={sysId} record={record} values={values} onChanged={() => reloadAfterServerChange(null)} />
        ))}
      {!isNew && sysId && (
        <RecordTabs
          bundle={bundle}
          sysId={sysId}
          onReload={() => {
            void queryClient.invalidateQueries({ queryKey: ['versions', bundle.table, sysId] });
            reloadAfterServerChange({ kind: 'info', text: t('versions.restored') });
          }}
        />
      )}
    </section>
  );
}
