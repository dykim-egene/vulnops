/**
 * Client Script Worker ↔ 메인 스레드 메시지 형식 (P-08 §8, `docs/platform/client-script-api.md`).
 * 메인 → Worker 메시지는 메인이 만들므로 신뢰한다. Worker → 메인 메시지는 `workerBridge.validateWorkerMessage`로 검사한다.
 */

/** Table API 값과 같은 타입 (객체는 JSON 필드만, Worker에는 문자열로 넘긴다) */
export type ScriptValue = string | number | boolean | null;

export interface FieldSnapshot {
  value: ScriptValue;
  display: string;
  label: string;
  visible: boolean;
  mandatory: boolean;
  readOnly: boolean;
}

export interface ScriptSource {
  sys_id: string;
  name: string;
  type: 'onLoad' | 'onChange' | 'onSubmit';
  field: string | null;
  script: string;
  /** `getMessage()` 문구. 스크립트마다 스코프가 달라 따로 둔다 */
  messages: Record<string, string>;
}

export interface UiScriptSource {
  sys_id: string;
  name: string;
  script: string;
}

export interface ScriptUser {
  sys_id: string;
  user_name: string;
  name: string;
  roles: string[];
}

export interface RecordInfo {
  table: string;
  sys_id: string | null;
  view: string;
  is_new: boolean;
}

export type RunEvent = 'load' | 'change' | 'submit';

export type MainToWorker =
  | {
      type: 'init';
      scripts: ScriptSource[];
      ui_scripts: UiScriptSource[];
      state: Record<string, FieldSnapshot>;
      user: ScriptUser;
      record: RecordInfo;
    }
  | {
      type: 'run';
      id: number;
      script_sys_id: string;
      event: RunEvent;
      field?: string;
      old?: ScriptValue;
      new?: ScriptValue;
      is_loading?: boolean;
      action?: 'insert' | 'update';
    }
  | { type: 'sync'; fields: Record<string, FieldSnapshot> }
  | { type: 'include_result'; call_id: number; ok: true; result: unknown }
  | { type: 'include_result'; call_id: number; ok: false; error: IncludeError };

export interface IncludeError {
  status: number;
  code: string;
  message: string;
}

/** `form` 명령 (허용 목록) */
export const COMMAND_OPS = [
  'setValue',
  'setVisible',
  'setMandatory',
  'setReadOnly',
  'addOption',
  'removeOption',
  'clearOptions',
  'showFieldMsg',
  'hideFieldMsg',
  'addInfoMessage',
  'addErrorMessage',
  'clearMessages',
  'log',
] as const;

export type CommandOp = (typeof COMMAND_OPS)[number];

export type FieldMessageType = 'info' | 'warning' | 'error';
export type LogLevel = 'log' | 'info' | 'warn' | 'error';

/** 검증을 통과한 명령 */
export type Command =
  | { op: 'setValue'; field: string; value: ScriptValue; display?: string }
  | { op: 'setVisible' | 'setMandatory' | 'setReadOnly'; field: string; flag: boolean }
  | { op: 'addOption'; field: string; value: string; label: string }
  | { op: 'removeOption'; field: string; value: string }
  | { op: 'clearOptions'; field: string }
  | { op: 'showFieldMsg'; field: string; message: string; messageType: FieldMessageType }
  | { op: 'hideFieldMsg'; field: string }
  | { op: 'addInfoMessage' | 'addErrorMessage'; message: string }
  | { op: 'clearMessages' }
  | { op: 'log'; level: LogLevel; script: string; message: string };

/** Worker → 메인 (검증 전 원문 형태) */
export type WorkerToMain =
  | { type: 'ready' }
  | { type: 'cmd'; op: CommandOp; args: unknown[] }
  | { type: 'include'; call_id: number; api_name: string; method: string; params: unknown }
  | { type: 'done'; id: number; result?: boolean }
  | { type: 'error'; id?: number; script_sys_id: string; message: string; line?: number; column?: number };

/** 메시지 문자열 최대 길이 (P-08 §8.2) */
export const MAX_MESSAGE = 1000;
/** 값·include 인자 최대 크기 (JSON 직렬화 기준) */
export const MAX_VALUE = 64 * 1024;
