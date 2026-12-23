import { useQueryClient } from '@tanstack/react-query';
import { useId, useMemo, useState, type FormEvent } from 'react';
import { Link, useParams } from 'react-router';
import { ApiError } from '../../api/http';
import { submitForm, type FormDefinition, type Submitted } from '../../api/portal';
import type { FieldValue } from '../../api/table';
import { useDateSettings } from '../../app/shell/queries';
import { DEFAULT_DATE_SETTINGS, dateKind, formatDateValue } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { portalPaths } from '../../shared/url';
import { FormSections } from '../form/FormSections';
import { changedValues, isDirty, layoutFields, newRecordValues, validate } from '../form/formState';
import { useLeaveGuard } from '../form/useLeaveGuard';
import { usePortalTitle } from './PortalLayout';
import { portalKeys, useFormDefinition } from './queries';
import { defaultDisplays, helpMessages, questionBundle } from './questionForm';
import styles from './portal.module.css';

/** `/portal/forms/{form_id}` — 요청 양식 작성·제출 (P-15 §C.3) */
export function RequestFormPage() {
  const formId = useParams().formId ?? '';
  const def = useFormDefinition(formId);
  usePortalTitle(def.data?.title ?? t('portal.form'));
  if (def.isPending) return <p className={styles.muted}>{t('page.loading')}</p>;
  if (def.isError) {
    const notFound = def.error instanceof ApiError && def.error.status === 404;
    return (
      <section>
        <p role="alert" className={styles.error}>
          {notFound ? t('portal.form.notFound') : t('portal.loadFailed')}
        </p>
        <Link to={portalPaths.home()}>{t('portal.backHome')}</Link>
      </section>
    );
  }
  return <RequestForm key={formId} def={def.data} />;
}

const PREVIEW_PREFIX = 'preview__';

/**
 * 작성 화면 본문. `preview`면 관리 화면의 미리보기로 쓴다: 제출하지 않고 이탈 경고도 없다 (입력 막기는 감싸는 쪽이 `inert`로)
 */
export function RequestForm({ def, preview = false }: { def: FormDefinition; preview?: boolean }) {
  const queryClient = useQueryClient();
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const prefix = preview ? PREVIEW_PREFIX : '';
  const titleId = useId();
  const bundle = useMemo(() => questionBundle(def, prefix), [def, prefix]);
  const names = useMemo(() => layoutFields(bundle.layout, bundle.fields), [bundle]);
  const help = useMemo(() => helpMessages(def, prefix), [def, prefix]);
  const [initial] = useState(() => newRecordValues(bundle, null).values);
  const [values, setValues] = useState<Record<string, FieldValue>>(initial);
  const [displays, setDisplays] = useState<Record<string, string>>(() => defaultDisplays(def, prefix));
  const [errors, setErrors] = useState<Record<string, string>>({});
  const [failure, setFailure] = useState<string | null>(null);
  const [submitting, setSubmitting] = useState(false);
  const [done, setDone] = useState<Submitted | null>(null);
  useLeaveGuard(!preview && !done && isDirty(initial, values));

  const onChange = (name: string, value: FieldValue, given?: string) => {
    setValues((v) => ({ ...v, [name]: value }));
    const kind = dateKind(bundle.fields[name]?.type);
    const display = given ?? (kind ? formatDateValue(kind, typeof value === 'string' ? value : '', dates) : undefined);
    if (display !== undefined) setDisplays((d) => ({ ...d, [name]: display }));
    setErrors((e) => (e[name] ? Object.fromEntries(Object.entries(e).filter(([k]) => k !== name)) : e));
  };

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (submitting || preview) return;
    setFailure(null);
    const clientErrors = validate(bundle, names, values, dates);
    setErrors(clientErrors);
    if (Object.keys(clientErrors).length > 0) {
      setFailure(t('portal.form.fixErrors'));
      return;
    }
    setSubmitting(true);
    try {
      const result = await submitForm(def.form_id, changedValues(bundle, {}, values, dates, true));
      void queryClient.invalidateQueries({ queryKey: portalKeys.all });
      setDone(result);
    } catch (err) {
      if (err instanceof ApiError && err.errors.length > 0) {
        // 질문별 오류 (`errors[].field` = 질문 이름). 질문이 아닌 오류는 위에 모아 보인다
        const byQuestion: Record<string, string> = {};
        const other: string[] = [];
        for (const fe of err.errors) {
          if (fe.field && bundle.fields[fe.field]) byQuestion[fe.field] = fe.message;
          else other.push(fe.message);
        }
        setErrors(byQuestion);
        setFailure(other.length > 0 ? other.join('\n') : t('portal.form.fixErrors'));
      } else if (err instanceof ApiError && err.status === 403) {
        setFailure(t('portal.form.forbidden'));
      } else {
        setFailure(err instanceof Error ? err.message : t('portal.form.failed'));
      }
    } finally {
      setSubmitting(false);
    }
  };

  if (done) {
    return (
      <section className={styles.success} aria-labelledby="portal-submitted">
        <h1 id="portal-submitted">{def.title}</h1>
        <p role="status">{done.message || t('portal.form.submitted', { number: done.number ?? '' })}</p>
        <div className={styles.actions}>
          <Link className={styles.primary} to={portalPaths.request(done.table, done.sys_id)}>
            {t('portal.form.viewRequest')}
          </Link>
          <Link to={portalPaths.home()}>{t('portal.backHome')}</Link>
        </div>
      </section>
    );
  }

  return (
    <section className={styles.formPage} aria-labelledby={titleId}>
      {!preview && (
        <p>
          <Link to={portalPaths.home()}>{t('portal.backHome')}</Link>
        </p>
      )}
      {preview ? <h3 id={titleId}>{def.title}</h3> : <h1 id={titleId}>{def.title}</h1>}
      {def.description && <p className={styles.description}>{def.description}</p>}
      <form noValidate onSubmit={(e) => void submit(e)}>
        {failure && (
          <p role="alert" className={styles.error}>
            {failure}
          </p>
        )}
        <FormSections
          bundle={bundle}
          values={values}
          displays={displays}
          errors={errors}
          readOnlyForm={submitting}
          dates={dates}
          onChange={onChange}
          fieldMessages={help}
        />
        <div className={styles.actions}>
          <button type="submit" className={styles.primary} disabled={submitting}>
            {submitting ? t('portal.form.submitting') : t('portal.form.submit')}
          </button>
        </div>
      </form>
    </section>
  );
}
