import { t } from '../../shared/i18n';
import type { LiveFormExtensionProps } from '../admin/formExtensions';
import { ImportActions, useImportSet } from './ImportActions';
import { errorText } from './importText';
import styles from './importset.module.css';

/** 가져오기 이력 폼의 결과 패널: 상태별 행, 원본 값, 만들어진 레코드, 다시 실행·취소 (P-14 §10) */
export function ImportSetPanel({ sysId, onChanged }: LiveFormExtensionProps) {
  const set = useImportSet(sysId);
  return (
    <section className={styles.panel} aria-labelledby="import-set-panel">
      <h2 id="import-set-panel">{t('import.panel.title')}</h2>
      {set.isError && (
        <p role="alert" className={styles.bad}>
          {errorText(set.error)}
        </p>
      )}
      {set.data && <ImportActions set={set.data} onChanged={onChanged} />}
    </section>
  );
}
