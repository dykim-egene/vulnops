import { describe, expect, it } from 'vitest';
import {
  formatDateTime,
  isServerDateTime,
  isValidDate,
  isValidTimeZone,
  localDateTimeToQuery,
  parseDateTime,
  queryDateTimeToLocal,
} from './datetime';

describe('datetime', () => {
  it('UTC를 사용자 TZ로 표시하고 다시 UTC로 저장한다', () => {
    expect(formatDateTime('2026-12-01T15:30:00Z', 'Asia/Seoul')).toBe('2026-12-02 00:30:00');
    expect(parseDateTime('2026-12-02 00:30:00', 'Asia/Seoul')).toBe('2026-12-01T15:30:00Z');
    expect(parseDateTime('2026-12-02 00:30', 'UTC')).toBe('2026-12-02T00:30:00Z');
  });

  it('서머타임 TZ도 왕복이 맞는다', () => {
    const iso = parseDateTime('2026-07-01 09:00:00', 'America/New_York');
    expect(iso).toBe('2026-07-01T13:00:00Z');
    expect(formatDateTime(iso, 'America/New_York')).toBe('2026-07-01 09:00:00');
  });

  it('형식이 틀리면 null·false', () => {
    expect(parseDateTime('2026-02-30 10:00', 'UTC')).toBeNull();
    expect(parseDateTime('어제', 'UTC')).toBeNull();
    expect(parseDateTime('2026-12-03 09:00:75', 'UTC')).toBeNull();
    expect(parseDateTime('2026-12-03 09:00:59', 'UTC')).toBe('2026-12-03T09:00:59Z');
    expect(isValidDate('2026-12-02')).toBe(true);
    expect(isValidDate('2026-13-01')).toBe(false);
    expect(isValidTimeZone('Asia/Seoul')).toBe(true);
    expect(isValidTimeZone('Mars/Base')).toBe(false);
  });

  it('서버 값은 Z·오프셋이 붙은 ISO만 (T로 입력 중인 값은 사용자 TZ로 해석)', () => {
    expect(isServerDateTime('2026-12-02T00:30:00Z')).toBe(true);
    expect(isServerDateTime('2026-12-02T09:30:00+09:00')).toBe(true);
    expect(isServerDateTime('2026-01-01T10:00')).toBe(false);
    expect(parseDateTime('2026-01-01T10:00', 'Asia/Seoul')).toBe('2026-01-01T01:00:00Z');
  });

  it('필터 값: 사용자 TZ 입력 ↔ UTC 조건 값', () => {
    expect(localDateTimeToQuery('2026-12-02 09:00:00', 'Asia/Seoul')).toBe('2026-12-02 00:00:00');
    expect(localDateTimeToQuery('2026-12', 'Asia/Seoul')).toBeNull();
    expect(queryDateTimeToLocal('2026-12-02 00:00:00', 'Asia/Seoul')).toBe('2026-12-02 09:00:00');
    expect(queryDateTimeToLocal('javascript:gs.now()', 'Asia/Seoul')).toBe('javascript:gs.now()');
  });
});
