import { publicFetch } from './http';

export type BrandingBackground = 'plain' | 'color' | 'gradient';
export type BrandingLayout = 'center' | 'split_left' | 'split_right';

/** 고객 주소의 활성 브랜딩 (P-15 §A.4). 브랜딩이 없으면 모든 문구·색이 null인 기본값이다. */
export interface Branding {
  title: string | null;
  message: string | null;
  footer: string | null;
  accent_color: string | null;
  background: BrandingBackground;
  background_color: string | null;
  layout: BrandingLayout;
}

export const DEFAULT_BRANDING: Branding = {
  title: null,
  message: null,
  footer: null,
  accent_color: null,
  background: 'plain',
  background_color: null,
  layout: 'center',
};

/** 이보다 늦으면 기본 모양으로 로그인 폼을 보여 준다 (P-15 §A.3). */
export const BRANDING_TIMEOUT_MS = 1000;

/** @param lang 문구 언어. 활성 언어가 아니면 서버가 테넌트 기본 언어로 바꾼다 */
export async function fetchBranding(lang: string): Promise<Branding> {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), BRANDING_TIMEOUT_MS);
  try {
    return await publicFetch<Branding>(`/api/v1/public/branding?lang=${encodeURIComponent(lang)}`, { signal: controller.signal });
  } finally {
    clearTimeout(timer);
  }
}
