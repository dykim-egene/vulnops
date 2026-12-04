import { t } from "../../shared/i18n";
import styles from "./admin.module.css";

export type Row = { key: string; value: string };

export function toRecord(rows: Row[]): Record<string, string> {
  const out: Record<string, string> = {};
  for (const r of rows) if (r.key.trim()) out[r.key.trim()] = r.value;
  return out;
}

/** 이름·값 목록 편집 (쿼리 파라미터·헤더) */
export function KeyValueEditor({
  label,
  rows,
  onChange,
}: {
  label: string;
  rows: Row[];
  onChange: (rows: Row[]) => void;
}) {
  const set = (i: number, patch: Partial<Row>) =>
    onChange(rows.map((r, j) => (j === i ? { ...r, ...patch } : r)));
  return (
    <fieldset>
      <legend>{label}</legend>
      {rows.map((r, i) => (
        <div key={i} className={styles.toolbar}>
          <input
            aria-label={`${label} ${t("admin.restExplorer.key")} ${i + 1}`}
            value={r.key}
            onChange={(e) => set(i, { key: e.target.value })}
          />
          <input
            aria-label={`${label} ${t("admin.restExplorer.value")} ${i + 1}`}
            value={r.value}
            onChange={(e) => set(i, { value: e.target.value })}
          />
          <button
            type="button"
            onClick={() => onChange(rows.filter((_, j) => j !== i))}
          >
            {t("admin.restExplorer.removeRow")}
          </button>
        </div>
      ))}
      <button
        type="button"
        onClick={() => onChange([...rows, { key: "", value: "" }])}
      >
        {t("admin.restExplorer.addRow")}
      </button>
    </fieldset>
  );
}
