import { useState } from 'react';
import { t, useI18n } from '../../shared/i18n';
import { useAuth } from '../auth/AuthProvider';
import { useCurrentUser } from '../shell/queries';
import { usePage } from '../shell/usePage';
import styles from './pages.module.css';

/**
 * `/app/profile` — 본인 언어 변경 (P-19 §2.1). 저장하면 AuthProvider가 화면 전체를 새 언어로 다시 그린다.
 * 가장 중에는 이 세션에만 적용되고 가장한 사용자의 설정은 바뀌지 않는다.
 */
export function ProfilePage() {
  const title = usePage(t('user.profile'));
  const { data: me } = useCurrentUser();
  const { user, changeLanguage } = useAuth();
  const { language, languages } = useI18n();
  const [busy, setBusy] = useState(false);
  const [failed, setFailed] = useState(false);
  if (!me) return <p className={styles.muted}>{t('page.loading')}</p>;

  const impersonating = me.impersonator !== null;
  const own = languages.some((l) => l.id === user?.language) ? (user?.language ?? '') : '';
  const save = async (value: string) => {
    setBusy(true);
    setFailed(false);
    try {
      await changeLanguage(value === '' ? null : value);
    } catch {
      setFailed(true);
    } finally {
      setBusy(false);
    }
  };

  return (
    <section className={styles.placeholder}>
      <h1>{title}</h1>
      <dl className={styles.fields}>
        <div>
          <dt>{t('profile.userName')}</dt>
          <dd>{me.user_name}</dd>
        </div>
        <div>
          <dt>{t('profile.name')}</dt>
          <dd>{me.name}</dd>
        </div>
        <div>
          <dt>
            <label htmlFor="profile-language">{t('profile.language')}</label>
          </dt>
          <dd>
            <select
              id="profile-language"
              value={impersonating ? language : own}
              disabled={busy}
              aria-describedby="profile-language-help"
              onChange={(e) => void save(e.target.value)}
            >
              {!impersonating && <option value="">{t('profile.languageDefault')}</option>}
              {languages.map((l) => (
                <option key={l.id} value={l.id} lang={l.id}>
                  {l.native_name}
                </option>
              ))}
            </select>
          </dd>
        </div>
      </dl>
      <p id="profile-language-help" className={styles.muted}>
        {t(impersonating ? 'profile.languageImpersonating' : 'profile.languageHelp')}
      </p>
      {failed && <p role="alert">{t('profile.languageFailed')}</p>}
    </section>
  );
}
