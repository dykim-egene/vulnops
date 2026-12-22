import { useEffect } from 'react';
import { useLocation } from 'react-router';
import { t } from '../../shared/i18n';
import { useShellBranding } from '../branding/useBranding';
import { findModuleByUrl } from './navigatorModel';
import { useCurrentUser, useNavigator } from './queries';
import { useShell } from './ShellContext';

/**
 * 셸 안 페이지 공통 처리: 브라우저 제목 설정 + 히스토리 기록 (P-09 §2.3).
 * 현재 URL과 같은 모듈이 있으면 모듈 제목을 쓴다. 탭 제목에는 테넌트를 앞에 붙인다 (`/auth/me`를 받기 전에는 생략).
 * 고객 브랜딩 제목이 있으면 기본 이름 대신 쓴다 (P-15 §A.3).
 * @param fixed 모듈 제목 대신 항상 `defaultTitle`을 쓴다 (UI 페이지는 자기 제목이 있다, P-20 §3)
 * @returns 실제로 사용한 페이지 제목
 */
export function usePage(defaultTitle: string, { record = true, fixed = false }: { record?: boolean; fixed?: boolean } = {}): string {
  const { pathname, search } = useLocation();
  const { data } = useNavigator();
  const { recordVisit } = useShell();
  const tenant = useCurrentUser().data?.tenant;
  const brand = useShellBranding().title;
  const url = pathname + search;
  const title = (fixed ? undefined : findModuleByUrl(data?.applications, url)?.title) ?? defaultTitle;

  useEffect(() => {
    if (record) recordVisit({ url, title });
  }, [title, url, record, recordVisit]);

  // 제목만 바꾸는 effect를 나눠, tenant가 늦게 도착해도 히스토리를 다시 기록하지 않게 한다
  useEffect(() => {
    if (brand) document.title = tenant ? t('app.pageTitleBrandTenant', { tenant, title, brand }) : t('app.pageTitleBrand', { title, brand });
    else document.title = tenant ? t('app.pageTitleTenant', { tenant, title }) : t('app.pageTitle', { title });
  }, [title, tenant, brand]);

  return title;
}
