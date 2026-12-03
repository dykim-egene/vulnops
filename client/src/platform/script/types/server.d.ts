// 서버 스크립트 API (Monaco 자동완성 전용, docs/platform/server-script-api.md와 함께 갱신)
// BR·Script Include·ACL script·백그라운드 스크립트. 앱 타입 검사(tsconfig)에서는 제외된다.

type RecordValue = string | number | boolean | null;

declare class Record {
  constructor(table: string);
  /** 없거나 ACL 거부면 null */
  static get(table: string, sysId: string): Record | null;
  addQuery(field: string, value: RecordValue | RecordValue[]): void;
  addQuery(field: string, operator: string, value: RecordValue | RecordValue[]): void;
  /** 바로 앞 조건과 OR */
  addOrCondition(field: string, value: RecordValue | RecordValue[]): void;
  addOrCondition(field: string, operator: string, value: RecordValue | RecordValue[]): void;
  addEncodedQuery(query: string): void;
  orderBy(field: string): void;
  orderByDesc(field: string): void;
  /** 기본·상한 1000 */
  setLimit(limit: number): void;
  setOffset(offset: number): void;
  query(): void;
  next(): boolean;
  hasNext(): boolean;
  getRowCount(): number;
  /** 없거나 ACL 거부면 false */
  get(sysId: string): boolean;
  /** 숫자 → number, boolean → boolean, 그 밖 → string, 값 없음 → null */
  getValue(field: string): RecordValue;
  /** 표준 컬럼(sys_*)은 거부 */
  setValue(field: string, value: RecordValue | Record): void;
  getDisplayValue(field: string): string | null;
  /** 참조 레코드 (없거나 ACL 거부면 null) */
  getRef(field: string): Record | null;
  getUniqueValue(): string | null;
  getTableName(): string;
  getEncodedQuery(): string;
  /** sys_id */
  insert(): string | null;
  /** 읽은 뒤 바뀌었으면 409 충돌 */
  update(): string | null;
  deleteRecord(): boolean;
  isNewRecord(): boolean;
  isValidRecord(): boolean;
  changes(field?: string): boolean;
  changesTo(field: string, value: RecordValue): boolean;
  /** before BR의 current 전용 → 409 RECORD_ABORTED */
  setAbortAction(abort: boolean): void;
}

declare const gs: {
  info(...args: unknown[]): void;
  warn(...args: unknown[]): void;
  error(...args: unknown[]): void;
  debug(...args: unknown[]): void;
  getUserID(): string;
  getUserName(): string;
  hasRole(role: string): boolean;
  getProperty(name: string, defaultValue?: string): string | null;
  /** 현재 UTC ISO-8601 (초 단위) */
  nowDateTime(): string;
  /** abort 시 응답 메시지 */
  addErrorMessage(message: string): void;
};

/** Script Include 사용: 같은 스코프는 이름, 다른 스코프는 `scope.Name` */
declare function include<T = unknown>(name: string): T;

/** BR·ACL script의 대상 레코드 */
declare const current: Record;
/** BR update/delete의 변경 전 */
declare const previous: Record | null;
/** BR: insert / update / delete / query / display */
declare const action: 'insert' | 'update' | 'delete' | 'query' | 'display';
/** display BR → 폼 전달 값 */
declare const g_scratchpad: { [key: string]: unknown };
/** ACL script 결과 (또는 return) */
declare let answer: boolean | undefined;
