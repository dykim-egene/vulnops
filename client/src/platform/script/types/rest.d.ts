/**
 * Scripted REST operation 스크립트 전역 (P-10 §3.3). 서버 스크립트 전역(Record, gs, include)과 함께 로드된다.
 * 스크립트는 함수 본문으로 실행된다: `return`으로 조기 종료 가능.
 */

interface RestRequest {
  /** HTTP 메서드 (GET, POST, PUT, PATCH, DELETE) */
  readonly method: string;
  /** 요청 경로 (`/api/v1/x/{scope}/{api_id}` 이후) */
  readonly path: string;
  /** relative_path의 `{param}` 값 */
  readonly pathParams: { readonly [name: string]: string };
  /** 이름 → 값 배열 */
  readonly queryParams: { readonly [name: string]: string[] };
  /** 소문자 이름 → 값. authorization·cookie·proxy-authorization 제외 */
  readonly headers: { readonly [name: string]: string };
  /** JSON 본문 (없으면 null) */
  readonly body: unknown;
  /** 호출 사용자 */
  readonly user: { readonly sysId: string; readonly userName: string };
}

interface RestResponse {
  /** 200~599 (기본 200, 본문이 없으면 204) */
  setStatus(code: number): void;
  /** `X-*`, `Location`, `Cache-Control`만 허용 */
  setHeader(name: string, value: string): void;
  /** JSON 직렬화 가능한 값 → 응답 `{ result: value }` */
  setBody(value: unknown): void;
  /** 400~599 RFC 9457 오류 응답 */
  setError(status: number, detail: string): void;
}

declare const request: RestRequest;
declare const response: RestResponse;
