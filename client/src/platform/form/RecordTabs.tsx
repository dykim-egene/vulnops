import { useState } from 'react';
import type { FormBundle } from '../../api/ui';
import { t } from '../../shared/i18n';
import { ApprovalLinesPanel } from '../approval/ApprovalLinesPanel';
import { ApprovalTab } from '../approval/ApprovalTab';
import { ListView } from '../list/ListView';
import { RunHistoryTab } from '../workflow/RunHistoryTab';
import { HistoryTab } from './HistoryTab';
import { VersionsTab } from './VersionsTab';
import styles from './form.module.css';

type TabKey = `related:${number}` | 'approvalLines' | 'workflow' | 'approval' | 'history' | 'versions';

/** 폼 아래 탭: 결재선 편집(결재 양식, P-23) → 관련 목록들 → 진행 기록(P-13) → 결재(P-23) → 히스토리(감사) → 버전(메타데이터, admin). 선택한 탭만 로드한다 (P-08 §6.1·§6.4) */
export function RecordTabs({ bundle, sysId, onReload }: { bundle: FormBundle; sysId: string; onReload: () => void }) {
  const tabs: { key: TabKey; label: string }[] = [
    ...(bundle.tabs.approvalLines ? [{ key: 'approvalLines' as TabKey, label: t('approval.lines.title') }] : []),
    ...bundle.related_lists.map((rl, i) => ({ key: `related:${i}` as TabKey, label: rl.label || rl.table })),
    ...(bundle.tabs.workflow ? [{ key: 'workflow' as TabKey, label: t('workflow.work.historyTab') }] : []),
    ...(bundle.tabs.approval ? [{ key: 'approval' as TabKey, label: t('approval.tab') }] : []),
    ...(bundle.tabs.history ? [{ key: 'history' as TabKey, label: t('form.tab.history') }] : []),
    ...(bundle.tabs.versions ? [{ key: 'versions' as TabKey, label: t('form.tab.versions') }] : []),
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
        {selected === 'approvalLines' && <ApprovalLinesPanel template={sysId} canWrite={bundle.permissions.write} />}
        {selected === 'workflow' && <RunHistoryTab table={bundle.table} sysId={sysId} />}
        {selected === 'approval' && <ApprovalTab table={bundle.table} sysId={sysId} />}
        {selected === 'history' && <HistoryTab table={bundle.table} sysId={sysId} />}
        {selected === 'versions' && <VersionsTab table={bundle.table} sysId={sysId} onRestored={onReload} />}
      </div>
    </section>
  );
}
