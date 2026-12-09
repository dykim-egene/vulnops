/**
 * 이벤트 스크립트 액션 전역 (P-12 §A.7). 서버 스크립트 전역(Record, gs, include)과 함께 로드된다.
 * `current`는 대상 레코드의 최신 값이며, 레코드 없이 발생했거나 삭제됐으면 null이다.
 */
declare const event: {
  readonly name: string;
  /** 대상 레코드의 테이블 */
  readonly table: string | null;
  /** 대상 레코드의 sys_id */
  readonly document: string | null;
  readonly parm1: string | null;
  readonly parm2: string | null;
};
