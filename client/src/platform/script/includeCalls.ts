import { t } from '../../shared/i18n';
import { MAX_MESSAGE, MAX_VALUE, type IncludeError } from './workerProtocol';

/**
 * 샌드박스(Client Script Worker, UI 페이지 프레임)가 요청한 `callInclude` 검사와 호출 제한 (P-08 §8.4, P-20 §5).
 * 권한은 서버가 execute ACL로 판단한다.
 */

export interface IncludeLimits {
  includeConcurrent: number;
  includePerMinute: number;
}

export const INCLUDE_LIMITS: IncludeLimits = { includeConcurrent: 4, includePerMinute: 60 };

export type CallInclude = (apiName: string, method: string, params: unknown) => Promise<unknown>;
export type IncludeOutcome = { ok: true; result: unknown } | { ok: false; error: IncludeError };

export interface IncludeRequest {
  call_id: number;
  api_name: string;
  method: string;
  params?: unknown;
}

const API_NAME = /^[A-Za-z0-9_]{1,100}(\.[A-Za-z0-9_]{1,100})?$/;
const METHOD = /^[A-Za-z][A-Za-z0-9_]{0,99}$/;

export const isObject = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null && !Array.isArray(v);

export function jsonSize(v: unknown): number {
  try {
    return JSON.stringify(v ?? null).length;
  } catch {
    return Number.POSITIVE_INFINITY;
  }
}

/** 호출 요청의 형식 검사 (이름·길이) */
export function isIncludeRequest(data: Record<string, unknown>): boolean {
  return (
    Number.isSafeInteger(data.call_id) &&
    typeof data.api_name === 'string' &&
    API_NAME.test(data.api_name) &&
    typeof data.method === 'string' &&
    METHOD.test(data.method) &&
    jsonSize(data.params) <= MAX_VALUE
  );
}

/** 동시 호출과 분당 호출 수를 제한한다. 넘으면 서버를 부르지 않고 429 */
export class IncludeCalls {
  private inFlight = 0;
  private times: number[] = [];
  private readonly call: CallInclude;
  private readonly limits: IncludeLimits;

  constructor(call: CallInclude, limits: IncludeLimits = INCLUDE_LIMITS) {
    this.call = call;
    this.limits = limits;
  }

  async run(apiName: string, method: string, params: unknown): Promise<IncludeOutcome> {
    const now = Date.now();
    this.times = this.times.filter((at) => now - at < 60_000);
    if (this.inFlight >= this.limits.includeConcurrent || this.times.length >= this.limits.includePerMinute) {
      return { ok: false, error: { status: 429, code: 'TOO_MANY_CALLS', message: t('form.scriptTooManyCalls') } };
    }
    this.inFlight++;
    this.times.push(now);
    try {
      const result = await this.call(apiName, method, params);
      return { ok: true, result: jsonSize(result) <= MAX_VALUE ? result : null };
    } catch (e) {
      return { ok: false, error: includeError(e) };
    } finally {
      this.inFlight--;
    }
  }
}

function includeError(e: unknown): IncludeError {
  if (isObject(e) && typeof e.status === 'number') {
    return {
      status: e.status,
      code: typeof e.code === 'string' ? e.code : 'ERROR',
      message: typeof e.message === 'string' ? e.message.slice(0, MAX_MESSAGE) : '',
    };
  }
  return { status: 0, code: 'ERROR', message: e instanceof Error ? e.message.slice(0, MAX_MESSAGE) : 'error' };
}
