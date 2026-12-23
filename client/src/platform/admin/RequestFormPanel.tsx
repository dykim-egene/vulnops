import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { fetchFormPreview } from '../../api/portal';
import { rawValue } from '../../api/table';
import { t, useI18n } from '../../shared/i18n';
import { RequestForm } from '../portal/RequestFormPage';
import styles from './admin.module.css';
import type { LiveFormExtensionProps } from './formExtensions';

/**
 * 요청 양식 폼의 미리보기 (P-15 §C.4): 저장된 양식·질문으로 포털 작성 화면을 입력 불가 상태로 그린다. 언어를 고르면 그 언어의 저장된 번역을 쓴다.
 * 질문은 관련 목록에서 따로 저장하므로 [새로 고침]으로 다시 받는다. 비활성 양식도 보인다 (포털에는 나오지 않는다).
 */
export function RequestFormPanel({ sysId, record }: LiveFormExtensionProps) {
  const { language, languages } = useI18n();
  const [previewLanguage, setPreviewLanguage] = useState(language);
  const selectId = useId();
  const modCount = String(rawValue(record.sys_mod_count) ?? '');
  const preview = useQuery({
    queryKey: ['portal-preview', sysId, previewLanguage, modCount],
    queryFn: () => fetchFormPreview(sysId, previewLanguage),
    retry: false,
    // 언어를 바꾸는 동안 이전 미리보기를 둔다 (깜빡임 방지)
    placeholderData: keepPreviousData,
  });
  const active = rawValue(record.active) === true || rawValue(record.active) === 'true';

  return (
    <section className={styles.panel} aria-labelledby="request-form-preview">
      <h2 id="request-form-preview">{t('admin.requestForm.title')}</h2>
      <div className={styles.toolbar}>
        <label htmlFor={selectId}>{t('admin.requestForm.language')}</label>
        <select id={selectId} value={previewLanguage} onChange={(e) => setPreviewLanguage(e.target.value)}>
          {(languages.length ? languages : [{ id: language, native_name: language }]).map((l) => (
            <option key={l.id} value={l.id} lang={l.id}>
              {l.native_name}
            </option>
          ))}
        </select>
        <button type="button" onClick={() => void preview.refetch()} disabled={preview.isFetching}>
          {t('admin.requestForm.refresh')}
        </button>
      </div>
      <p className={styles.muted}>{t('admin.requestForm.note')}</p>
      {!active && <p className={styles.muted}>{t('admin.requestForm.inactive')}</p>}
      {preview.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
      {preview.isError && (
        <p role="alert" className={styles.error}>
          {t('admin.requestForm.failed')}
        </p>
      )}
      {preview.data && (
        <div inert data-testid="request-form-preview">
          {/* 언어·질문이 바뀌면 입력 상태를 새로 만든다 */}
          <RequestForm key={`${previewLanguage}/${preview.dataUpdatedAt}`} def={preview.data} preview />
        </div>
      )}
    </section>
  );
}
