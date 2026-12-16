import { useEffect, useId, useRef, useState, type KeyboardEvent } from 'react';
import {
  datePart,
  dateTimePattern,
  formatDate,
  formatDateValue,
  monthTitle,
  toDateValue,
  today,
  weekdayNames,
  withDatePart,
  type DateKind,
  type DateSettings,
} from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { CalendarIcon, ChevronLeftIcon, ChevronRightIcon } from '../../shared/icons';
import styles from './DateInput.module.css';
import fieldStyles from './fields.module.css';

interface DateInputProps {
  kind: DateKind;
  /** API 값(ISO). 입력 중이라 해석할 수 없으면 입력한 문자열 그대로 */
  value: string;
  settings: DateSettings;
  readOnly?: boolean;
  /** 텍스트 입력 요소의 속성 (id·aria) */
  input?: React.AriaAttributes & { id?: string; name?: string };
  onChange: (value: string, display: string) => void;
}

/** 날짜(시간) 입력: 테넌트 형식 텍스트 + 달력 (P-19 §4.1). 값은 해석되는 즉시 API 형식으로 넘긴다. */
export function DateInput({ kind, value, settings, readOnly = false, input, onChange }: DateInputProps) {
  // 사용자가 입력한 원문. 값이 밖에서 바뀌면(스크립트·초기화) 그 값을 표시한다
  const [draft, setDraft] = useState<{ text: string; value: string } | null>(null);
  const [open, setOpen] = useState(false);
  const rootRef = useRef<HTMLSpanElement>(null);
  const buttonRef = useRef<HTMLButtonElement>(null);
  const text = draft && draft.value === value ? draft.text : formatDateValue(kind, value, settings);

  useEffect(() => {
    if (!open) return;
    const onPointerDown = (e: PointerEvent) => {
      if (!rootRef.current?.contains(e.target as Node)) setOpen(false);
    };
    document.addEventListener('pointerdown', onPointerDown);
    return () => document.removeEventListener('pointerdown', onPointerDown);
  }, [open]);

  function close() {
    setOpen(false);
    buttonRef.current?.focus();
  }

  return (
    <span className={styles.root} ref={rootRef}>
      <input
        {...input}
        className={fieldStyles.input}
        type="text"
        autoComplete="off"
        placeholder={readOnly ? undefined : kind === 'date' ? settings.dateFormat : `${dateTimePattern(settings)} (${settings.timeZone})`}
        value={text}
        readOnly={readOnly}
        onChange={(e) => {
          const next = e.target.value;
          const v = toDateValue(kind, next, settings) ?? next;
          setDraft({ text: next, value: v });
          onChange(v, next);
        }}
        onBlur={() => setDraft(null)}
      />
      {!readOnly && (
        <button
          ref={buttonRef}
          type="button"
          className={styles.toggle}
          aria-label={t('date.open')}
          title={t('date.open')}
          aria-haspopup="dialog"
          aria-expanded={open}
          onClick={() => setOpen((v) => !v)}
        >
          <CalendarIcon />
        </button>
      )}
      {open && (
        <Calendar
          selected={datePart(kind, value, settings)}
          settings={settings}
          onClose={close}
          onPick={(date) => {
            const v = withDatePart(kind, value, date, settings);
            setDraft(null);
            onChange(v, formatDateValue(kind, v, settings));
            close();
          }}
        />
      )}
    </span>
  );
}

// 달력 계산은 `yyyy-MM-dd`를 UTC 자정으로 본다 (TZ·서머타임 영향 없음)
const toMs = (date: string) => Date.parse(`${date}T00:00:00Z`);
const toDate = (ms: number) => new Date(ms).toISOString().slice(0, 10);
const addDays = (date: string, days: number) => toDate(toMs(date) + days * 86_400_000);
const weekday = (date: string) => new Date(toMs(date)).getUTCDay();

/** 같은 날짜의 다른 달. 그 달에 없는 날이면 말일 */
function addMonths(date: string, months: number): string {
  const d = new Date(toMs(date));
  const last = new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + months + 1, 0));
  return toDate(Date.UTC(last.getUTCFullYear(), last.getUTCMonth(), Math.min(d.getUTCDate(), last.getUTCDate())));
}

interface CalendarProps {
  selected: string | null;
  settings: DateSettings;
  onPick: (date: string) => void;
  onClose: () => void;
}

/** 월 달력. 방향키(일·주), Home/End(주의 처음·끝), PageUp/PageDown(월), Enter(선택), Esc(닫기) */
function Calendar({ selected, settings, onPick, onClose }: CalendarProps) {
  const now = today(settings);
  const [active, setActive] = useState(selected ?? now);
  const gridRef = useRef<HTMLTableElement>(null);
  const titleId = useId();
  // 월 이동 버튼을 누를 때는 포커스를 날짜로 옮기지 않는다
  const moveFocus = useRef(true);

  useEffect(() => {
    if (moveFocus.current) gridRef.current?.querySelector<HTMLButtonElement>('button[tabindex="0"]')?.focus();
  }, [active]);

  const first = `${active.slice(0, 8)}01`;
  const weekStart = settings.firstDayOfWeek === 'sunday' ? 0 : 1;
  const offset = (date: string) => (weekday(date) - weekStart + 7) % 7;
  const start = addDays(first, -offset(first));
  const weeks = Array.from({ length: 6 }, (_, w) => Array.from({ length: 7 }, (_, d) => addDays(start, w * 7 + d)));

  function move(date: string, focus: boolean) {
    moveFocus.current = focus;
    setActive(date);
  }

  function onGridKey(e: KeyboardEvent) {
    const next: Record<string, () => string> = {
      ArrowLeft: () => addDays(active, -1),
      ArrowRight: () => addDays(active, 1),
      ArrowUp: () => addDays(active, -7),
      ArrowDown: () => addDays(active, 7),
      Home: () => addDays(active, -offset(active)),
      End: () => addDays(active, 6 - offset(active)),
      PageUp: () => addMonths(active, -1),
      PageDown: () => addMonths(active, 1),
    };
    const target = next[e.key];
    if (!target) return;
    e.preventDefault();
    move(target(), true);
  }

  return (
    <div
      role="dialog"
      aria-label={t('date.calendar')}
      className={styles.popup}
      onKeyDown={(e) => {
        if (e.key !== 'Escape') return;
        // 대화상자 안이면 대화상자까지 닫히지 않게 한다
        e.preventDefault();
        e.stopPropagation();
        onClose();
      }}
    >
      <div className={styles.head}>
        <button type="button" aria-label={t('date.prevMonth')} onClick={() => move(addMonths(active, -1), false)}>
          <ChevronLeftIcon />
        </button>
        <strong id={titleId} aria-live="polite">
          {monthTitle(Number(active.slice(0, 4)), Number(active.slice(5, 7)))}
        </strong>
        <button type="button" aria-label={t('date.nextMonth')} onClick={() => move(addMonths(active, 1), false)}>
          <ChevronRightIcon />
        </button>
      </div>
      <table role="grid" aria-labelledby={titleId} ref={gridRef} onKeyDown={onGridKey}>
        <thead>
          <tr>
            {weekdayNames(settings.firstDayOfWeek).map((n) => (
              <th key={n.long} scope="col" abbr={n.long}>
                {n.short}
              </th>
            ))}
          </tr>
        </thead>
        <tbody>
          {weeks.map((week) => (
            <tr key={week[0]}>
              {week.map((date) => (
                <td key={date} role="gridcell" aria-selected={date === selected}>
                  <button
                    type="button"
                    tabIndex={date === active ? 0 : -1}
                    aria-label={formatDate(date, settings)}
                    aria-current={date === now ? 'date' : undefined}
                    data-outside={date.slice(0, 7) !== active.slice(0, 7) || undefined}
                    onClick={() => onPick(date)}
                  >
                    {Number(date.slice(8))}
                  </button>
                </td>
              ))}
            </tr>
          ))}
        </tbody>
      </table>
      <button type="button" className={styles.today} onClick={() => onPick(now)}>
        {t('date.today')}
      </button>
    </div>
  );
}
