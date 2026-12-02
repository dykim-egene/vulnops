import { useEffect } from 'react';
import { t } from '../../shared/i18n';

/**
 * 저장하지 않은 변경이 있을 때 페이지 이탈 확인 (P-08 §6.1).
 * - 새로고침·탭 닫기: `beforeunload`
 * - 셸 안 이동: 내부 링크 클릭을 capture 단계에서 확인 (선언형 BrowserRouter라 `useBlocker`를 쓸 수 없음 — 결정 로그)
 */
export function useLeaveGuard(active: boolean) {
  useEffect(() => {
    if (!active) return;
    const onBeforeUnload = (e: BeforeUnloadEvent) => {
      e.preventDefault();
    };
    const onClick = (e: MouseEvent) => {
      if (e.defaultPrevented || e.button !== 0 || e.metaKey || e.ctrlKey || e.shiftKey || e.altKey) return;
      const target = e.target instanceof Element ? e.target.closest('a[href]') : null;
      if (!(target instanceof HTMLAnchorElement) || target.target === '_blank') return;
      if (!target.getAttribute('href')?.startsWith('/')) return;
      if (!window.confirm(t('form.leaveConfirm'))) {
        e.preventDefault();
        e.stopPropagation();
      }
    };
    window.addEventListener('beforeunload', onBeforeUnload);
    document.addEventListener('click', onClick, true);
    return () => {
      window.removeEventListener('beforeunload', onBeforeUnload);
      document.removeEventListener('click', onClick, true);
    };
  }, [active]);
}
