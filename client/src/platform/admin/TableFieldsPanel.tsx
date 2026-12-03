import { Link } from 'react-router';
import { rawValue } from '../../api/table';
import { t } from '../../shared/i18n';
import { appPaths, isTableName } from '../../shared/url';
import { ListView } from '../list/ListView';
import styles from './admin.module.css';
import type { FormExtensionProps } from './formExtensions';

/**
 * 테이블 폼의 필드·Choice 목록 (P-08 §9.1). `sys_dictionary.name`은 참조가 아닌 테이블 이름 문자열이라 관련 목록(참조
 * 관계)으로 표현할 수 없어 확장 패널로 둔다. 새로 만들기는 테이블 이름을 미리 채운다.
 */
export function TableFieldsPanel({ record }: FormExtensionProps) {
  const name = String(rawValue(record.name) ?? '');
  if (!isTableName(name)) return null;
  const fixed = `name=${name}`;
  return (
    <section className={styles.panel} aria-labelledby="fields-panel">
      <h2 id="fields-panel">{t('admin.tableFields.title')}</h2>
      <div className={styles.toolbar}>
        <Link to={appPaths.designer(name)}>{t('admin.tableFields.design', { table: name })}</Link>
      </div>
      <ListView table="sys_dictionary" view="" query="" embedded={{ fixedQuery: fixed, newQuery: fixed }} />
      <h2>{t('admin.tableFields.choices')}</h2>
      <ListView table="sys_choice" view="" query="" embedded={{ fixedQuery: fixed, newQuery: fixed }} />
    </section>
  );
}
