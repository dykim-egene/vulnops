import { useQueryClient } from '@tanstack/react-query';
import { createContext, Fragment, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import * as authApi from '../../api/auth';
import { setSessionExpiredHandler } from '../../api/http';
import { fetchMessages } from '../../api/i18n';
import { applyBuiltinLanguage, applyEnglish, applyMessages } from '../../shared/i18n';

export type AuthStatus = 'loading' | 'authenticated' | 'anonymous';

interface AuthState {
  status: AuthStatus;
  user: authApi.AuthUser | null;
  login: (tenant: string, userName: string, password: string, language?: string) => Promise<void>;
  logout: () => Promise<void>;
  /** admin이 다른 사용자로 가장 (P-04 §8.3). 서버 데이터 캐시를 비워 대상 권한으로 다시 읽는다. */
  impersonate: (userName: string) => Promise<void>;
  endImpersonation: () => Promise<void>;
  /** 언어를 저장하고 화면 전체를 새 언어로 다시 그린다 (P-19 §2.1). null이면 기본 언어 */
  changeLanguage: (language: string | null) => Promise<void>;
}

/** 사용자 언어 문구를 받아 적용한다. 실패해도 영어로 계속 쓸 수 있다 */
async function loadMessages(): Promise<void> {
  try {
    applyMessages(await fetchMessages());
  } catch {
    applyEnglish();
  }
}

const AuthContext = createContext<AuthState | null>(null);

/** 로그인 상태 (P-04 §6). 시작 시 refresh 쿠키로 세션을 복구하고, 세션이 끝나면 캐시된 서버 데이터를 비운다. */
export function AuthProvider({ children }: { children: ReactNode }) {
  const queryClient = useQueryClient();
  const [status, setStatus] = useState<AuthStatus>('loading');
  const [user, setUser] = useState<authApi.AuthUser | null>(null);
  /** 바뀌면 하위 화면을 새로 만든다. t()는 렌더링 시점의 문구를 쓰므로 일부만 다시 그리면 언어가 섞인다 */
  const [epoch, setEpoch] = useState(0);

  const endSession = useCallback(() => {
    setUser(null);
    setStatus('anonymous');
    applyBuiltinLanguage();
    queryClient.clear();
  }, [queryClient]);

  useEffect(() => {
    let active = true;
    setSessionExpiredHandler(endSession);
    authApi
      .restoreSession()
      .then(async (restored) => {
        if (restored && active) await loadMessages();
        if (!active) return;
        setUser(restored);
        setStatus(restored ? 'authenticated' : 'anonymous');
      })
      .catch(() => {
        if (active) setStatus('anonymous');
      });
    return () => {
      active = false;
      setSessionExpiredHandler(null);
    };
  }, [endSession]);

  const login = useCallback(async (tenant: string, userName: string, password: string, language?: string) => {
    const loggedIn = await authApi.login(tenant, userName, password, language);
    await loadMessages();
    setUser(loggedIn);
    setStatus('authenticated');
  }, []);

  const logout = useCallback(async () => {
    try {
      await authApi.logout();
    } finally {
      endSession();
    }
  }, [endSession]);

  /** 사용자나 언어가 바뀐 뒤: 문구를 먼저 받고, 이전 언어·권한으로 받은 데이터를 비우고, 화면을 다시 그린다 */
  const restart = useCallback(
    async (next: authApi.AuthUser) => {
      await loadMessages();
      setUser(next);
      queryClient.clear();
      setEpoch((n) => n + 1);
    },
    [queryClient],
  );

  const impersonate = useCallback(async (userName: string) => restart(await authApi.impersonate(userName)), [restart]);

  const endImpersonation = useCallback(async () => restart(await authApi.endImpersonation()), [restart]);

  const changeLanguage = useCallback(async (language: string | null) => restart(await authApi.updateLanguage(language)), [restart]);

  const value = useMemo(
    () => ({ status, user, login, logout, impersonate, endImpersonation, changeLanguage }),
    [status, user, login, logout, impersonate, endImpersonation, changeLanguage],
  );
  return (
    <AuthContext.Provider value={value}>
      <Fragment key={epoch}>{children}</Fragment>
    </AuthContext.Provider>
  );
}

export function useAuth(): AuthState {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used within AuthProvider');
  return ctx;
}
