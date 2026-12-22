import { useQuery } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { DEFAULT_BRANDING, type Branding } from '../../api/branding';
import { rawValue, type FieldValue } from '../../api/table';
import { LoginLayout } from '../../app/auth/LoginLayout';
import loginStyles from '../../app/auth/LoginPage.module.css';
import { safeColor } from '../../app/branding/useBranding';
import { useCurrentUser } from '../../app/shell/queries';
import { t, useI18n } from '../../shared/i18n';
import { loadTranslations } from '../form/translations';
import styles from './admin.module.css';
import type { LiveFormExtensionProps } from './formExtensions';

const TABLE = 'sys_branding';
const BACKGROUNDS: readonly Branding['background'][] = ['plain', 'color', 'gradient'];
const LAYOUTS: readonly Branding['layout'][] = ['center', 'split_left', 'split_right'];
/** 번역 필드 → 딕셔너리 타입 (P-15 §A.2) */
const TRANSLATED = { title: 'translated_field', message: 'translated_text', footer: 'translated_field' } as const;
type TranslatedField = keyof typeof TRANSLATED;

const text = (v: FieldValue | undefined): string => (typeof v === 'string' ? v : '');
const oneOf = <T extends string>(v: FieldValue | undefined, allowed: readonly T[], fallback: T): T =>
  allowed.find((a) => a === v) ?? fallback;

/** WCAG 상대 휘도 대비. 서버의 저장 검사(흰 글자와 4.5:1, `BrandingWriteHook`)와 같은 식 */
export function contrastWithWhite(hex: string): number {
  const channel = (i: number) => {
    const c = parseInt(hex.slice(i, i + 2), 16) / 255;
    return c <= 0.03928 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4;
  };
  const luminance = 0.2126 * channel(1) + 0.7152 * channel(3) + 0.0722 * channel(5);
  return 1.05 / (luminance + 0.05);
}

/**
 * 브랜딩 폼의 로그인 화면 미리보기 (P-15 §A.6). 저장하지 않은 수정까지 반영하고, 고른 언어의 저장된 번역을 쓴다.
 * 원문을 고쳤으면 그 원문의 번역은 아직 없으므로 원문을 보인다. 미리보기 폼은 입력할 수 없다.
 */
export function BrandingPanel({ sysId, record, values }: LiveFormExtensionProps) {
  const { language, languages } = useI18n();
  const [previewLanguage, setPreviewLanguage] = useState(language);
  const selectId = useId();
  const tenant = useCurrentUser().data?.tenant;

  const saved = (field: TranslatedField) => text(rawValue(record[field]));
  const translations = useQuery({
    queryKey: ['branding-preview', sysId, previewLanguage, saved('title'), saved('message'), saved('footer')],
    queryFn: async () => {
      const out: Partial<Record<TranslatedField, string>> = {};
      for (const field of Object.keys(TRANSLATED) as TranslatedField[]) {
        if (!saved(field)) continue;
        const found = await loadTranslations({ table: TABLE, owner: TABLE, field, type: TRANSLATED[field], sysId, original: saved(field) });
        const hit = found.get(previewLanguage)?.text;
        if (hit) out[field] = hit;
      }
      return out;
    },
    staleTime: 30_000,
  });

  /** 저장된 원문 그대로면 번역, 고쳤으면 고친 원문 */
  const localized = (field: TranslatedField): string | null => {
    const value = text(values[field]);
    if (!value) return null;
    return (value === saved(field) && translations.data?.[field]) || value;
  };

  const branding: Branding = {
    ...DEFAULT_BRANDING,
    title: localized('title'),
    message: localized('message'),
    footer: localized('footer'),
    accent_color: safeColor(text(values.accent_color)),
    background: oneOf(values.background, BACKGROUNDS, 'plain'),
    background_color: safeColor(text(values.background_color)),
    layout: oneOf(values.layout, LAYOUTS, 'center'),
  };
  const accent = branding.accent_color;
  const ratio = accent ? contrastWithWhite(accent) : null;
  const active = values.active === true || values.active === 'true';
  // 로그인 화면과 같이 제목이 비어 있으면 고객 이름 (P-15 §A.2)
  const title = branding.title || tenant || t('app.name');

  return (
    <section className={styles.panel} aria-labelledby="branding-panel">
      <h2 id="branding-panel">{t('admin.branding.title')}</h2>
      <div className={styles.toolbar}>
        <label htmlFor={selectId}>{t('admin.branding.language')}</label>
        <select id={selectId} value={previewLanguage} onChange={(e) => setPreviewLanguage(e.target.value)}>
          {(languages.length ? languages : [{ id: language, native_name: language }]).map((l) => (
            <option key={l.id} value={l.id} lang={l.id}>
              {l.native_name}
            </option>
          ))}
        </select>
      </div>
      <p className={styles.muted}>{t('admin.branding.note')}</p>
      {!active && <p className={styles.muted}>{t('admin.branding.inactive')}</p>}
      {ratio !== null && ratio < 4.5 && (
        <p role="alert" className={styles.error}>
          {t('admin.branding.contrast', { ratio: (Math.floor(ratio * 10) / 10).toFixed(1) })}
        </p>
      )}
      <div inert data-testid="branding-preview">
        <LoginLayout branding={branding} title={title} preview>
          {(message) => (
            <div className={loginStyles.card}>
              <p className={loginStyles.title}>
                {title} · {t('login.title')}
              </p>
              {message}
              <label className={loginStyles.field}>
                <span>{t('login.userName')}</span>
                <input tabIndex={-1} readOnly />
              </label>
              <label className={loginStyles.field}>
                <span>{t('login.password')}</span>
                <input type="password" tabIndex={-1} readOnly />
              </label>
              <button type="button" className={loginStyles.submit} tabIndex={-1}>
                {t('login.submit')}
              </button>
            </div>
          )}
        </LoginLayout>
      </div>
    </section>
  );
}
