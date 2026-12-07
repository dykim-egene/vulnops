import { describe, expect, it } from 'vitest';
import { koMessages } from '../../test/langKo';
import { BUILTIN_MESSAGES } from './builtin';
import { en } from './en';

const placeholders = (s: string) => [...s.matchAll(/\{(\w+)\}/g)].map((m) => m[1]).sort();

describe('lang-ko 언어팩', () => {
  it('en 원문의 모든 키를 번역한다', () => {
    expect(Object.keys(en).filter((k) => !koMessages[k])).toEqual([]);
  });

  it('자리표시자가 원문과 같다', () => {
    const different = Object.entries(en).filter(
      ([k, text]) => placeholders(text).join() !== placeholders(koMessages[k] ?? '').join(),
    );
    expect(different.map(([k]) => k)).toEqual([]);
  });

  it('원문에는 한글이 없다', () => {
    expect(Object.entries(en).filter(([, text]) => /[가-힣]/.test(text))).toEqual([]);
  });

  it('화면에 내장한 로그인 문구는 언어팩과 같고 로그인 화면의 모든 키가 있다', () => {
    const builtin = BUILTIN_MESSAGES.ko ?? {};
    for (const [k, text] of Object.entries(builtin)) expect(text, k).toBe(koMessages[k]);
    expect(Object.keys(en).filter((k) => k.startsWith('login.') && !(k in builtin))).toEqual([]);
  });
});
