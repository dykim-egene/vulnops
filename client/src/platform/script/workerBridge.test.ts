import { describe, expect, it, vi } from 'vitest';
import { fakeClientScriptWorker } from '../../test/fakeClientScriptWorker';
import {
  ClientScriptBridge,
  validateCommand,
  validateWorkerMessage,
  type BridgeHost,
  type ScriptErrorInfo,
  type WorkerLike,
} from './workerBridge';
import type { Command, FieldSnapshot, ScriptSource, ScriptValue } from './workerProtocol';

let seq = 0;
const script = (type: ScriptSource['type'], source: string, field: string | null = null): ScriptSource => {
  seq += 1;
  return { sys_id: `s${seq}`, name: `script ${seq}`, type, field, script: source, messages: {} };
};

function setup(scripts: ScriptSource[], opts: { include?: BridgeHost['callInclude']; createWorker?: () => WorkerLike; limits?: object } = {}) {
  const values: Record<string, ScriptValue> = { a: null, b: null, severity: 'LOW', locked: 'x' };
  const commands: Command[] = [];
  const errors: ScriptErrorInfo[] = [];
  const snap = (name: string): FieldSnapshot => ({
    value: values[name] ?? null,
    display: String(values[name] ?? ''),
    label: name.toUpperCase(),
    visible: true,
    mandatory: false,
    readOnly: name === 'locked',
  });
  const host: BridgeHost = {
    snapshot: () => Object.fromEntries(Object.keys(values).map((k) => [k, snap(k)])),
    apply(cmd) {
      commands.push(cmd);
      if (cmd.op !== 'setValue') return null;
      if (cmd.field === 'locked') return null;
      const old = values[cmd.field] ?? null;
      values[cmd.field] = cmd.value;
      return { old };
    },
    callInclude: opts.include ?? (() => Promise.resolve('ok')),
    onScriptError: (e) => errors.push(e),
  };
  const bridge = new ClientScriptBridge({
    scripts,
    uiScripts: [],
    user: { sys_id: 'u1', user_name: 'kim', name: 'Kim', roles: ['itil'] },
    record: { table: 'c_task', sys_id: null, view: 'default', is_new: true },
    host,
    createWorker: opts.createWorker ?? fakeClientScriptWorker,
    limits: opts.limits,
  });
  const messages = () => commands.flatMap((c) => (c.op === 'addInfoMessage' ? [c.message] : []));
  return { bridge, values, commands, errors, messages };
}

describe('ClientScriptBridge (P-08 §8)', () => {
  it('getMessage는 그 스크립트의 문구만 찾고 {0}을 치환하며, 없는 키는 그대로 돌려준다 (P-19 §4)', async () => {
    const show = (expr: string) => `function onLoad() { form.addInfoMessage(${expr}); }`;
    const { bridge, messages } = setup([
      { ...script('onLoad', show("getMessage('close.blocked', [2, '{0}'])")), messages: { 'close.blocked': '작업 {0}건: {1} {2}' } },
      { ...script('onLoad', show("getMessage('close.blocked', 3)")), messages: { 'close.blocked': '다른 스코프 {0}' } },
      script('onLoad', show("getMessage('close.blocked') + '/' + getMessage('toString')")),
    ]);
    await bridge.start();
    expect(messages()).toEqual(['작업 2건: {0} {2}', '다른 스코프 3', 'close.blocked/toString']);
    bridge.dispose();
  });

  it('onLoad를 order(배열) 순으로 실행하고 form getter는 폼 상태를 본다', async () => {
    const { bridge, messages } = setup([
      script('onLoad', "function onLoad() { form.addInfoMessage('first ' + form.isNewRecord() + ' ' + form.getLabel('a')); }"),
      script('onLoad', "function onLoad() { form.addInfoMessage('second ' + form.getValue('severity') + ' ' + form.hasRole('itil') + ' ' + form.getUser().user_name); }"),
    ]);
    await bridge.start();
    expect(messages()).toEqual(['first true A', 'second LOW true kim']);
    bridge.dispose();
  });

  it('onChange: 그 필드 스크립트만, 스크립트 setValue가 연쇄 onChange를 일으키고 깊이 5에서 멈춘다', async () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => undefined);
    const { bridge, values, messages } = setup([
      script('onChange', "function onChange(o, n) { form.addInfoMessage('a:' + o + '>' + n); form.setValue('b', (n || 0) + 1); }", 'a'),
      script('onChange', "function onChange(o, n) { form.setValue('a', n + 1); }", 'b'),
      script('onChange', "function onChange() { form.addInfoMessage('never'); }", 'severity'),
    ]);
    await bridge.start();
    values.a = 1;
    bridge.change('a', null, 1);
    await vi.waitFor(() => expect(warn).toHaveBeenCalled());
    await bridge.submit('insert');
    // 사용자 a=1(깊이 0) → b=2(1) → a=3(2) → b=4(3) → a=5(4) → b=6(5) → a=7(6, onChange 중단)
    expect(messages().filter((m) => m.startsWith('a:'))).toEqual(['a:null>1', 'a:1>3', 'a:3>5']);
    expect(messages()).not.toContain('never');
    bridge.dispose();
  });

  it('읽기전용 필드 setValue는 무시되고 onChange가 일어나지 않는다', async () => {
    const { bridge, values, messages } = setup([
      script('onLoad', "function onLoad() { form.setValue('locked', 'y'); form.addInfoMessage(String(form.getValue('locked'))); }"),
      script('onChange', "function onChange() { form.addInfoMessage('changed'); }", 'locked'),
    ]);
    await bridge.start();
    await bridge.submit('update');
    expect(values.locked).toBe('x');
    // Worker 사본도 읽기전용이면 바꾸지 않는다
    expect(messages()).toEqual(['x']);
    bridge.dispose();
  });

  it('onSubmit: false·Promise<false>면 cancel, 예외면 error, 모두 통과하면 ok', async () => {
    const pass = setup([script('onSubmit', 'function onSubmit(action) { return action === "insert"; }')]);
    await pass.bridge.start();
    expect(await pass.bridge.submit('insert')).toBe('ok');
    expect(await pass.bridge.submit('update')).toBe('cancel');

    const asyncFalse = setup([
      script('onSubmit', 'async function onSubmit() { await Promise.resolve(); return false; }'),
      script('onSubmit', "function onSubmit() { form.addInfoMessage('not reached'); return true; }"),
    ]);
    await asyncFalse.bridge.start();
    expect(await asyncFalse.bridge.submit('insert')).toBe('cancel');
    expect(asyncFalse.messages()).toEqual([]);

    const thrower = setup([script('onSubmit', "function onSubmit() { throw new Error('boom'); }")]);
    await thrower.bridge.start();
    expect(await thrower.bridge.submit('insert')).toBe('error');
    expect(thrower.errors[0]?.message).toContain('boom');
    [pass, asyncFalse, thrower].forEach((s) => s.bridge.dispose());
  });

  it('구문 오류 스크립트는 오류로 알리고 나머지는 실행한다', async () => {
    const { bridge, errors, messages } = setup([
      script('onLoad', 'function onLoad( {'),
      script('onLoad', "function onLoad() { form.addInfoMessage('ok'); }"),
    ]);
    await bridge.start();
    expect(errors).toHaveLength(1);
    expect(messages()).toEqual(['ok']);
    bridge.dispose();
  });

  it('callInclude는 메인 스레드가 사용자 권한으로 호출하고, 거부(execute ACL 403)는 reject된다', async () => {
    const include = vi.fn((api: string, method: string, params: unknown) =>
      api === 'x_app.Denied'
        ? Promise.reject(Object.assign(new Error('Forbidden'), { status: 403, code: 'FORBIDDEN' }))
        : Promise.resolve({ api, method, params }),
    );
    const { bridge, messages } = setup(
      [
        script(
          'onSubmit',
          `async function onSubmit() {
             const r = await form.callInclude('x_app.Utils', 'check', { id: 1 });
             form.addInfoMessage(r.method + ' ' + r.params.id);
             try { await form.callInclude('x_app.Denied', 'check'); }
             catch (e) { form.addInfoMessage('rejected ' + e.status + ' ' + e.code); return false; }
             return true;
           }`,
        ),
      ],
      { include },
    );
    await bridge.start();
    expect(await bridge.submit('insert')).toBe('cancel');
    expect(messages()).toEqual(['check 1', 'rejected 403 FORBIDDEN']);
    expect(include).toHaveBeenCalledWith('x_app.Utils', 'check', { id: 1 });
    bridge.dispose();
  });

  it('callInclude 동시 호출 한도를 넘으면 429로 거부한다', async () => {
    const include = () => new Promise<unknown>((r) => setTimeout(() => r(1), 20));
    const { bridge, messages } = setup(
      [
        script(
          'onSubmit',
          `async function onSubmit() {
             const calls = [1,2,3,4,5].map(() => form.callInclude('x_app.U', 'm').then(() => 'ok', (e) => String(e.status)));
             form.addInfoMessage((await Promise.all(calls)).join(','));
             return true;
           }`,
        ),
      ],
      { include },
    );
    await bridge.start();
    await bridge.submit('insert');
    expect(messages()).toEqual(['ok,ok,ok,ok,429']);
    bridge.dispose();
  });

  it('시간 초과면 Worker를 재생성하고 그 스크립트를 비활성화한다', async () => {
    const workers: (WorkerLike & { terminated: boolean })[] = [];
    // 'run'에 응답하지 않는(무한 루프처럼 멈춘) Worker
    const stuck = (): WorkerLike & { terminated: boolean } => {
      const w: WorkerLike & { terminated: boolean } = {
        terminated: false,
        onmessage: null,
        onerror: null,
        postMessage(m) {
          if (m.type === 'init') setTimeout(() => w.onmessage?.({ data: { type: 'ready' } }), 0);
        },
        terminate() {
          w.terminated = true;
        },
      };
      workers.push(w);
      return w;
    };
    const s = script('onChange', 'function onChange() { while (true) {} }', 'a');
    const { bridge, errors } = setup([s], { createWorker: stuck, limits: { loadChangeMs: 30 } });
    await bridge.start();
    bridge.change('a', null, 1);
    await vi.waitFor(() => expect(errors).toHaveLength(1));
    expect(errors[0]).toMatchObject({ script_sys_id: s.sys_id, timeout: true });
    await vi.waitFor(() => expect(workers).toHaveLength(2));
    expect(workers[0]?.terminated).toBe(true);
    // 비활성화된 스크립트는 다시 실행하지 않는다
    bridge.change('a', 1, 2);
    expect(await bridge.submit('insert')).toBe('ok');
    expect(errors).toHaveLength(1);
    bridge.dispose();
  });
});

describe('Worker 메시지 검증 (P-08 §8.2)', () => {
  it('허용 목록 밖 op·잘못된 인자·긴 메시지는 버린다', () => {
    expect(validateCommand('eval', ['x'])).toBeNull();
    expect(validateCommand('setValue', ['Bad-Field', 'x'])).toBeNull();
    expect(validateCommand('setValue', ['a', { html: '<img>' }])).toBeNull();
    expect(validateCommand('setVisible', ['a', 'yes'])).toBeNull();
    expect(validateCommand('addInfoMessage', ['x'.repeat(1001)])).toBeNull();
    expect(validateCommand('addInfoMessage', ['<b>ok</b>'])).toEqual({ op: 'addInfoMessage', message: '<b>ok</b>' });
    expect(validateCommand('showFieldMsg', ['a', 'm', 'nope'])).toEqual({
      op: 'showFieldMsg',
      field: 'a',
      message: 'm',
      messageType: 'info',
    });
  });

  it('형식이 맞지 않는 메시지는 버린다', () => {
    expect(validateWorkerMessage('x')).toBeNull();
    expect(validateWorkerMessage({ type: 'navigate', url: 'https://evil' })).toBeNull();
    expect(validateWorkerMessage({ type: 'cmd', op: 'fetch', args: [] })).toBeNull();
    expect(validateWorkerMessage({ type: 'include', call_id: 1, api_name: '../x', method: 'm', params: {} })).toBeNull();
    expect(
      validateWorkerMessage({ type: 'include', call_id: 1, api_name: 'x.U', method: 'm', params: 'x'.repeat(70_000) }),
    ).toBeNull();
    expect(validateWorkerMessage({ type: 'done', id: 1, result: 'true' })).toBeNull();
    expect(validateWorkerMessage({ type: 'done', id: 1, result: false })).toEqual({ type: 'done', id: 1, result: false });
  });
});
