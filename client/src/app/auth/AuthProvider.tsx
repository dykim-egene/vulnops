import { useQueryClient } from '@tanstack/react-query';
import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import * as authApi from '../../api/auth';
import { setSessionExpiredHandler } from '../../api/http';

export type AuthStatus = 'loading' | 'authenticated' | 'anonymous';

interface AuthState {
  status: AuthStatus;
  user: authApi.AuthUser | null;
  login: (tenant: string, userName: string, password: string) => Promise<void>;
  logout: () => Promise<void>;
  /** admin이 다른 사용자로 가장 (P-04 §8.3). 서버 데이터 캐시를 비워 대상 권한으로 다시 읽는다. */
  impersonate: (userName: string) => Promise<void>;
  endImpersonation: () => Promise<void>;
}

const AuthContext = createContext<AuthState | null>(null);

/** 로그인 상태 (P-04 §6). 시작 시 refresh 쿠키로 세션을 복구하고, 세션이 끝나면 캐시된 서버 데이터를 비운다. */
export function AuthProvider({ children }: { children: ReactNode }) {
  const queryClient = useQueryClient();
  const [status, setStatus] = useState<AuthStatus>('loading');
  const [user, setUser] = useState<authApi.AuthUser | null>(null);

  const endSession = useCallback(() => {
    setUser(null);
    setStatus('anonymous');
    queryClient.clear();
  }, [queryClient]);

  useEffect(() => {
    let active = true;
    setSessionExpiredHandler(endSession);
    authApi
      .restoreSession()
      .then((restored) => {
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

  const login = useCallback(async (tenant: string, userName: string, password: string) => {
    const loggedIn = await authApi.login(tenant, userName, password);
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

  const impersonate = useCallback(
    async (userName: string) => {
      setUser(await authApi.impersonate(userName));
      queryClient.clear();
    },
    [queryClient],
  );

  const endImpersonation = useCallback(async () => {
    setUser(await authApi.endImpersonation());
    queryClient.clear();
  }, [queryClient]);

  const value = useMemo(
    () => ({ status, user, login, logout, impersonate, endImpersonation }),
    [status, user, login, logout, impersonate, endImpersonation],
  );
  return <AuthContext.Provider value={value}>{children}</AuthContext.Provider>;
}

export function useAuth(): AuthState {
  const ctx = useContext(AuthContext);
  if (!ctx) throw new Error('useAuth must be used within AuthProvider');
  return ctx;
}
