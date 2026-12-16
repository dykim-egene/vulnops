import { useMutation } from '@tanstack/react-query';
import { useEffect, useId, useRef, useState } from 'react';
import { ApiError } from '../../api/http';
import type { Holiday, HolidayItem } from '../../api/sla';
import { createRecord, deleteRecord, updateRecord } from '../../api/table';
import type { DateSettings } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { DateInput } from '../fields/DateInput';
import styles from './holiday.module.css';
import { isDate } from './holidays';

interface Props {
  calendar: string;
  /** 고칠 휴일. 없으면 새로 만든다 */
  holiday: Holiday | null;
  date: string;
  settings: DateSettings;
  onSaved: () => void;
  onClose: () => void;
}

export function errorText(e: unknown): string {
  if (!(e instanceof ApiError)) return String(e);
  return e.errors.length > 0 ? e.errors.map((x) => x.message).join(' ') : e.message;
}

/** 휴일 하나를 추가·수정·삭제한다. 매년 반복 휴일은 모든 해에 적용된다고 알린다 */
export function HolidayDialog({ calendar, holiday, date, settings, onSaved, onClose }: Props) {
  const dialog = useRef<HTMLDialogElement>(null);
  const id = useId();
  const [draft, setDraft] = useState<HolidayItem>(holiday ?? { name: '', start_date: date, end_date: date, repeat_yearly: false });
  useEffect(() => {
    const d = dialog.current;
    if (d && !d.open) {
      if (typeof d.showModal === 'function') d.showModal();
      else d.setAttribute('open', '');
    }
  }, []);

  const save = useMutation({
    mutationFn: async () => {
      const values = {
        name: draft.name.trim(),
        start_date: draft.start_date,
        end_date: draft.end_date,
        repeat_yearly: draft.repeat_yearly,
      };
      if (holiday) await updateRecord('sys_holiday', holiday.sys_id, values);
      else await createRecord('sys_holiday', { ...values, calendar });
    },
    onSuccess: onSaved,
  });
  const remove = useMutation({ mutationFn: () => deleteRecord('sys_holiday', holiday?.sys_id ?? ''), onSuccess: onSaved });
  const busy = save.isPending || remove.isPending;
  const error = save.error ?? remove.error;
  const valid = draft.name.trim() !== '' && isDate(draft.start_date) && isDate(draft.end_date) && draft.start_date <= draft.end_date;

  return (
    <dialog ref={dialog} className={styles.dialog} aria-labelledby={`${id}-title`} onCancel={onClose}>
      <form
        onSubmit={(e) => {
          e.preventDefault();
          if (valid && !busy) save.mutate();
        }}
      >
        <h3 id={`${id}-title`}>{t(holiday ? 'sla.holiday.edit' : 'sla.holiday.add')}</h3>
        <label htmlFor={`${id}-name`}>{t('sla.holiday.name')}</label>
        <input id={`${id}-name`} value={draft.name} maxLength={100} autoFocus onChange={(e) => setDraft({ ...draft, name: e.target.value })} />
        <label htmlFor={`${id}-start`}>{t('sla.holiday.start')}</label>
        <DateInput
          kind="date"
          value={draft.start_date}
          settings={settings}
          input={{ id: `${id}-start` }}
          onChange={(v) =>
            // 하루짜리 휴일은 종료일도 함께 옮긴다
            setDraft((d) => ({ ...d, start_date: v, end_date: d.end_date === d.start_date || d.end_date < v ? v : d.end_date }))
          }
        />
        <label htmlFor={`${id}-end`}>{t('sla.holiday.end')}</label>
        <DateInput
          kind="date"
          value={draft.end_date}
          settings={settings}
          input={{ id: `${id}-end` }}
          onChange={(v) => setDraft((d) => ({ ...d, end_date: v }))}
        />
        <label>
          <input type="checkbox" checked={draft.repeat_yearly} onChange={(e) => setDraft({ ...draft, repeat_yearly: e.target.checked })} />{' '}
          {t('sla.holiday.yearly')}
        </label>
        {holiday?.repeat_yearly && <p className={styles.muted}>{t('sla.holiday.yearlyHint')}</p>}
        {error && (
          <p role="alert" className={styles.error}>
            {errorText(error)}
          </p>
        )}
        <div className={styles.buttons}>
          {holiday && (
            <button
              type="button"
              disabled={busy}
              className={styles.remove}
              onClick={() => {
                if (window.confirm(t('sla.holiday.deleteConfirm', { name: holiday.name }))) remove.mutate();
              }}
            >
              {t('sla.holiday.delete')}
            </button>
          )}
          <button type="button" onClick={onClose}>
            {t('sla.holiday.cancel')}
          </button>
          <button type="submit" disabled={!valid || busy}>
            {t('sla.holiday.save')}
          </button>
        </div>
      </form>
    </dialog>
  );
}
