import { useState } from 'react';
import type { FormBundle } from '../../api/ui';
import { t } from '../../shared/i18n';
import { ListView } from '../list/ListView';
import { HistoryTab } from './HistoryTab';
import styles from './form.module.css';

type TabKey = `related:${number}` | 'history';

/** 폼 아래 탭: 관련 목록들 → 히스토리(감사). 선택한 탭만 로드한다 (P-08 §6.1·§6.4). 버전 탭은 M5.3 */
export function RecordTabs({ bundle, sysId }: { bundle: FormBundle; sysId: string }) {
  const tabs: { key: TabKey; label: string }[] = [
    ...bundle.related_lists.map((rl, i) => ({ key: `related:${i}` as TabKey, label: rl.label })),
    ...(bundle.tabs.history ? [{ key: 'history' as TabKey, label: t('form.tab.history') }] : []),
  ];
  const [selected, setSelected] = useState<TabKey | null>(tabs[0]?.key ?? null);
  if (tabs.length === 0 || selected === null) return null;
  const related = selected.startsWith('related:') ? bundle.related_lists[Number(selected.slice('related:'.length))] : undefined;

  return (
    <section className={styles.tabs} aria-label={t('form.tabs')}>
      <div role="tablist" className={styles.tabList}>
        {tabs.map((tab) => (
          <button
            key={tab.key}
            type="button"
            role="tab"
            id={`tab-${tab.key}`}
            aria-selected={tab.key === selected}
            aria-controls="record-tabpanel"
            className={tab.key === selected ? styles.tabActive : styles.tab}
            onClick={() => setSelected(tab.key)}
          >
            {tab.label}
          </button>
        ))}
      </div>
      <div role="tabpanel" id="record-tabpanel" aria-labelledby={`tab-${selected}`} className={styles.tabPanel}>
        {related && (
          <ListView
            key={selected}
            table={related.table}
            view={related.view}
            query=""
            embedded={{ fixedQuery: `${related.field}=${sysId}`, newQuery: `${related.field}=${sysId}` }}
          />
        )}
        {selected === 'history' && <HistoryTab table={bundle.table} sysId={sysId} />}
      </div>
    </section>
  );
}
