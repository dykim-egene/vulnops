import { keepPreviousData, useQuery } from '@tanstack/react-query';
import { useEffect, type CSSProperties } from 'react';
import { DEFAULT_BRANDING, fetchBranding, type Branding } from '../../api/branding';
import { useI18n } from '../../shared/i18n';

const HEX_COLOR = /^#[0-9a-fA-F]{6}$/;

/** 서버가 저장할 때 검사하지만, 화면에서도 형식이 맞는 색만 CSS에 넣는다 (P-15 §A.6). */
export function safeColor(value: string | null | undefined): string | null {
  return value && HEX_COLOR.test(value) ? value : null;
}

/**
 * 고객 주소의 활성 브랜딩 (P-15 §A.4). 실패·지연(1초)이면 기본값을 돌려준다: 로그인을 막지 않는다 (§A.3).
 * 언어를 바꾸면 새로 받는 동안 이전 값을 그대로 쓴다 (깜빡임 방지).
 * @returns `pending`은 처음 받는 중일 때만 true
 */
export function useBranding(lang: string): { branding: Branding; pending: boolean } {
  const query = useQuery({ queryKey: ['branding', lang], queryFn: () => fetchBranding(lang), retry: false, staleTime: 60_000, placeholderData: keepPreviousData });
  return { branding: query.data ?? DEFAULT_BRANDING, pending: query.isPending };
}

/**
 * 브랜딩 색을 CSS 변수로 (화면 루트의 `style`에 넣는다). 형식이 틀린 색은 넣지 않아 기본 테마 색을 쓴다.
 * 배경 모양은 CSS 클래스가 이 변수로 그린다: 스타일 문자열을 조립하지 않는다.
 */
export function brandingVars(branding: Branding): CSSProperties {
  const vars: Record<string, string> = {};
  const accent = safeColor(branding.accent_color);
  const background = safeColor(branding.background_color);
  if (accent) vars['--color-accent'] = accent;
  if (background) vars['--brand-bg'] = background;
  return vars as CSSProperties;
}

/** 로그인 후 앱 셸의 브랜딩: 같은 공개 API를 사용자 언어로 받는다 (P-15 §A.3). */
export function useShellBranding(): Branding {
  const { language } = useI18n();
  return useBranding(language).branding;
}

/**
 * 로그인 후 앱 셸에 강조색을 적용한다 (P-15 §A.3 Q3). 팝업이 셸 밖에 그려져도 같은 색이 되도록 문서 루트에 넣는다.
 * 약한 강조색은 `theme.css`의 `[data-branded]` 규칙이 강조색에서 만든다.
 */
export function useShellAccent(): void {
  const accent = safeColor(useShellBranding().accent_color);
  useEffect(() => {
    if (!accent) return;
    const root = document.documentElement;
    root.style.setProperty('--color-accent', accent);
    root.dataset.branded = '';
    return () => {
      root.style.removeProperty('--color-accent');
      delete root.dataset.branded;
    };
  }, [accent]);
}
