import { Navigate, Outlet, useLocation, useMatch } from 'react-router';
import { PublicPageView } from '../../platform/page/PublicPageView';
import { t } from '../../shared/i18n';
import { useAuth } from './AuthProvider';

/** 로그인이 필요한 라우트. 미인증이면 `/login?next=현재경로`로 보낸다. `/p/…`는 공개 페이지일 수 있어 먼저 확인한다 (P-20 §3). */
export function RequireAuth() {
  const { status } = useAuth();
  const location = useLocation();
  const pageId = useMatch('/p/:pageId')?.params.pageId;
  if (status === 'loading') {
    return (
      <p role="status" aria-live="polite">
        {t('auth.loading')}
      </p>
    );
  }
  if (status === 'anonymous') {
    const next = encodeURIComponent(location.pathname + location.search);
    const login = <Navigate to={`/login?next=${next}`} replace />;
    return pageId ? <PublicPageView pageId={pageId} login={login} /> : login;
  }
  return <Outlet />;
}
