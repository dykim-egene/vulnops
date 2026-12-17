import { useEffect, type ReactNode } from 'react';
import { useLocation, useNavigate } from 'react-router';
import { ApiError } from '../../api/http';
import { t } from '../../shared/i18n';
import styles from './page.module.css';
import { PageFrame } from './PageFrame';
import { pageContent } from './UiPageView';
import { useUiPage } from './useUiPage';

interface PublicPageViewProps {
  pageId: string;
  /** 공개 페이지가 아닐 때 보일 것 (로그인 화면으로 이동). 없는 페이지도 같다 — ID가 있는지 드러내지 않는다 */
  login: ReactNode;
}

/** 로그인하지 않은 사용자가 연 `/p/{page_id}` (P-20 §3). 셸이 없고 사용자 정보와 서버 호출도 없다 */
export function PublicPageView({ pageId, login }: PublicPageViewProps) {
  const { key, search } = useLocation();
  const navigate = useNavigate();
  const page = useUiPage(pageId, true);
  const title = page.data?.title;

  useEffect(() => {
    if (title) document.title = t('app.pageTitle', { title });
  }, [title]);

  if (page.error) {
    const status = page.error instanceof ApiError ? page.error.status : 0;
    if (status === 404) return login;
    return (
      <main className={styles.notice}>
        <p role="alert">{status === 429 ? t('uiPage.tooMany') : t('uiPage.loadFailed')}</p>
        <button type="button" disabled={page.isFetching} onClick={() => void page.refetch()}>
          {t('uiPage.retry')}
        </button>
      </main>
    );
  }
  if (!page.data) {
    return (
      <p role="status" className={styles.notice}>
        {t('page.loading')}
      </p>
    );
  }
  return (
    <main>
      <PageFrame
        key={key}
        title={page.data.title}
        content={pageContent(page.data, Object.fromEntries(new URLSearchParams(search)), null)}
        className={styles.full}
        onNavigate={(path) => void navigate(path)}
        showErrors={false}
      />
    </main>
  );
}
