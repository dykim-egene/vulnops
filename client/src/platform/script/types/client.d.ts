// 클라이언트 스크립트 API (Monaco 자동완성 전용, docs/platform/client-script-api.md와 함께 갱신)
// Client Script·전역 UI Script. Web Worker 안에서 실행 — DOM·쿠키·네트워크 없음. 앱 타입 검사(tsconfig)에서는 제외된다.

type FormValue = string | number | boolean | null;

interface ClientForm {
  /** Table API 값과 같은 타입: 숫자 → number, boolean → boolean, 그 밖 → string, 값 없음 → null */
  getValue(field: string): FormValue;
  /** 표시값 (reference·choice 라벨, 날짜는 사용자 TZ) */
  getDisplayValue(field: string): string;
  /** UI Policy 재평가 + 그 필드 onChange (연쇄 깊이 5). 읽기전용(ACL·딕셔너리) 필드는 무시 */
  setValue(field: string, value: FormValue, displayValue?: string): void;
  clearValue(field: string): void;
  isNewRecord(): boolean;
  /** 새 레코드면 null */
  getSysId(): string | null;
  getTableName(): string;
  getViewName(): string;

  setVisible(field: string, visible: boolean): void;
  setMandatory(field: string, mandatory: boolean): void;
  setReadOnly(field: string, readOnly: boolean): void;
  isVisible(field: string): boolean;
  isMandatory(field: string): boolean;
  isReadOnly(field: string): boolean;
  getLabel(field: string): string;
  /** choice 선택지 조정 (화면만, 서버는 sys_choice 밖 값을 거부) */
  addOption(field: string, value: string, label: string): void;
  removeOption(field: string, value: string): void;
  clearOptions(field: string): void;

  /** 최대 1000자 일반 텍스트 */
  showFieldMsg(field: string, message: string, type?: 'info' | 'warning' | 'error'): void;
  hideFieldMsg(field: string): void;
  addInfoMessage(message: string): void;
  addErrorMessage(message: string): void;
  clearMessages(): void;

  getUser(): { sys_id: string; user_name: string; name: string };
  /** 화면 UX용 — 권한 판단은 서버 ACL. admin은 항상 true */
  hasRole(role: string): boolean;
  /**
   * client_callable Script Include 호출 (사용자 권한·execute ACL). 폼당 동시 4건·분당 60건.
   * 실패 시 reject({ status, code, message })
   */
  callInclude(apiName: string, method: string, params?: { [key: string]: unknown }): Promise<unknown>;
}

declare const form: ClientForm;

/**
 * 사용자 언어 문구 (Client Script 전용, 전역 UI Script에는 없음). 키를 이 스크립트의 Messages 필드에 한 줄에 하나씩 적어야 한다.
 * 없으면 key를 그대로 돌려준다. args는 배열 또는 값 하나이며 {0}, {1} 자리에 들어간다
 */
declare function getMessage(key: string, args?: FormValue | FormValue[]): string;

/** type=onLoad */
declare function onLoad(): void;
/** type=onChange */
declare function onChange(oldValue: FormValue, newValue: FormValue, isLoading: boolean): void;
/** type=onSubmit: false(또는 Promise<false>)면 저장 중단 */
declare function onSubmit(action: 'insert' | 'update'): boolean | Promise<boolean>;
