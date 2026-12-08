import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useState } from 'react';
import { DATE_PROPERTIES } from '../../api/navigation';
import { queryValues, updateRecord } from '../../api/table';
import { useCurrentUser, useDateSettings } from '../../app/shell/queries';
import { usePage } from '../../app/shell/usePage';
import { DATE_FORMATS, formatDate, formatDateTime, TIME_FORMATS, WEEK_STARTS, weekdayNames, type DateSettings } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import styles from './admin.module.css';

type Choices = Pick<DateSettings, keyof typeof DATE_PROPERTIES>;
const KEYS = Object.keys(DATE_PROPERTIES) as (keyof Choices)[];

/** 일·월이 헷갈리지 않고 오전/오후가 드러나는 예시 시각 */
const SAMPLE = '2026-12-31T06:05:09Z';

/** `/app/basic-settings` — 테넌트의 날짜·시간 형식과 한 주의 시작 요일 (admin, P-19 §4.1·§7) */
export function BasicSettingsPage() {
  const title = usePage(t('settings.title'));
  const me = useCurrentUser();
  const current = useDateSettings();
  const queryClient = useQueryClient();
  const [changes, setChanges] = useState<Partial<Choices>>({});
  const properties = useQuery({
    queryKey: ['table', 'sys_properties', 'dateSettings'],
    queryFn: async () => {
      const page = await queryValues('sys_properties', { query: `nameIN${Object.values(DATE_PROPERTIES).join(',')}`, fields: ['sys_id', 'name', 'value'] });
      return new Map(page.rows.map((r) => [String(r.name), { sysId: String(r.sys_id), value: r.value }]));
    },
  });

  const save = useMutation({
    mutationFn: async (next: Choices) => {
      for (const key of KEYS) {
        const property = properties.data?.get(DATE_PROPERTIES[key]);
        if (!property) throw new Error(t('settings.missing', { name: DATE_PROPERTIES[key] }));
        if (property.value !== next[key]) await updateRecord('sys_properties', property.sysId, { value: next[key] });
      }
    },
    // 서버가 만든 표시값(리스트·이력)도 새 형식으로 다시 읽는다. 일부만 저장된 경우도 있으므로 실패해도 다시 읽는다
    onSettled: () => queryClient.invalidateQueries(),
    onSuccess: () => setChanges({}),
  });

  if (me.data && !me.data.roles.includes('admin')) {
    return (
      <section className={styles.page}>
        <h1>{title}</h1>
        <p role="alert">{t('form.forbidden')}</p>
      </section>
    );
  }
  if (current.isError || properties.isError) return <p role="alert">{t('settings.loadFailed')}</p>;
  if (!current.data || !properties.data) return <p className={styles.muted}>{t('page.loading')}</p>;

  const next: DateSettings = { ...current.data, ...changes };
  const dirty = KEYS.some((k) => next[k] !== current.data[k]);

  function change(patch: Partial<Choices>) {
    save.reset();
    setChanges((c) => ({ ...c, ...patch }));
  }

  return (
    <section className={styles.page}>
      <h1>{title}</h1>
      <p className={styles.muted}>{t('settings.help')}</p>
      <form
        className={styles.settings}
        onSubmit={(e) => {
          e.preventDefault();
          save.mutate(next);
        }}
      >
        <label htmlFor="settings-date">{t('settings.dateFormat')}</label>
        <select id="settings-date" value={next.dateFormat} disabled={save.isPending} onChange={(e) => change({ dateFormat: e.target.value as DateSettings['dateFormat'] })}>
          {DATE_FORMATS.map((f) => (
            <option key={f} value={f}>
              {`${f} (${formatDate(SAMPLE.slice(0, 10), { ...next, dateFormat: f })})`}
            </option>
          ))}
        </select>
        <label htmlFor="settings-time">{t('settings.timeFormat')}</label>
        <select id="settings-time" value={next.timeFormat} disabled={save.isPending} onChange={(e) => change({ timeFormat: e.target.value as DateSettings['timeFormat'] })}>
          {TIME_FORMATS.map((f) => (
            <option key={f} value={f}>
              {f}
            </option>
          ))}
        </select>
        <label htmlFor="settings-week">{t('settings.firstDay')}</label>
        <select id="settings-week" value={next.firstDayOfWeek} disabled={save.isPending} onChange={(e) => change({ firstDayOfWeek: e.target.value as DateSettings['firstDayOfWeek'] })}>
          {WEEK_STARTS.map((d) => (
            <option key={d} value={d}>
              {t(`settings.${d}`)}
            </option>
          ))}
        </select>
        <span>{t('settings.preview')}</span>
        <output htmlFor="settings-date settings-time settings-week" aria-label={t('settings.preview')}>
          {formatDateTime(SAMPLE, next)}
          <br />
          {weekdayNames(next.firstDayOfWeek)
            .map((n) => n.short)
            .join(' ')}
        </output>
        <button type="submit" disabled={!dirty || save.isPending}>
          {save.isPending ? t('settings.saving') : t('settings.save')}
        </button>
      </form>
      {save.isError && (
        <p role="alert" className={styles.error}>
          {save.error.message}
        </p>
      )}
      {save.isSuccess && <p role="status">{t('settings.saved')}</p>}
    </section>
  );
}
