export type HealthStatus = 'UP' | 'DOWN' | 'OUT_OF_SERVICE' | 'UNKNOWN';

export interface Health {
  status: HealthStatus;
}

/** 서버 health 조회. 인증이 필요 없는 공개 엔드포인트. (axios 인스턴스는 M2 인증 도입 시 추가) */
export async function fetchHealth(signal?: AbortSignal): Promise<Health> {
  const res = await fetch('/actuator/health', { signal, headers: { Accept: 'application/json' } });
  if (!res.ok && res.status !== 503) {
    throw new Error(`health request failed: ${res.status}`);
  }
  return (await res.json()) as Health;
}
