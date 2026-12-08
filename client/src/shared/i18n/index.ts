import { useSyncExternalStore } from 'react';
import { BUILTIN_MESSAGES } from './builtin';
import { en } from './en';

export type MessageKey = keyof typeof en;
type Params = Record<string, string | number>;

export interface Language {
  id: string;
  native_name: string;
}

interface I18nState {
  /** 화면에 적용된 언어 */
  language: string;
  /** 이 테넌트에서 고를 수 있는 언어 (로그인 전에는 빈 목록) */
  languages: readonly Language[];
  /** 영어 원문을 덮어쓰는 문구. 없는 키는 `en.ts` */
  messages: Readonly<Record<string, string | undefined>>;
}

const BASE = 'en';
let state: I18nState = { language: BASE, languages: [], messages: {} };
const listeners = new Set<() => void>();

function update(next: I18nState) {
  state = next;
  document.documentElement.lang = next.language;
  listeners.forEach((l) => l());
}

/** 내장 언어 중 브라우저 언어와 맞는 것, 없으면 영어 */
function browserLanguage(): string {
  return navigator.languages.map((l) => l.split('-')[0]?.toLowerCase() ?? '').find((l) => Object.hasOwn(BUILTIN_MESSAGES, l)) ?? BASE;
}

/** 로그인 전 화면: 내장 문구 사용. 언어를 주지 않으면 브라우저 언어 */
export function applyBuiltinLanguage(language: string = browserLanguage()): void {
  update({ language, languages: [], messages: BUILTIN_MESSAGES[language] ?? {} });
}

/** 로그인 후: 서버가 준 사용자 언어 문구 (`GET /api/v1/i18n/messages`) */
export function applyMessages(next: { language: string; languages: Language[]; messages: Record<string, string> }): void {
  update(next);
}

/** 문구를 받지 못했을 때: 영어 원문. 고를 수 있는 언어 목록은 유지한다 */
export function applyEnglish(): void {
  update({ language: BASE, languages: state.languages, messages: {} });
}

/**
 * 언어가 바뀌면 다시 그린다. 로그인한 화면은 AuthProvider가 통째로 다시 그리므로
 * 언어 자체를 쓰는 컴포넌트에서만 필요하다.
 */
export function useI18n(): I18nState {
  return useSyncExternalStore(
    (listener) => {
      listeners.add(listener);
      return () => listeners.delete(listener);
    },
    () => state,
  );
}

/** 화면에 적용된 언어 (날짜의 월·요일 이름 등, 렌더링 시점에 부른다) */
export const currentLanguage = (): string => state.language;

/** 메시지 키를 현재 언어 문구로 바꾼다. 번역이 없으면 영어 원문. 렌더링·이벤트 시점에 부른다 (모듈 상수로 두지 않는다). */
export function t(key: MessageKey, params?: Params): string {
  const message = state.messages[key] ?? en[key];
  if (!params) return message;
  return message.replace(/\{(\w+)\}/g, (match, name: string) => {
    const value = params[name];
    return value === undefined ? match : String(value);
  });
}

applyBuiltinLanguage();
