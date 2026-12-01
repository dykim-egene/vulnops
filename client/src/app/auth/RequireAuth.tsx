import { Navigate, Outlet, useLocation } from 'react-router';
import { t } from '../../shared/i18n';
import { useAuth } from './AuthProvider';

/** 로그인이 필요한 라우트. 미인증이면 `/login?next=현재경로`로 보낸다. */
export function RequireAuth() {
  const { status } = useAuth();
  const location = useLocation();
  if (status === 'loading') {
    return (
      <p role="status" aria-live="polite">
        {t('auth.loading')}
      </p>
    );
  }
  if (status === 'anonymous') {
    const next = encodeURIComponent(location.pathname + location.search);
    return <Navigate to={`/login?next=${next}`} replace />;
  }
  return <Outlet />;
}
