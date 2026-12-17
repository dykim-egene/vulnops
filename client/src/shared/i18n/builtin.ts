import type { MessageKey } from './index';

/** 로그인 전에는 테넌트를 모르므로 언어 목록과 로그인·공개 페이지 문구를 화면에 내장한다 (P-19 §2.1) */
export const BUILTIN_LANGUAGES = [
  { id: 'en', native_name: 'English' },
  { id: 'ko', native_name: '한국어' },
] as const;

/** 영어는 `en.ts` 원문을 쓴다. 한국어 문구는 `lang-ko`와 같아야 한다 (langKo.test.ts) */
export const BUILTIN_MESSAGES: Record<string, Partial<Record<MessageKey, string>>> = {
  en: {},
  ko: {
    'auth.loading': '세션을 확인하는 중…',
    'login.title': '로그인',
    'login.tenant': '테넌트',
    'login.userName': '사용자 ID',
    'login.password': '비밀번호',
    'login.language': '언어',
    'login.submit': '로그인',
    'login.submitting': '로그인 중…',
    'login.invalid': '로그인 정보가 올바르지 않습니다.',
    'login.tooMany': '로그인 시도가 너무 많습니다. 잠시 후 다시 시도하세요.',
    'login.unavailable': '서버에 연결할 수 없습니다. 서버가 실행 중인지 확인한 뒤 다시 시도하세요.',
    'login.error': '로그인 중 오류가 발생했습니다. 잠시 후 다시 시도하세요.',
    'login.unknownHost': '이 주소로는 로그인할 수 없습니다. 주소를 확인하세요.',
    'login.retry': '다시 시도',
    // 로그인 없이 보는 공개 페이지 (P-20)
    'page.loading': '불러오는 중…',
    'uiPage.loadFailed': '페이지를 불러오지 못했습니다. 다시 시도하세요',
    'uiPage.tooMany': '요청이 너무 많습니다. 잠시 후 다시 시도하세요',
    'uiPage.retry': '다시 시도',
    'uiPage.left': '이 페이지가 다른 문서를 열려고 해서 닫았습니다. 다시 열려면 새로 고침하세요',
    'uiPage.externalLink': '이 페이지가 다른 사이트로 연결합니다. 새 탭에서 열까요?',
    'uiPage.externalOpen': '열기',
    'uiPage.externalCancel': '취소',
  },
};
