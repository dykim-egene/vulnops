import { useQuery } from '@tanstack/react-query';
import { fetchCurrentUser, fetchHomePage, fetchNavigator } from '../../api/navigation';

// 쿼리 키는 P-09 §5. 메뉴·사용자는 세션 동안 거의 바뀌지 않으므로 자동 재조회하지 않는다.
const sessionQuery = { staleTime: Infinity, gcTime: Infinity } as const;

export const useNavigator = () =>
  useQuery({ queryKey: ['ui', 'navigator'], queryFn: fetchNavigator, ...sessionQuery });

export const useCurrentUser = () => useQuery({ queryKey: ['ui', 'me'], queryFn: fetchCurrentUser, ...sessionQuery });

export const useHomePage = () => useQuery({ queryKey: ['ui', 'homePage'], queryFn: fetchHomePage, ...sessionQuery });
