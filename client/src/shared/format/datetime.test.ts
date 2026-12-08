import { beforeEach, describe, expect, it } from 'vitest';
import { applyBuiltinLanguage } from '../i18n';
import {
  DATE_FORMATS,
  DEFAULT_DATE_SETTINGS,
  formatDate,
  formatDateTime,
  formatDateValue,
  formatQueryValue,
  isServerDateTime,
  isValidTimeZone,
  parseDate,
  parseDateTime,
  queryToIso,
  TIME_FORMATS,
  weekdayNames,
  withDatePart,
  type DateSettings,
} from './datetime';

const on = (timeZone: string, rest: Partial<DateSettings> = {}): DateSettings => ({ ...DEFAULT_DATE_SETTINGS, timeZone, ...rest });
const UTC = on('UTC');
const SEOUL = on('Asia/Seoul');

beforeEach(() => applyBuiltinLanguage('en'));

describe('datetime', () => {
  it('UTC를 사용자 TZ로 표시하고 다시 UTC로 저장한다', () => {
    expect(formatDateTime('2026-12-01T15:30:00Z', SEOUL)).toBe('2026-12-02 00:30:00');
    expect(parseDateTime('2026-12-02 00:30:00', SEOUL)).toBe('2026-12-01T15:30:00Z');
    expect(parseDateTime('2026-12-02 00:30', UTC)).toBe('2026-12-02T00:30:00Z');
  });

  it('서머타임 TZ도 왕복이 맞는다', () => {
    const ny = on('America/New_York');
    const iso = parseDateTime('2026-07-01 09:00:00', ny);
    expect(iso).toBe('2026-07-01T13:00:00Z');
    expect(formatDateTime(iso, ny)).toBe('2026-07-01 09:00:00');
  });

  it('형식이 틀리면 null', () => {
    expect(parseDateTime('2026-02-30 10:00', UTC)).toBeNull();
    expect(parseDateTime('어제', UTC)).toBeNull();
    expect(parseDateTime('2026-12-03 09:00:75', UTC)).toBeNull();
    expect(parseDateTime('2026-12-03 09:00:59', UTC)).toBe('2026-12-03T09:00:59Z');
    expect(parseDate('2026-12-02', UTC)).toBe('2026-12-02');
    expect(parseDate('2026-13-01', UTC)).toBeNull();
    expect(isValidTimeZone('Asia/Seoul')).toBe(true);
    expect(isValidTimeZone('Mars/Base')).toBe(false);
  });

  it.each(['en', 'ko'])('모든 형식의 표시값을 다시 읽으면 같은 값이다 (%s)', (language) => {
    applyBuiltinLanguage(language);
    for (const dateFormat of DATE_FORMATS) {
      for (const timeFormat of TIME_FORMATS) {
        const s = on('Asia/Seoul', { dateFormat, timeFormat });
        // 자정·정오·오후, 1월과 11월(한국어 이름이 겹침)
        for (const iso of ['2026-01-04T15:00:00Z', '2026-11-05T03:00:00Z', '2026-12-31T06:05:00Z']) {
          expect(parseDateTime(formatDateTime(iso, s), s), `${dateFormat} ${timeFormat}`).toBe(iso);
        }
        expect(parseDate(formatDate('2026-11-05', s), s)).toBe('2026-11-05');
      }
    }
  });

  it('월 이름과 오전·오후는 화면 언어를 따른다', () => {
    const s = on('UTC', { dateFormat: 'dd MMM yyyy', timeFormat: 'hh:mm a' });
    expect(formatDateTime('2026-12-08T15:05:09Z', s)).toBe('08 Dec 2026 03:05 PM');
    applyBuiltinLanguage('ko');
    expect(formatDateTime('2026-12-08T15:05:09Z', s)).toBe('08 12월 2026 03:05 오후');
  });

  it('일·월 순서는 형식을 따르고 ISO 입력은 어느 형식에서나 받는다', () => {
    expect(parseDate('03/04/2026', on('UTC', { dateFormat: 'dd/MM/yyyy' }))).toBe('2026-04-03');
    expect(parseDate('03/04/2026', on('UTC', { dateFormat: 'MM/dd/yyyy' }))).toBe('2026-03-04');
    expect(parseDate('2026-04-03', on('UTC', { dateFormat: 'dd/MM/yyyy' }))).toBe('2026-04-03');
    expect(parseDateTime('03/04/2026 13:00 PM', on('UTC', { dateFormat: 'dd/MM/yyyy', timeFormat: 'hh:mm a' }))).toBeNull();
  });

  it('서버 값은 Z·오프셋이 붙은 ISO만 (T로 입력 중인 값은 사용자 TZ로 해석)', () => {
    expect(isServerDateTime('2026-12-02T00:30:00Z')).toBe(true);
    expect(isServerDateTime('2026-12-02T09:30:00+09:00')).toBe(true);
    expect(isServerDateTime('2026-01-01T10:00')).toBe(false);
    expect(parseDateTime('2026-01-01T10:00', SEOUL)).toBe('2026-01-01T01:00:00Z');
    expect(formatDateValue('datetime', '입력 중', SEOUL)).toBe('입력 중');
  });

  it('달력에서 날짜를 바꾸면 사용자 TZ 기준 시각을 유지한다', () => {
    // 서울 12-02 00:30:15 → 12-10 00:30:15
    expect(withDatePart('datetime', '2026-12-01T15:30:15Z', '2026-12-10', on('Asia/Seoul', { timeFormat: 'HH:mm' }))).toBe('2026-12-09T15:30:15Z');
    expect(withDatePart('datetime', '', '2026-12-10', SEOUL)).toBe('2026-12-09T15:00:00Z');
    expect(withDatePart('date', '', '2026-12-10', SEOUL)).toBe('2026-12-10');
  });

  it('필터 값: ISO와 예전 형식을 모두 표시하고 동적 값은 그대로', () => {
    expect(formatQueryValue('datetime', '2026-12-02T00:00:00Z', SEOUL)).toBe('2026-12-02 09:00:00');
    expect(queryToIso('2026-12-02 00:00:00')).toBe('2026-12-02T00:00:00Z');
    expect(formatQueryValue('datetime', '2026-12-02 00:00:00', SEOUL)).toBe('2026-12-02 09:00:00');
    expect(formatQueryValue('datetime', 'javascript:gs.now()', SEOUL)).toBe('javascript:gs.now()');
  });

  it('요일은 시작 요일부터', () => {
    expect(weekdayNames('monday').map((d) => d.long)[0]).toBe('Monday');
    expect(weekdayNames('sunday').map((d) => d.long)[0]).toBe('Sunday');
  });
});
