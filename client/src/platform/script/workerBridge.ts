import { t } from '../../shared/i18n';
import {
  COMMAND_OPS,
  MAX_MESSAGE,
  MAX_VALUE,
  type Command,
  type FieldSnapshot,
  type IncludeError,
  type MainToWorker,
  type RecordInfo,
  type RunEvent,
  type ScriptSource,
  type ScriptUser,
  type ScriptValue,
  type UiScriptSource,
  type WorkerToMain,
} from './workerProtocol';

/**
 * 메인 스레드 쪽 Client Script 브리지 (P-08 §8). 메인 스레드는 스크립트를 실행하지 않고, Worker 메시지를 허용 목록·타입·길이로
 * 검사해서 폼에 반영한다. 스크립트 실행은 하나씩 직렬로 하고, 시간 제한을 넘기면 Worker를 종료·재생성하고 그 스크립트를 이 폼
 * 세션에서 비활성화한다.
 */

export interface WorkerLike {
  postMessage(message: MainToWorker): void;
  terminate(): void;
  onmessage: ((e: { data: unknown }) => void) | null;
  onerror: ((e: unknown) => void) | null;
}

export interface ScriptErrorInfo {
  script_sys_id: string;
  name: string;
  message: string;
  line?: number;
  column?: number;
  timeout?: boolean;
}

export interface BridgeHost {
  /** 최신 폼 상태 (화면에 반영된 값·상태) */
  snapshot(): Record<string, FieldSnapshot>;
  /**
   * 명령 적용. setValue는 실제로 바뀌었으면 이전 값을 돌려준다 (onChange 연쇄용). 읽기전용(ACL·딕셔너리) 필드면 무시하고 null.
   */
  apply(cmd: Command): { old: ScriptValue } | null;
  callInclude(apiName: string, method: string, params: unknown): Promise<unknown>;
  onScriptError(e: ScriptErrorInfo): void;
}

export interface BridgeLimits {
  loadChangeMs: number;
  submitMs: number;
  maxDepth: number;
  includeConcurrent: number;
  includePerMinute: number;
}

export const DEFAULT_LIMITS: BridgeLimits = {
  loadChangeMs: 1000,
  submitMs: 10_000,
  maxDepth: 5,
  includeConcurrent: 4,
  includePerMinute: 60,
};

export type SubmitResult = 'ok' | 'cancel' | 'error';

const FIELD = /^[a-z][a-z0-9_]{0,79}$/;
const API_NAME = /^[A-Za-z0-9_]{1,100}(\.[A-Za-z0-9_]{1,100})?$/;
const METHOD = /^[A-Za-z][A-Za-z0-9_]{0,99}$/;
const MESSAGE_TYPES = new Set(['info', 'warning', 'error']);
const LOG_LEVELS = new Set(['log', 'info', 'warn', 'error']);
const OPS: ReadonlySet<string> = new Set(COMMAND_OPS);

const isObject = (v: unknown): v is Record<string, unknown> => typeof v === 'object' && v !== null && !Array.isArray(v);
const isField = (v: unknown): v is string => typeof v === 'string' && FIELD.test(v);
const isText = (v: unknown, max = MAX_MESSAGE): v is string => typeof v === 'string' && v.length <= max;
const isInt = (v: unknown): v is number => typeof v === 'number' && Number.isSafeInteger(v);

function jsonSize(v: unknown): number {
  try {
    return JSON.stringify(v ?? null).length;
  } catch {
    return Number.POSITIVE_INFINITY;
  }
}

function scriptValue(v: unknown): v is ScriptValue {
  if (v === null || typeof v === 'boolean') return true;
  if (typeof v === 'number') return Number.isFinite(v);
  return typeof v === 'string' && v.length <= MAX_VALUE;
}

/** Worker 명령 검사. 허용 목록·인자 타입·길이가 맞지 않으면 null (버림) */
export function validateCommand(op: unknown, args: unknown): Command | null {
  if (typeof op !== 'string' || !OPS.has(op) || !Array.isArray(args) || args.length > 4) return null;
  const [a, b, c] = args as unknown[];
  switch (op) {
    case 'setValue':
      if (!isField(a) || !scriptValue(b)) return null;
      if (c !== undefined && !isText(c, MAX_VALUE)) return null;
      return c === undefined ? { op, field: a, value: b } : { op, field: a, value: b, display: c as string };
    case 'setVisible':
    case 'setMandatory':
    case 'setReadOnly':
      return isField(a) && typeof b === 'boolean' ? { op, field: a, flag: b } : null;
    case 'addOption':
      return isField(a) && isText(b) && isText(c) ? { op, field: a, value: b, label: c } : null;
    case 'removeOption':
      return isField(a) && isText(b) ? { op, field: a, value: b } : null;
    case 'clearOptions':
    case 'hideFieldMsg':
      return isField(a) ? { op, field: a } : null;
    case 'showFieldMsg':
      if (!isField(a) || !isText(b)) return null;
      return { op, field: a, message: b, messageType: (MESSAGE_TYPES.has(String(c)) ? c : 'info') as 'info' };
    case 'addInfoMessage':
    case 'addErrorMessage':
      return isText(a) ? { op, message: a } : null;
    case 'clearMessages':
      return { op };
    case 'log':
      return typeof a === 'string' && LOG_LEVELS.has(a) && isText(b, 200) && isText(c)
        ? { op, level: a as 'log', script: b, message: c }
        : null;
    default:
      return null;
  }
}

/** Worker 메시지 1차 검사 (형태만). 명령 인자는 {@link validateCommand} */
export function validateWorkerMessage(data: unknown): WorkerToMain | null {
  if (!isObject(data)) return null;
  switch (data.type) {
    case 'ready':
      return { type: 'ready' };
    case 'cmd':
      return typeof data.op === 'string' && OPS.has(data.op) && Array.isArray(data.args)
        ? (data as WorkerToMain)
        : null;
    case 'include':
      return isInt(data.call_id) &&
        typeof data.api_name === 'string' &&
        API_NAME.test(data.api_name) &&
        typeof data.method === 'string' &&
        METHOD.test(data.method) &&
        jsonSize(data.params) <= MAX_VALUE
        ? (data as WorkerToMain)
        : null;
    case 'done':
      return isInt(data.id) && (data.result === undefined || typeof data.result === 'boolean')
        ? { type: 'done', id: data.id, result: data.result as boolean | undefined }
        : null;
    case 'error':
      if (typeof data.script_sys_id !== 'string' || data.script_sys_id.length > 64 || typeof data.message !== 'string') {
        return null;
      }
      return {
        type: 'error',
        id: isInt(data.id) ? data.id : undefined,
        script_sys_id: data.script_sys_id,
        message: data.message.slice(0, MAX_MESSAGE),
        line: isInt(data.line) ? data.line : undefined,
        column: isInt(data.column) ? data.column : undefined,
      };
    default:
      return null;
  }
}

interface Pending {
  script: ScriptSource;
  resolve: (r: RunResult) => void;
  timer: ReturnType<typeof setTimeout>;
}

type RunResult = { ok: true; result?: boolean } | { ok: false };

export interface BridgeOptions {
  scripts: ScriptSource[];
  uiScripts: UiScriptSource[];
  user: ScriptUser;
  record: RecordInfo;
  host: BridgeHost;
  createWorker: () => WorkerLike;
  limits?: Partial<BridgeLimits>;
}

const tick = () => new Promise<void>((r) => setTimeout(r, 0));

export class ClientScriptBridge {
  private readonly limits: BridgeLimits;
  private worker: WorkerLike | null = null;
  private generation = 0;
  private readonly disabled = new Set<string>();
  private readonly pending = new Map<number, Pending>();
  private nextId = 1;
  private chain: Promise<unknown> = Promise.resolve();
  /** 실행 중인 change 이벤트 깊이 (스크립트 setValue 연쇄) */
  private depth = 0;
  private synced: Record<string, FieldSnapshot> = {};
  /** 아직 시작하지 않은 change 이벤트 (같은 필드 연속 입력은 하나로 합친다) */
  private readonly queuedChanges = new Map<string, { old: ScriptValue; value: ScriptValue; depth: number }>();
  private includesInFlight = 0;
  private includeTimes: number[] = [];
  private disposed = false;

  private readonly opts: BridgeOptions;

  constructor(opts: BridgeOptions) {
    this.opts = opts;
    this.limits = { ...DEFAULT_LIMITS, ...opts.limits };
  }

  /** 정책 적용 후 호출: Worker 생성 → UI Script·Client Script 로드 → onLoad(order순) */
  start(): Promise<unknown> {
    return this.enqueue(async () => {
      await this.spawn();
      for (const s of this.active('onLoad')) await this.run(s, 'load', {}, this.limits.loadChangeMs);
    });
  }

  /** 필드 값 변경 (사용자 입력). 그 필드의 onChange를 order순으로 */
  change(field: string, old: ScriptValue, value: ScriptValue, depth = 0): void {
    if (depth > this.limits.maxDepth) {
      console.warn(`[client-script] onChange chain stopped after ${this.limits.maxDepth} levels (${field})`);
      return;
    }
    if (this.active('onChange').every((s) => s.field !== field)) return;
    const queued = this.queuedChanges.get(field);
    if (queued) {
      queued.value = value;
      return;
    }
    this.queuedChanges.set(field, { old, value, depth });
    void this.enqueue(async () => {
      const c = this.queuedChanges.get(field);
      this.queuedChanges.delete(field);
      if (!c) return;
      this.depth = c.depth;
      try {
        for (const s of this.active('onChange').filter((x) => x.field === field)) {
          await this.run(s, 'change', { field, old: c.old, new: c.value, is_loading: false }, this.limits.loadChangeMs);
        }
      } finally {
        this.depth = 0;
      }
    });
  }

  /** 저장 전 onSubmit (전체 10초). 하나라도 false면 cancel, 예외·시간 초과면 error (저장 중단, P-08 §14 Q3) */
  submit(action: 'insert' | 'update'): Promise<SubmitResult> {
    return this.enqueue(async (): Promise<SubmitResult> => {
      const deadline = Date.now() + this.limits.submitMs;
      for (const s of this.active('onSubmit')) {
        const remaining = deadline - Date.now();
        if (remaining <= 0) {
          this.reportTimeout(s);
          return 'error';
        }
        const r = await this.run(s, 'submit', { action }, remaining);
        if (!r.ok) return 'error';
        if (r.result === false) return 'cancel';
      }
      return 'ok';
    });
  }

  dispose(): void {
    this.disposed = true;
    this.worker?.terminate();
    this.worker = null;
    for (const p of this.pending.values()) {
      clearTimeout(p.timer);
      p.resolve({ ok: false });
    }
    this.pending.clear();
  }

  get hasScripts(): boolean {
    return this.opts.scripts.length > 0;
  }

  private active(type: ScriptSource['type']): ScriptSource[] {
    return this.opts.scripts.filter((s) => s.type === type && !this.disabled.has(s.sys_id));
  }

  private enqueue<T>(task: () => Promise<T>): Promise<T> {
    const next = this.chain.then(task);
    this.chain = next.catch(() => undefined);
    return next;
  }

  private async spawn(): Promise<void> {
    if (this.disposed) return;
    this.worker?.terminate();
    const generation = ++this.generation;
    const worker = this.opts.createWorker();
    this.worker = worker;
    const ready = new Promise<void>((resolve) => {
      worker.onmessage = (e) => {
        if (generation !== this.generation) return;
        const m = validateWorkerMessage(e.data);
        if (!m) {
          console.warn('[client-script] dropped a Worker message that is not allowed');
          return;
        }
        if (m.type === 'ready') resolve();
        else this.receive(m);
      };
    });
    worker.onerror = (e) => console.error('[client-script] Worker error', e);
    this.synced = this.opts.host.snapshot();
    worker.postMessage({
      type: 'init',
      scripts: this.opts.scripts.filter((s) => !this.disabled.has(s.sys_id)),
      ui_scripts: this.opts.uiScripts,
      state: this.synced,
      user: this.opts.user,
      record: this.opts.record,
    });
    // UI Script의 무한 루프 등으로 준비되지 않으면 스크립트 없이 계속한다
    const timeout = new Promise<'timeout'>((r) => setTimeout(() => r('timeout'), this.limits.loadChangeMs));
    if ((await Promise.race([ready, timeout])) === 'timeout' && generation === this.generation) {
      console.error('[client-script] UI Script loading timed out — Client Scripts will not run on this form');
      for (const s of this.opts.scripts) this.disabled.add(s.sys_id);
      worker.terminate();
      this.worker = null;
    }
  }

  /** 마지막으로 보낸 상태와 다른 필드만 Worker에 보낸다 */
  private sync(): void {
    if (!this.worker) return;
    const now = this.opts.host.snapshot();
    const changed: Record<string, FieldSnapshot> = {};
    for (const [name, snap] of Object.entries(now)) {
      if (JSON.stringify(snap) !== JSON.stringify(this.synced[name])) changed[name] = snap;
    }
    this.synced = now;
    if (Object.keys(changed).length > 0) this.worker.postMessage({ type: 'sync', fields: changed });
  }

  private async run(
    script: ScriptSource,
    event: RunEvent,
    extra: Partial<Extract<MainToWorker, { type: 'run' }>>,
    timeoutMs: number,
  ): Promise<RunResult> {
    // 폼이 앞선 명령·입력을 렌더링한 뒤의 상태를 보내고 실행한다
    await tick();
    if (!this.worker || this.disposed || this.disabled.has(script.sys_id)) return { ok: true };
    this.sync();
    const id = this.nextId++;
    return new Promise<RunResult>((resolve) => {
      const timer = setTimeout(() => {
        this.pending.delete(id);
        this.reportTimeout(script);
        this.disabled.add(script.sys_id);
        // 멈춘 Worker는 종료하고 남은 스크립트로 다시 만든다
        void this.spawn().then(() => resolve({ ok: false }));
      }, timeoutMs);
      this.pending.set(id, { script, resolve, timer });
      this.worker?.postMessage({ ...extra, type: 'run', id, script_sys_id: script.sys_id, event });
    });
  }

  private reportTimeout(script: ScriptSource) {
    this.opts.host.onScriptError({
      script_sys_id: script.sys_id,
      name: script.name,
      message: 'timeout',
      timeout: true,
    });
  }

  private receive(m: WorkerToMain): void {
    switch (m.type) {
      case 'done': {
        const p = this.pending.get(m.id);
        if (!p) return;
        clearTimeout(p.timer);
        this.pending.delete(m.id);
        p.resolve({ ok: true, result: m.result });
        return;
      }
      case 'error': {
        const script = this.opts.scripts.find((s) => s.sys_id === m.script_sys_id);
        const ui = this.opts.uiScripts.find((s) => s.sys_id === m.script_sys_id);
        this.opts.host.onScriptError({
          script_sys_id: m.script_sys_id,
          name: script?.name ?? ui?.name ?? m.script_sys_id,
          message: m.message,
          line: m.line,
          column: m.column,
        });
        if (m.id !== undefined) {
          const p = this.pending.get(m.id);
          if (p) {
            clearTimeout(p.timer);
            this.pending.delete(m.id);
            p.resolve({ ok: false });
          }
        }
        return;
      }
      case 'cmd': {
        const cmd = validateCommand(m.op, m.args);
        if (!cmd) {
          console.warn(`[client-script] dropped a command that is not allowed (${String(m.op)})`);
          return;
        }
        if (cmd.op === 'log') {
          console[cmd.level](`[client-script ${cmd.script}]`, cmd.message);
          return;
        }
        const applied = this.opts.host.apply(cmd);
        if (cmd.op === 'setValue' && applied && applied.old !== cmd.value) {
          this.change(cmd.field, applied.old, cmd.value, this.depth + 1);
        }
        return;
      }
      case 'include':
        void this.include(m.call_id, m.api_name, m.method, m.params);
        return;
      case 'ready':
        return;
    }
  }

  private async include(callId: number, apiName: string, method: string, params: unknown): Promise<void> {
    const generation = this.generation;
    const reply = (msg: MainToWorker) => {
      if (generation === this.generation && !this.disposed) this.worker?.postMessage(msg);
    };
    const now = Date.now();
    this.includeTimes = this.includeTimes.filter((at) => now - at < 60_000);
    if (this.includesInFlight >= this.limits.includeConcurrent || this.includeTimes.length >= this.limits.includePerMinute) {
      reply({ type: 'include_result', call_id: callId, ok: false, error: { status: 429, code: 'TOO_MANY_CALLS', message: t('form.scriptTooManyCalls') } });
      return;
    }
    this.includesInFlight++;
    this.includeTimes.push(now);
    try {
      const result = await this.opts.host.callInclude(apiName, method, params);
      reply({ type: 'include_result', call_id: callId, ok: true, result: jsonSize(result) <= MAX_VALUE ? result : null });
    } catch (e) {
      reply({ type: 'include_result', call_id: callId, ok: false, error: includeError(e) });
    } finally {
      this.includesInFlight--;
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
