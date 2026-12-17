import { useQuery } from '@tanstack/react-query';
import { useLocation } from 'react-router';
import { ApiError } from '../../api/http';
import { fetchPublicPage, fetchUiPage } from '../../api/ui';

/** 지금 주소의 UI 페이지 내용. 로그인하지 않았으면(`anonymous`) 공개용 API로 읽는다. 페이지를 열 때마다 새로 읽고(고친 내용이 바로 보이게), 열려 있는 동안에는 다시 읽지 않는다 */
export function useUiPage(pageId: string | undefined, anonymous = false) {
  const { key } = useLocation();
  return useQuery({
    queryKey: ['ui', anonymous ? 'publicPage' : 'page', pageId, key],
    queryFn: () => (anonymous ? fetchPublicPage : fetchUiPage)(pageId ?? ''),
    enabled: !!pageId,
    staleTime: Infinity,
    gcTime: 0,
    retry: (count, error) => count < 1 && !(error instanceof ApiError && error.status < 500),
  });
}
