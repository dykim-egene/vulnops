import { useQueries, useQuery, useQueryClient } from '@tanstack/react-query';
import { useEffect, useMemo, useRef, useState } from 'react';
import { useLocation, useNavigate } from 'react-router';
import { fetchTimeZone } from '../../api/navigation';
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
import { usePage } from '../../app/shell/usePage';
import { t } from '../../shared/i18n';
import { appPaths, isSysId } from '../../shared/url';
import { FormSections } from './FormSections';
import { RecordTabs } from './RecordTabs';
import { changedValues, fromRecord, isDirty, layoutFields, newRecordValues, validate, type FormValues } from './formState';
import styles from './form.module.css';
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
  const timeZone = useQuery({ queryKey: ['ui', 'timeZone'], queryFn: fetchTimeZone, staleTime: Infinity });
  // 다시 불러오면 FormEditor가 새로 만들어지므로 저장 안내는 여기서 들고 넘긴다
  const [notice, setNotice] = useState<Banner>(null);
  // 편집 상태는 명시적으로 다시 불러올 때(저장·충돌 해결)만 새로 만든다. 백그라운드 재조회(재연결 등)로
  // 바뀐 record는 편집 중인 값을 덮지 않는다
  const [generation, setGeneration] = useState(0);

  const error = bundle.error ?? record.error;
  if (error) return <LoadError error={error} />;
  // 날짜시간 입력을 UTC로 바꿀 TZ가 정해지기 전에는 편집 화면을 열지 않는다 (기본 UTC로 저장되는 것 방지)
  if (!bundle.data || (sysId !== null && !record.data) || timeZone.isPending) return <p className={styles.muted}>{t('page.loading')}</p>;
  return (
    <FormEditor
      key={`${table}/${sysId ?? 'new'}/${generation}`}
      bundle={bundle.data}
      record={record.data ?? null}
      sysId={sysId}
      view={view}
      query={query}
      timeZone={timeZone.data ?? 'UTC'}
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
  timeZone: string;
  /** 다시 만들어질 때 처음 보여 줄 안내 (저장 완료) */
  notice: Banner;
  onNoticeShown: () => void;
  onReload: (notice?: Banner) => void;
}

type Banner = { kind: 'error' | 'info'; text: string; conflict?: boolean } | null;

function FormEditor({ bundle, record, sysId, view, query, timeZone, notice, onNoticeShown, onReload }: EditorProps) {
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
  const formRef = useRef<HTMLFormElement>(null);
  const names = useMemo(() => layoutFields(bundle.layout, bundle.fields), [bundle]);
  const dirty = isDirty(initial.values, values);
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

  const displayValue = bundle.display_field ? (initial.displays[bundle.display_field] ?? String(initial.values[bundle.display_field] ?? '')) : '';
  const title = `${bundle.label} – ${isNew ? t('form.newRecord') : displayValue || sysId}`;
  usePage(title);

  const modCount = typeof initial.values.sys_mod_count === 'number' ? initial.values.sys_mod_count : undefined;
  const canSave = isNew ? bundle.permissions.create : bundle.permissions.write;

  const setField = (name: string, value: FieldValue, display?: string) => {
    setValues((v) => ({ ...v, [name]: value }));
    if (display !== undefined) setDisplays((d) => ({ ...d, [name]: display }));
    setErrors((e) => (e[name] ? Object.fromEntries(Object.entries(e).filter(([k]) => k !== name)) : e));
  };

  const focusField = (name: string) => {
    const el = formRef.current?.querySelector<HTMLElement>(`[name="${CSS.escape(name)}"]`);
    el?.focus();
  };

  const invalidate = () => {
    void queryClient.invalidateQueries({ queryKey: ['table', bundle.table] });
    void queryClient.invalidateQueries({ queryKey: ['record', bundle.table, sysId] });
  };

  async function save(close: boolean) {
    const clientErrors = validate(bundle, names, values, timeZone);
    if (Object.keys(clientErrors).length > 0) {
      setErrors(clientErrors);
      const first = names.find((n) => clientErrors[n]);
      if (first) focusField(first);
      return;
    }
    const changes = changedValues(bundle, initial.values, values, timeZone, isNew);
    setSaving(true);
    setBanner(null);
    try {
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
          timeZone={timeZone}
          onChange={setField}
        />
      </form>
      {!isNew && sysId && <RecordTabs bundle={bundle} sysId={sysId} />}
    </section>
  );
}
