import type { Handlers } from './scriptCompiler';
import {
  MAX_MESSAGE,
  type FieldSnapshot,
  type IncludeError,
  type MainToWorker,
  type RecordInfo,
  type ScriptUser,
  type ScriptValue,
  type WorkerToMain,
} from './workerProtocol';

/**
 * Worker 안의 Client Script 실행기 (P-08 §8.1). `form` API를 제공하고 메인 스레드와 메시지를 주고받는다.
 * getter는 Worker가 가진 폼 상태 사본으로 동기 응답하고, setter는 사본을 고친 뒤 메인 스레드에 명령을 보낸다
 * (메인이 우선 규칙을 적용한 실제 상태를 `sync`로 돌려준다).
 */

export interface Compiler {
  compile(source: string): (form: unknown, console: unknown, getMessage: unknown) => Handlers;
  runGlobal(source: string): void;
  position(error: unknown): { line?: number; column?: number };
}

interface Compiled {
  sys_id: string;
  name: string;
  handlers: Handlers;
}

const short = (s: string) => (s.length > MAX_MESSAGE ? `${s.slice(0, MAX_MESSAGE - 1)}…` : s);

function describe(error: unknown): string {
  if (error instanceof Error) return `${error.name}: ${error.message}`;
  return String(error);
}

function stringify(v: unknown): string {
  if (typeof v === 'string') return v;
  try {
    return JSON.stringify(v) ?? String(v);
  } catch {
    return String(v);
  }
}

/** 스크립트의 Messages 필드에 적은 키만 찾는다. 없는 키는 그대로, `{0}` 자리는 인자로 바꾼다 (gs.getMessage와 같은 규칙) */
const messagesFor =
  (messages: Record<string, string>) =>
  (key: unknown, args?: unknown): string => {
    const k = String(key);
    const text = (Object.hasOwn(messages, k) ? messages[k] : undefined) ?? k;
    if (args === undefined || args === null) return text;
    const list: unknown[] = Array.isArray(args) ? args : [args];
    return text.replace(/\{(\d+)\}/g, (match, i: string) => (Number(i) < list.length ? String(list[Number(i)]) : match));
  };

const isThenable = (v: unknown): v is PromiseLike<unknown> =>
  typeof v === 'object' && v !== null && typeof (v as { then?: unknown }).then === 'function';

export function createRuntime(post: (m: WorkerToMain) => void, compiler: Compiler) {
  let state: Record<string, FieldSnapshot> = {};
  let user: ScriptUser = { sys_id: '', user_name: '', name: '', roles: [] };
  let record: RecordInfo = { table: '', sys_id: null, view: 'default', is_new: true };
  const scripts = new Map<string, Compiled>();
  const includes = new Map<number, { resolve: (v: unknown) => void; reject: (e: IncludeError) => void }>();
  let nextCall = 1;

  const cmd = (op: Extract<WorkerToMain, { type: 'cmd' }>['op'], ...args: unknown[]) => post({ type: 'cmd', op, args });
  const field = (name: unknown): FieldSnapshot | undefined =>
    typeof name === 'string' && Object.hasOwn(state, name) ? state[name] : undefined;

  const form = Object.freeze({
    getValue: (name: string): ScriptValue => field(name)?.value ?? null,
    getDisplayValue: (name: string): string => field(name)?.display ?? '',
    setValue(name: string, value: unknown, display?: string) {
      const f = field(name);
      const v: ScriptValue =
        value === null || value === undefined || typeof value === 'number' || typeof value === 'boolean'
          ? (value ?? null)
          : String(value);
      if (f && !f.readOnly) {
        f.value = v;
        f.display = display ?? (v === null ? '' : String(v));
      }
      cmd('setValue', name, v, display === undefined ? undefined : String(display));
    },
    clearValue(name: string) {
      form.setValue(name, null);
    },
    isNewRecord: () => record.is_new,
    getSysId: () => record.sys_id,
    getTableName: () => record.table,
    getViewName: () => record.view,
    setVisible(name: string, flag: boolean) {
      cmd('setVisible', name, !!flag);
    },
    setMandatory(name: string, flag: boolean) {
      cmd('setMandatory', name, !!flag);
    },
    setReadOnly(name: string, flag: boolean) {
      cmd('setReadOnly', name, !!flag);
    },
    isVisible: (name: string) => field(name)?.visible ?? false,
    isMandatory: (name: string) => field(name)?.mandatory ?? false,
    isReadOnly: (name: string) => field(name)?.readOnly ?? true,
    getLabel: (name: string) => field(name)?.label ?? '',
    addOption(name: string, value: string, label: string) {
      cmd('addOption', name, String(value), String(label));
    },
    removeOption(name: string, value: string) {
      cmd('removeOption', name, String(value));
    },
    clearOptions(name: string) {
      cmd('clearOptions', name);
    },
    showFieldMsg(name: string, message: string, type: string = 'info') {
      cmd('showFieldMsg', name, short(String(message)), type);
    },
    hideFieldMsg(name: string) {
      cmd('hideFieldMsg', name);
    },
    addInfoMessage(message: string) {
      cmd('addInfoMessage', short(String(message)));
    },
    addErrorMessage(message: string) {
      cmd('addErrorMessage', short(String(message)));
    },
    clearMessages() {
      cmd('clearMessages');
    },
    getUser: () => ({ sys_id: user.sys_id, user_name: user.user_name, name: user.name }),
    hasRole: (role: string) => user.roles.includes('admin') || user.roles.includes(String(role)),
    callInclude(apiName: string, method: string, params?: unknown): Promise<unknown> {
      const call_id = nextCall++;
      return new Promise((resolve, reject) => {
        includes.set(call_id, { resolve, reject });
        post({ type: 'include', call_id, api_name: String(apiName), method: String(method), params: params ?? {} });
      });
    },
  });

  const consoleFor = (name: string) => {
    const log =
      (level: 'log' | 'info' | 'warn' | 'error') =>
      (...args: unknown[]) =>
        cmd('log', level, name, short(args.map(stringify).join(' ')));
    return Object.freeze({ log: log('log'), info: log('info'), warn: log('warn'), error: log('error'), debug: log('log') });
  };

  const fail = (sysId: string, error: unknown, id?: number) =>
    post({ type: 'error', id, script_sys_id: sysId, message: short(describe(error)), ...compiler.position(error) });

  async function run(m: Extract<MainToWorker, { type: 'run' }>) {
    const s = scripts.get(m.script_sys_id);
    const handler =
      m.event === 'load' ? s?.handlers.onLoad : m.event === 'change' ? s?.handlers.onChange : s?.handlers.onSubmit;
    if (!s || !handler) {
      post({ type: 'done', id: m.id, result: true });
      return;
    }
    try {
      if (m.event === 'submit') {
        const r = await handler(m.action);
        post({ type: 'done', id: m.id, result: r !== false });
        return;
      }
      const r = m.event === 'load' ? handler() : handler(m.old ?? null, m.new ?? null, !!m.is_loading);
      // onLoad·onChange는 반환 Promise를 기다리지 않는다 (시간 제한은 동기 실행에만). 거부는 오류로 알린다
      if (isThenable(r)) Promise.resolve(r).catch((e: unknown) => fail(s.sys_id, e));
      post({ type: 'done', id: m.id });
    } catch (e) {
      fail(s.sys_id, e, m.id);
    }
  }

  function init(m: Extract<MainToWorker, { type: 'init' }>) {
    state = m.state;
    user = m.user;
    record = m.record;
    // 전역 form(UI Script 공통 함수용)은 Worker 진입점이 정의한다
    for (const u of m.ui_scripts) {
      try {
        compiler.runGlobal(u.script);
      } catch (e) {
        fail(u.sys_id, e);
      }
    }
    for (const s of m.scripts) {
      try {
        const handlers = compiler.compile(s.script)(form, consoleFor(s.name), messagesFor(s.messages));
        scripts.set(s.sys_id, { sys_id: s.sys_id, name: s.name, handlers });
      } catch (e) {
        fail(s.sys_id, e);
      }
    }
    post({ type: 'ready' });
  }

  function receive(m: MainToWorker) {
    switch (m.type) {
      case 'init':
        init(m);
        break;
      case 'run':
        void run(m);
        break;
      case 'sync':
        for (const [name, snap] of Object.entries(m.fields)) state[name] = snap;
        break;
      case 'include_result': {
        const p = includes.get(m.call_id);
        includes.delete(m.call_id);
        if (!p) break;
        if (m.ok) p.resolve(m.result);
        else p.reject(m.error);
        break;
      }
    }
  }

  return { receive, form };
}
