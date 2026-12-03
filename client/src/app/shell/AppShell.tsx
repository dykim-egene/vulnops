import { useEffect } from 'react';
import { Outlet } from 'react-router';
import { t } from '../../shared/i18n';
import { useAuth } from '../auth/AuthProvider';
import styles from './AppShell.module.css';
import { Navigator } from './Navigator';
import { ShellProvider, useShell } from './ShellContext';
import { TopBar } from './TopBar';

export const MAIN_CONTENT_ID = 'main-content';

function ShellLayout() {
  const { mode, navOpen, closeOverlay, navToggleRef } = useShell();
  const overlayOpen = mode === 'overlay' && navOpen;

  // 오버레이 내비게이터: Esc로 닫고 토글 버튼으로 포커스를 돌려준다.
  useEffect(() => {
    if (!overlayOpen) return;
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      closeOverlay();
      navToggleRef.current?.focus();
    };
    document.addEventListener('keydown', onKeyDown);
    return () => document.removeEventListener('keydown', onKeyDown);
  }, [overlayOpen, closeOverlay, navToggleRef]);

  return (
    <div className={styles.shell}>
      <a href={`#${MAIN_CONTENT_ID}`} className={styles.skipLink}>
        {t('shell.skipToContent')}
      </a>
      <TopBar />
      <div className={styles.body}>
        {navOpen && <Navigator />}
        {overlayOpen && <div className={styles.backdrop} data-testid="navigator-backdrop" onClick={closeOverlay} />}
        <main id={MAIN_CONTENT_ID} tabIndex={-1} className={styles.main}>
          <Outlet />
        </main>
      </div>
    </div>
  );
}

/** 앱 셸: 상단 고정바 + 좌측 내비게이터 + 메인 콘텐츠 (P-09 §2). */
export function AppShell() {
  // 가장 시작·종료로 사용자가 바뀌면 셸 상태(즐겨찾기·히스토리)를 새로 만들어 그 사용자 것으로 다시 읽는다
  const userId = useAuth().user?.sys_id ?? '';
  return (
    <ShellProvider key={userId}>
      <ShellLayout />
    </ShellProvider>
  );
}
