import { t } from '../../shared/i18n';
import fieldStyles from '../fields/fields.module.css';
import { inputProps, type FieldWidgetProps } from '../fields/types';
import styles from './sla.module.css';
import { DAYS, normalizeTime, parseWorkHours, toFieldValue, type Day, type Span, type WorkHours } from './workHours';

const DEFAULT_SPAN: Span = ['09:00', '18:00'];

/** `widget=work_hours` (json): 요일별 업무 시간 입력. 하루에 여러 구간(점심 제외)을 넣을 수 있다 (P-16 §9) */
export function WorkHoursField(p: FieldWidgetProps) {
  const hours = parseWorkHours(p.value);
  const update = (changes: Partial<WorkHours>) => p.onChange(toFieldValue({ ...hours, ...changes }));
  const setSpan = (day: Day, index: number, span: Span) => update({ [day]: hours[day].map((s, i) => (i === index ? span : s)) });
  const copy = (from: Day, target: string) => {
    const days = target === 'all' ? DAYS : target === 'weekdays' ? DAYS.slice(0, 5) : DAYS.filter((d) => d === target);
    update(Object.fromEntries(days.map((d) => [d, hours[from]])));
  };
  const { id, ...aria } = inputProps(p);

  return (
    <div className={styles.hours} id={id} role="group" aria-label={p.info.label} aria-describedby={aria['aria-describedby']}>
      {DAYS.map((day) => {
        const name = t(`sla.day.${day}`);
        const spans = hours[day];
        return (
          <div key={day} className={styles.day}>
            <span>{name}</span>
            <div className={styles.spans}>
              {spans.length === 0 && <span className={styles.muted}>{t('sla.hoursField.off')}</span>}
              {spans.map(([from, to], i) =>
                p.readOnly ? (
                  <span key={i}>
                    {from}–{to}
                  </span>
                ) : (
                  <span key={i} className={styles.span}>
                    <TimeInput label={t('sla.hoursField.from', { day: name })} value={from} onChange={(v) => setSpan(day, i, [v, to])} />
                    –
                    <TimeInput label={t('sla.hoursField.to', { day: name })} value={to} onChange={(v) => setSpan(day, i, [from, v])} />
                    <button
                      type="button"
                      className={fieldStyles.smallButton}
                      aria-label={t('sla.hoursField.remove', { day: name })}
                      onClick={() => update({ [day]: spans.filter((_, n) => n !== i) })}
                    >
                      ×
                    </button>
                  </span>
                ),
              )}
              {!p.readOnly && (
                <button
                  type="button"
                  className={fieldStyles.smallButton}
                  aria-label={t('sla.hoursField.add', { day: name })}
                  onClick={() => update({ [day]: [...spans, spans.length === 0 ? DEFAULT_SPAN : ['', '']] })}
                >
                  +
                </button>
              )}
            </div>
            {!p.readOnly && spans.length > 0 && (
              <select aria-label={t('sla.hoursField.copy', { day: name })} value="" onChange={(e) => copy(day, e.target.value)}>
                <option value="">{t('sla.hoursField.copyTo')}</option>
                <option value="weekdays">{t('sla.hoursField.weekdays')}</option>
                <option value="all">{t('sla.hoursField.everyDay')}</option>
                {DAYS.filter((d) => d !== day).map((d) => (
                  <option key={d} value={d}>
                    {t(`sla.day.${d}`)}
                  </option>
                ))}
              </select>
            )}
          </div>
        );
      })}
      {!p.readOnly && <p className={styles.help}>{t('sla.hoursField.help')}</p>}
    </div>
  );
}

function TimeInput({ label, value, onChange }: { label: string; value: string; onChange: (v: string) => void }) {
  return (
    <input
      className={styles.time}
      type="text"
      inputMode="numeric"
      placeholder="HH:mm"
      maxLength={5}
      aria-label={label}
      value={value}
      onChange={(e) => onChange(e.target.value)}
      onBlur={() => {
        const normal = normalizeTime(value);
        if (normal !== value) onChange(normal);
      }}
    />
  );
}
