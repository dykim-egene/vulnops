import { useEffect } from 'react';
import { useLocation } from 'react-router';
import { t } from '../../shared/i18n';
import { findModuleByUrl } from './navigatorModel';
import { useNavigator } from './queries';
import { useShell } from './ShellContext';

/**
 * 셸 안 페이지 공통 처리: 브라우저 제목 설정 + 히스토리 기록 (P-09 §2.3).
 * 현재 URL과 같은 모듈이 있으면 모듈 제목을 쓴다.
 * @returns 실제로 사용한 페이지 제목
 */
export function usePage(defaultTitle: string, { record = true }: { record?: boolean } = {}): string {
  const { pathname, search } = useLocation();
  const { data } = useNavigator();
  const { recordVisit } = useShell();
  const url = pathname + search;
  const title = findModuleByUrl(data?.applications, url)?.title ?? defaultTitle;

  useEffect(() => {
    document.title = t('app.pageTitle', { title });
    if (record) recordVisit({ url, title });
  }, [title, url, record, recordVisit]);

  return title;
}
