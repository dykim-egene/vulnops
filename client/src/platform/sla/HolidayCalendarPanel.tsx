import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useId, useRef, useState } from 'react';
import {
  checkHolidays,
  fetchAffected,
  fetchHolidays,
  holidayKeys,
  recalculateAll,
  type Holiday,
  type HolidayCheck,
  type HolidayItem,
} from '../../api/sla';
import { useDateSettings } from '../../app/shell/queries';
import { DEFAULT_DATE_SETTINGS, formatDate, today as todayOf } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { ChevronLeftIcon, ChevronRightIcon } from '../../shared/icons';
import adminStyles from '../admin/admin.module.css';
import type { FormExtensionProps } from '../admin/formExtensions';
import { errorText, HolidayDialog } from './HolidayDialog';
import { HolidayImportDialog } from './HolidayImportDialog';
import { YearCalendar } from './YearCalendar';
import styles from './holiday.module.css';
import { copyFrom, decodeText, holidaysOf, missingYear } from './holidays';

const MAX_FILE_BYTES = 1024 * 1024;

interface Review {
  title: string;
  note?: string;
  items: HolidayItem[];
  unread: HolidayCheck['errors'];
}

/** 휴일 달력 폼의 관리 패널 (P-16 §3.1): 연도별 달력·목록, 파일 가져오기, 전년도 복사, 일괄 다시 계산 */
export function HolidayCalendarPanel({ sysId }: FormExtensionProps) {
  const heading = useId();
  const client = useQueryClient();
  const file = useRef<HTMLInputElement>(null);
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const today = todayOf(dates);
  const [chosenYear, setYear] = useState<number | null>(null);
  const year = chosenYear ?? Number(today.slice(0, 4));
  const [editing, setEditing] = useState<{ holiday: Holiday | null; date: string } | null>(null);
  const [review, setReview] = useState<Review | null>(null);
  const [message, setMessage] = useState<string | null>(null);

  const list = useQuery({ queryKey: holidayKeys.all(sysId), queryFn: () => fetchHolidays(sysId) });
  const affected = useQuery({ queryKey: holidayKeys.affected(sysId), queryFn: () => fetchAffected(sysId) });
  const refresh = () => void client.invalidateQueries({ queryKey: holidayKeys.all(sysId) });

  const read = useMutation({
    mutationFn: async (f: File) => {
      const format = /\.(csv|ics)$/i.exec(f.name)?.[1]?.toLowerCase();
      if (format !== 'csv' && format !== 'ics') throw new FileProblem(t('sla.import.type'));
      if (f.size > MAX_FILE_BYTES) throw new FileProblem(t('sla.import.tooLarge'));
      const result = await checkHolidays(sysId, { format, content: decodeText(await f.arrayBuffer()) });
      return { name: f.name, result };
    },
    onSuccess: ({ name, result }) => setReview({ title: t('sla.import.title', { name }), items: result.items.map(toItem), unread: result.errors }),
  });
  const recalculate = useMutation({
    mutationFn: () => recalculateAll(sysId),
    onSuccess: (n) => setMessage(t('sla.recalculate.done', { n })),
  });

  const holidays = list.data ?? [];
  const occurrences = holidaysOf(year, holidays);
  const copies = copyFrom(year - 1, holidays);
  const missing = list.data ? missingYear(today, holidays) : null;
  const error = list.error ?? read.error ?? recalculate.error;
  const count = affected.data ?? 0;

  return (
    <section className={adminStyles.panel} aria-labelledby={heading}>
      <h2 id={heading}>{t('sla.holiday.title')}</h2>
      {missing !== null && (
        <p role="status" className={styles.note}>
          {t('sla.holiday.missing', { year: missing })}{' '}
          {year !== missing && (
            <button type="button" onClick={() => setYear(missing)}>
              {t('sla.holiday.goTo', { year: missing })}
            </button>
          )}
        </p>
      )}
      <div className={adminStyles.toolbar}>
        <button type="button" aria-label={t('sla.holiday.prevYear')} onClick={() => setYear(year - 1)}>
          <ChevronLeftIcon />
        </button>
        <strong aria-live="polite">{year}</strong>
        <button type="button" aria-label={t('sla.holiday.nextYear')} onClick={() => setYear(year + 1)}>
          <ChevronRightIcon />
        </button>
        <button type="button" onClick={() => setEditing({ holiday: null, date: today.startsWith(String(year)) ? today : `${year}-01-01` })}>
          {t('sla.holiday.add')}
        </button>
        <button type="button" disabled={read.isPending} onClick={() => file.current?.click()}>
          {t('sla.import.open')}
        </button>
        <input
          ref={file}
          type="file"
          hidden
          accept=".csv,.ics,text/csv,text/calendar"
          aria-label={t('sla.import.open')}
          onChange={(e) => {
            const f = e.target.files?.[0];
            e.target.value = ''; // 같은 파일을 고쳐서 다시 고를 수 있게
            setMessage(null);
            if (f) read.mutate(f);
          }}
        />
        <button
          type="button"
          disabled={copies.length === 0}
          onClick={() => setReview({ title: t('sla.copy.title', { from: year - 1, to: year }), note: t('sla.copy.note'), items: copies, unread: [] })}
        >
          {t('sla.copy.open', { year: year - 1 })}
        </button>
      </div>
      <p className={adminStyles.muted}>{t('sla.import.help')}</p>
      {error && (
        <p role="alert" className={adminStyles.error}>
          {error instanceof FileProblem ? error.message : errorText(error)}
        </p>
      )}
      {message && <p role="status">{message}</p>}

      <YearCalendar
        year={year}
        occurrences={occurrences}
        settings={dates}
        today={today}
        onPick={(date, found) => setEditing({ holiday: found?.holiday ?? null, date })}
      />
      <h3>{t('sla.holiday.list', { year, n: occurrences.length })}</h3>
      {occurrences.length === 0 ? (
        <p className={adminStyles.muted}>{list.isPending ? t('page.loading') : t('sla.holiday.none')}</p>
      ) : (
        <table className={adminStyles.table}>
          <tbody>
            {occurrences.map((o) => (
              <tr key={`${o.holiday.sys_id}/${o.start}`}>
                <td>
                  {formatDate(o.start, dates)}
                  {o.end !== o.start && ` – ${formatDate(o.end, dates)}`}
                </td>
                <td>
                  <button type="button" className={styles.link} onClick={() => setEditing({ holiday: o.holiday, date: o.start })}>
                    {o.holiday.name}
                  </button>
                </td>
                <td>{o.holiday.repeat_yearly && t('sla.holiday.yearlyShort')}</td>
              </tr>
            ))}
          </tbody>
        </table>
      )}

      <h3>{t('sla.recalculate.title')}</h3>
      <p className={adminStyles.muted}>{t('sla.recalculate.help')}</p>
      <button
        type="button"
        disabled={count === 0 || recalculate.isPending}
        onClick={() => {
          setMessage(null);
          if (window.confirm(t('sla.recalculate.confirm', { n: count }))) recalculate.mutate();
        }}
      >
        {t('sla.recalculate.run', { n: count })}
      </button>

      {editing && (
        <HolidayDialog
          calendar={sysId}
          holiday={editing.holiday}
          date={editing.date}
          settings={dates}
          onClose={() => setEditing(null)}
          onSaved={() => {
            setEditing(null);
            refresh();
          }}
        />
      )}
      {review && (
        <HolidayImportDialog
          calendar={sysId}
          title={review.title}
          note={review.note}
          initial={review.items}
          unread={review.unread}
          settings={dates}
          onClose={() => setReview(null)}
          onSaved={(n) => {
            setReview(null);
            setMessage(t('sla.import.saved', { n }));
            refresh();
          }}
        />
      )}
    </section>
  );
}

/** 서버에 보내기 전에 찾은 파일 문제 */
class FileProblem extends Error {}

const toItem = (c: HolidayItem): HolidayItem => ({
  name: c.name,
  start_date: c.start_date,
  end_date: c.end_date,
  repeat_yearly: c.repeat_yearly,
});
