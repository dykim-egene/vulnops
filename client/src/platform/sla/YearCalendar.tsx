import { useRef, useState, type KeyboardEvent } from 'react';
import { formatDate, monthTitle, weekdayNames, type DateSettings } from '../../shared/format/datetime';
import styles from './holiday.module.css';
import { addDays, weekday, type Occurrence } from './holidays';

const pad = (n: number) => String(n).padStart(2, '0');

interface Props {
  year: number;
  occurrences: Occurrence[];
  settings: DateSettings;
  today: string;
  onPick: (date: string, found: Occurrence | undefined) => void;
}

/** 한 해의 달력 (P-16 §3.1). 탭 한 번으로 들어오고 방향키로 날짜를 옮긴다. 같은 내용이 아래 목록에도 있다 */
export function YearCalendar({ year, occurrences, settings, today, onPick }: Props) {
  const root = useRef<HTMLDivElement>(null);
  const [focused, setFocused] = useState<string | null>(null);
  const first = `${year}-01-01`;
  const last = `${year}-12-31`;
  const inYear = (d: string) => d >= first && d <= last;
  const active = focused && inYear(focused) ? focused : inYear(today) ? today : first;
  const names = weekdayNames(settings.firstDayOfWeek);
  const weekStart = settings.firstDayOfWeek === 'sunday' ? 0 : 1;

  const byDate = new Map<string, Occurrence[]>();
  for (const o of occurrences) {
    for (let d = o.start; d <= o.end; d = addDays(d, 1)) byDate.set(d, [...(byDate.get(d) ?? []), o]);
  }

  function onKeyDown(e: KeyboardEvent) {
    const step = { ArrowLeft: -1, ArrowRight: 1, ArrowUp: -7, ArrowDown: 7 }[e.key];
    if (step === undefined) return;
    e.preventDefault();
    const next = addDays((e.target as HTMLElement).dataset.date ?? active, step);
    if (!inYear(next)) return;
    setFocused(next);
    root.current?.querySelector<HTMLButtonElement>(`[data-date="${next}"]`)?.focus();
  }

  return (
    <div ref={root} className={styles.year} onKeyDown={onKeyDown}>
      {Array.from({ length: 12 }, (_, i) => {
        const start = `${year}-${pad(i + 1)}-01`;
        const days: string[] = [];
        for (let d = start; d.slice(0, 7) === start.slice(0, 7); d = addDays(d, 1)) days.push(d);
        const cells: (string | null)[] = [...Array<null>((weekday(start) - weekStart + 7) % 7).fill(null), ...days];
        const weeks = Array.from({ length: Math.ceil(cells.length / 7) }, (_w, w) => cells.slice(w * 7, w * 7 + 7));
        return (
          <table key={start} className={styles.month}>
            <caption>{monthTitle(year, i + 1)}</caption>
            <thead>
              <tr>
                {names.map((n) => (
                  <th key={n.long} scope="col" abbr={n.long}>
                    {n.short}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {weeks.map((week, w) => (
                <tr key={w}>
                  {week.map((date, c) => {
                    if (!date) return <td key={c} />;
                    const found = byDate.get(date);
                    const label = found?.map((o) => o.holiday.name).join(', ');
                    const weekend = weekday(date) % 6 === 0;
                    return (
                      <td key={c}>
                        <button
                          type="button"
                          data-date={date}
                          tabIndex={date === active ? 0 : -1}
                          className={found ? styles.holiday : weekend ? styles.weekend : styles.day}
                          aria-label={label ? `${formatDate(date, settings)} ${label}` : formatDate(date, settings)}
                          aria-current={date === today ? 'date' : undefined}
                          title={label}
                          onFocus={() => setFocused(date)}
                          onClick={() => onPick(date, found?.[0])}
                        >
                          {Number(date.slice(8))}
                        </button>
                      </td>
                    );
                  })}
                </tr>
              ))}
            </tbody>
          </table>
        );
      })}
    </div>
  );
}
