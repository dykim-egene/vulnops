import { useQuery } from '@tanstack/react-query';
import { useEffect, useState, type FormEvent } from 'react';
import { Navigate, useNavigate, useSearchParams } from 'react-router';
import { fetchSiteTenant } from '../../api/auth';
import { ApiError } from '../../api/http';
import { applyBuiltinLanguage, t, useI18n, type MessageKey } from '../../shared/i18n';
import { BUILTIN_LANGUAGES } from '../../shared/i18n/builtin';
import { useBranding } from '../branding/useBranding';
import { useAuth } from './AuthProvider';
import { LoginLayout } from './LoginLayout';
import styles from './LoginPage.module.css';

const DEFAULT_TENANT = import.meta.env.VITE_DEFAULT_TENANT ?? '';

/** 로그인 후 이동할 경로. 같은 출처의 절대 경로만 허용한다 (오픈 리다이렉트 방지). */
export function safeNext(next: string | null): string {
  if (!next || !next.startsWith('/') || next.startsWith('//') || next.startsWith('/\\')) return '/';
  if (next.startsWith('/login')) return '/';
  return next;
}

function errorKey(error: unknown): MessageKey {
  if (error instanceof ApiError) {
    if (error.status === 401 || error.status === 400) return 'login.invalid';
    if (error.status === 429) return 'login.tooMany';
    // 서버 다운·프록시 오류(502/503/504, Vite 프록시는 500)는 자격증명 문제와 구분해서 안내
    if (error.status >= 500) return 'login.unavailable';
    return 'login.error';
  }
  // fetch 자체 실패 (네트워크 끊김)
  if (error instanceof TypeError) return 'login.unavailable';
  return 'login.error';
}

/**
 * `/login` (P-04 §6, §11.6). 고객 주소면 테넌트를 묻지 않는다. 로그인 실패 원인은 구분하지 않고 같은 문구를 보여 준다.
 * 고객 브랜딩(P-15 §A)을 함께 받아 적용한다. 브랜딩이 실패하거나 1초 넘게 걸리면 기본 모양이다. 오류 화면은 항상 기본 모양이다.
 */
export function LoginPage() {
  const { status, login } = useAuth();
  const navigate = useNavigate();
  const [params] = useSearchParams();
  const next = safeNext(params.get('next'));
  const site = useQuery({ queryKey: ['site'], queryFn: fetchSiteTenant, staleTime: Infinity, retry: false });
  const [typedTenant, setTypedTenant] = useState(DEFAULT_TENANT);
  const tenant = site.data ?? typedTenant.trim();
  const [userName, setUserName] = useState('');
  const [password, setPassword] = useState('');
  const { language } = useI18n();
  /** 직접 골랐을 때만 서버로 보낸다. 브라우저 언어가 저장된 언어를 덮어쓰지 않게 한다 (P-19 §2.1) */
  const [chosen, setChosen] = useState<string>();
  const [submitting, setSubmitting] = useState(false);
  const [error, setError] = useState<MessageKey | null>(null);
  const { branding, pending: brandingPending } = useBranding(language);
  const title = branding.title || site.data || t('app.name');
  /** 브랜딩은 처음 한 번만 기다린다. 언어를 바꿀 때 다시 받는 동안 폼을 감추지 않는다 */
  const [brandingReady, setBrandingReady] = useState(false);
  if (!brandingPending && !brandingReady) setBrandingReady(true);

  useEffect(() => {
    if (branding.title) document.title = branding.title;
  }, [branding.title]);

  if (status === 'authenticated' && !submitting) {
    return <Navigate to={next} replace />;
  }

  const onSubmit = async (e: FormEvent<HTMLFormElement>) => {
    e.preventDefault();
    setSubmitting(true);
    setError(null);
    try {
      await login(tenant, userName.trim(), password, chosen);
      navigate(next, { replace: true });
    } catch (err) {
      setError(errorKey(err));
      setPassword('');
      setSubmitting(false);
    }
  };

  if (site.isPending || (!brandingReady && !site.isError)) {
    return (
      <main className={styles.page}>
        <p role="status">{t('auth.loading')}</p>
      </main>
    );
  }

  if (site.isError) {
    const unknownHost = site.error instanceof ApiError && site.error.code === 'UNKNOWN_HOST';
    return (
      <main className={styles.page}>
        <div className={styles.card}>
          <h1 className={styles.title}>{t('app.name')}</h1>
          <p role="alert" className={styles.error}>
            {t(unknownHost ? 'login.unknownHost' : 'login.unavailable')}
          </p>
          {!unknownHost && (
            <button type="button" className={styles.submit} disabled={site.isFetching} onClick={() => void site.refetch()}>
              {t('login.retry')}
            </button>
          )}
        </div>
      </main>
    );
  }

  return (
    <LoginLayout branding={branding} title={title}>
      {(message) => (
        <form className={styles.card} onSubmit={onSubmit} aria-labelledby="login-title">
          <h1 id="login-title" className={styles.title}>
            {title} · {t('login.title')}
          </h1>
          {message}
          {error && (
            <p role="alert" className={styles.error}>
              {t(error)}
            </p>
          )}
          {site.data ? (
            <div className={styles.field}>
              <span>{t('login.tenant')}</span>
              <strong>{site.data}</strong>
            </div>
          ) : (
            <label className={styles.field}>
              <span>{t('login.tenant')}</span>
              <input
                name="tenant"
                value={typedTenant}
                onChange={(e) => setTypedTenant(e.target.value)}
                autoComplete="organization"
                required
                maxLength={30}
              />
            </label>
          )}
          <label className={styles.field}>
            <span>{t('login.userName')}</span>
            <input
              name="user_name"
              value={userName}
              onChange={(e) => setUserName(e.target.value)}
              autoComplete="username"
              required
              maxLength={100}
              autoFocus
            />
          </label>
          <label className={styles.field}>
            <span>{t('login.password')}</span>
            <input
              name="password"
              type="password"
              value={password}
              onChange={(e) => setPassword(e.target.value)}
              autoComplete="current-password"
              required
              maxLength={256}
            />
          </label>
          <label className={styles.field}>
            <span>{t('login.language')}</span>
            <select
              name="language"
              value={language}
              onChange={(e) => {
                setChosen(e.target.value);
                applyBuiltinLanguage(e.target.value);
              }}
            >
              {BUILTIN_LANGUAGES.map((l) => (
                <option key={l.id} value={l.id} lang={l.id}>
                  {l.native_name}
                </option>
              ))}
            </select>
          </label>
          <button type="submit" className={styles.submit} disabled={submitting}>
            {submitting ? t('login.submitting') : t('login.submit')}
          </button>
        </form>
      )}
    </LoginLayout>
  );
}
