import { useNavigate, useLocation, useParams } from 'react-router';
import { ApiError } from '../../api/http';
import type { CurrentUser } from '../../api/navigation';
import type { UiPage } from '../../api/ui';
import { useCurrentUser } from '../../app/shell/queries';
import { usePage } from '../../app/shell/usePage';
import { t } from '../../shared/i18n';
import styles from './page.module.css';
import { PageFrame } from './PageFrame';
import type { PageContent } from './pageBridge';
import { useUiPage } from './useUiPage';

/** 편집할 수 있는 사람에게만 스크립트 오류를 보인다 */
export const canEditPages = (user: CurrentUser | undefined) =>
  user?.roles.some((role) => role === 'admin' || role === 'script_admin') ?? false;

/** 공개 페이지는 로그인한 사용자가 열어도 사용자 정보와 서버 호출이 없다 (P-20 §5) */
export function pageContent(
  page: Pick<UiPage, 'html' | 'css' | 'script' | 'messages' | 'access'>,
  params: Record<string, string>,
  user: CurrentUser | null,
): PageContent {
  return {
    html: page.html ?? '',
    css: page.css ?? '',
    script: page.script ?? '',
    messages: page.messages,
    params,
    user: page.access === 'public' ? null : user,
  };
}

/** `/p/{page_id}` — UI 페이지 (P-20 §3). 상단바·내비게이터 표시는 AppShell이 같은 내용을 보고 정한다 */
export function UiPageView() {
  const { pageId } = useParams();
  const { key, search } = useLocation();
  const navigate = useNavigate();
  const page = useUiPage(pageId);
  const me = useCurrentUser();

  const error = page.error ?? me.error;
  if (error) return <PageError notFound={error instanceof ApiError && error.status === 404} />;
  if (!page.data || !me.data) {
    return (
      <p role="status" className={styles.notice}>
        {t('page.loading')}
      </p>
    );
  }
  return (
    <OpenPage
      key={key}
      page={page.data}
      user={me.data}
      params={Object.fromEntries(new URLSearchParams(search))}
      onNavigate={(path) => void navigate(path)}
    />
  );
}

interface OpenPageProps {
  page: UiPage;
  user: CurrentUser;
  params: Record<string, string>;
  onNavigate: (path: string) => void;
}

function OpenPage({ page, user, params, onNavigate }: OpenPageProps) {
  usePage(page.title, { fixed: true });
  return (
    <PageFrame
      title={page.title}
      content={pageContent(page, params, user)}
      className={page.show_shell ? styles.inShell : styles.full}
      onNavigate={onNavigate}
      showErrors={canEditPages(user)}
    />
  );
}

function PageError({ notFound }: { notFound: boolean }) {
  const message = notFound ? t('page.notFound') : t('uiPage.loadFailed');
  usePage(message, { record: false, fixed: true });
  return (
    <section>
      <h1>{message}</h1>
      {notFound && <p>{t('page.notFoundBody')}</p>}
    </section>
  );
}
