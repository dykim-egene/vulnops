import { useQuery } from '@tanstack/react-query';
import { fetchCurrentUser, fetchHomePage, fetchNavigator, fetchShellUserData } from '../../api/navigation';

// 쿼리 키는 P-09 §5. 메뉴·사용자는 세션 동안 거의 바뀌지 않으므로 자동 재조회하지 않는다.
const sessionQuery = { staleTime: Infinity, gcTime: Infinity } as const;

export const useNavigator = () =>
  useQuery({ queryKey: ['ui', 'navigator'], queryFn: fetchNavigator, ...sessionQuery });

export const useCurrentUser = () => useQuery({ queryKey: ['ui', 'me'], queryFn: fetchCurrentUser, ...sessionQuery });

export const useHomePage = () => {
  const userId = useCurrentUser().data?.sys_id;
  return useQuery({
    queryKey: ['ui', 'homePage', userId],
    queryFn: () => fetchHomePage(userId ?? ''),
    enabled: !!userId,
    ...sessionQuery,
  });
};

/** 즐겨찾기·히스토리·고정 상태 (P-09 §7.5). 셸이 처음 한 번 읽고 이후에는 로컬 상태 + 서버 쓰기 */
export const useShellUserData = () => {
  const userId = useCurrentUser().data?.sys_id;
  return useQuery({
    queryKey: ['ui', 'shellUserData', userId],
    queryFn: () => fetchShellUserData(userId ?? ''),
    enabled: !!userId,
    ...sessionQuery,
  });
};
