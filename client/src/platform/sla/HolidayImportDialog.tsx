import { keepPreviousData, useMutation, useQuery } from '@tanstack/react-query';
import { useEffect, useId, useRef, useState } from 'react';
import { checkHolidays, holidayKeys, saveHolidays, type HolidayCheck, type HolidayItem } from '../../api/sla';
import type { DateSettings } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { DateInput } from '../fields/DateInput';
import { errorText } from './HolidayDialog';
import styles from './holiday.module.css';

interface Props {
  calendar: string;
  title: string;
  /** 확인이 필요한 점 (전년도 복사: 음력 휴일) */
  note?: string;
  initial: HolidayItem[];
  /** 파일에서 읽지 못한 항목 */
  unread: HolidayCheck['errors'];
  settings: DateSettings;
  onSaved: (count: number) => void;
  onClose: () => void;
}

/** 가져오기·전년도 복사의 확인 화면 (P-16 §3.1). 고칠 때마다 서버가 다시 검사하고, 고른 것만 한 번에 저장한다 */
export function HolidayImportDialog({ calendar, title, note, initial, unread, settings, onSaved, onClose }: Props) {
  const dialog = useRef<HTMLDialogElement>(null);
  const titleId = useId();
  const [items, setItems] = useState(initial);
  // 직접 고른 것만 기억한다. 나머지는 중복이 아니면 고른 것으로 본다
  const [picked, setPicked] = useState<Record<number, boolean>>({});
  useEffect(() => {
    const d = dialog.current;
    if (d && !d.open) {
      if (typeof d.showModal === 'function') d.showModal();
      else d.setAttribute('open', '');
    }
  }, []);

  const check = useQuery({
    queryKey: holidayKeys.check(calendar, items),
    queryFn: () => checkHolidays(calendar, { items }),
    enabled: items.length > 0,
    placeholderData: keepPreviousData,
    staleTime: 0,
  });
  const checked = check.data?.items ?? [];
  const selected = (i: number) => {
    const status = checked[i]?.status;
    return status !== undefined && status !== 'error' && (picked[i] ?? status === 'new');
  };
  const chosen = items.filter((_, i) => selected(i));
  const save = useMutation({ mutationFn: () => saveHolidays(calendar, chosen), onSuccess: onSaved });
  const change = (i: number, changes: Partial<HolidayItem>) => setItems((all) => all.map((x, n) => (n === i ? { ...x, ...changes } : x)));
  const error = save.error ?? check.error;

  return (
    <dialog ref={dialog} className={`${styles.dialog} ${styles.wide}`} aria-labelledby={titleId} onCancel={onClose}>
      <h3 id={titleId}>{title}</h3>
      {note && <p className={styles.note}>{note}</p>}
      {unread.length > 0 && (
        <div className={styles.note}>
          <strong>{t('sla.import.unread', { n: unread.length })}</strong>
          <ul>
            {unread.map((u, i) => (
              <li key={i}>
                {t('sla.import.unreadItem', { n: u.line, name: u.name || '-' })} {u.message}
              </li>
            ))}
          </ul>
        </div>
      )}
      {items.length > 0 && (
        <div className={styles.scroll}>
          <table className={styles.table}>
            <thead>
              <tr>
                <th scope="col">{t('sla.import.use')}</th>
                <th scope="col">{t('sla.holiday.name')}</th>
                <th scope="col">{t('sla.holiday.start')}</th>
                <th scope="col">{t('sla.holiday.end')}</th>
                <th scope="col">{t('sla.holiday.yearlyShort')}</th>
                <th scope="col">{t('sla.import.result')}</th>
              </tr>
            </thead>
            <tbody>
              {items.map((item, i) => {
                const result = checked[i];
                const label = (what: string) => `${what} ${i + 1}`;
                return (
                  <tr key={i}>
                    <td>
                      <input
                        type="checkbox"
                        aria-label={label(t('sla.import.use'))}
                        checked={selected(i)}
                        disabled={!result || result.status === 'error'}
                        onChange={(e) => setPicked({ ...picked, [i]: e.target.checked })}
                      />
                    </td>
                    <td>
                      <input
                        aria-label={label(t('sla.holiday.name'))}
                        value={item.name}
                        maxLength={100}
                        onChange={(e) => change(i, { name: e.target.value })}
                      />
                    </td>
                    <td className={styles.date}>
                      <DateInput
                        kind="date"
                        value={item.start_date}
                        settings={settings}
                        input={{ 'aria-label': label(t('sla.holiday.start')) }}
                        onChange={(v) => change(i, item.start_date === item.end_date ? { start_date: v, end_date: v } : { start_date: v })}
                      />
                    </td>
                    <td className={styles.date}>
                      <DateInput
                        kind="date"
                        value={item.end_date}
                        settings={settings}
                        input={{ 'aria-label': label(t('sla.holiday.end')) }}
                        onChange={(v) => change(i, { end_date: v })}
                      />
                    </td>
                    <td>
                      <input
                        type="checkbox"
                        aria-label={label(t('sla.holiday.yearlyShort'))}
                        checked={item.repeat_yearly}
                        onChange={(e) => change(i, { repeat_yearly: e.target.checked })}
                      />
                    </td>
                    <td className={result?.status === 'new' ? undefined : styles.bad}>
                      {result && (result.message ?? t(result.status === 'duplicate' ? 'sla.import.duplicate' : 'sla.import.new'))}
                    </td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
      {error && (
        <p role="alert" className={styles.error}>
          {errorText(error)}
        </p>
      )}
      <div className={styles.buttons}>
        <button type="button" onClick={onClose}>
          {t('sla.holiday.cancel')}
        </button>
        <button type="button" disabled={chosen.length === 0 || check.isFetching || save.isPending} onClick={() => save.mutate()}>
          {t('sla.import.save', { n: chosen.length })}
        </button>
      </div>
    </dialog>
  );
}
