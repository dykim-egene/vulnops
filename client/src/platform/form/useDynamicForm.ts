import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { queryValues, type FieldValue } from '../../api/table';
import { callAjax, type Choice, type FormBundle } from '../../api/ui';
import { canRunScripts, createClientScriptWorker } from '../script/createWorker';
import { ClientScriptBridge, type ScriptErrorInfo, type SubmitResult } from '../script/workerBridge';
import type { Command, FieldMessageType, FieldSnapshot, ScriptValue } from '../script/workerProtocol';
import { applyPolicies, fieldStates, type FieldOverride, type FieldState } from './uiPolicy';

/**
 * 동적 폼 (P-08 §7·§8): UI Policy 평가와 Client Script Worker 브리지.
 * 순서: 로드 → UI Policy(on_load) → onLoad 스크립트. 값 변경 → UI Policy 전체 재평가 → 그 필드 onChange.
 */

export interface CurrentUser {
  sys_id: string;
  user_name: string;
  name: string;
  roles: string[];
}

export interface FieldMessage {
  text: string;
  type: FieldMessageType;
}

export interface FormMessage {
  kind: 'info' | 'error';
  text: string;
}

interface Options {
  bundle: FormBundle;
  sysId: string | null;
  view: string;
  values: Record<string, FieldValue>;
  displays: Record<string, string>;
  readOnlyForm: boolean;
  user: CurrentUser | undefined;
  /** 값 반영 (스크립트 setValue) */
  setValue: (name: string, value: FieldValue, display?: string) => void;
}

const asScriptValue = (v: FieldValue | undefined): ScriptValue => {
  if (v === undefined || v === null) return null;
  if (typeof v === 'object') return JSON.stringify(v);
  return v;
};

export function useDynamicForm({ bundle, sysId, view, values, displays, readOnlyForm, user, setValue }: Options) {
  /** 로드 뒤 값이 한 번이라도 바뀌었는지 (그 전에는 on_load 정책만) */
  const [changed, setChanged] = useState(false);
  const [scriptOverrides, setScriptOverrides] = useState<Record<string, FieldOverride>>({});
  const [options, setOptions] = useState<Record<string, Choice[]>>({});
  const [fieldMessages, setFieldMessages] = useState<Record<string, FieldMessage>>({});
  const [messages, setMessages] = useState<FormMessage[]>([]);
  const [scriptErrors, setScriptErrors] = useState<ScriptErrorInfo[]>([]);

  const userId = user?.sys_id ?? '';
  const policy = useMemo(
    () => applyPolicies(bundle.ui_policies, { values, fields: bundle.fields, userId }, !changed),
    [bundle, values, userId, changed],
  );
  const states: Record<string, FieldState> = useMemo(
    () => fieldStates(bundle.fields, values, readOnlyForm, policy, scriptOverrides),
    [bundle, values, readOnlyForm, policy, scriptOverrides],
  );
  const choicesOf = useCallback(
    (name: string): Choice[] | null => options[name] ?? bundle.fields[name]?.choices ?? null,
    [options, bundle],
  );

  // 브리지가 읽는 최신 상태 (렌더 반영 후 갱신). 스크립트 setValue는 렌더 전에도 바로 반영해 다음 명령이 이전 값을 알게 한다
  const live = useRef({ values, displays, states, choicesOf });
  useLayoutEffect(() => {
    live.current = { values, displays, states, choicesOf };
  });

  const snapshot = useCallback((): Record<string, FieldSnapshot> => {
    const { values: v, displays: d, states: st, choicesOf: ch } = live.current;
    const out: Record<string, FieldSnapshot> = {};
    for (const [name, info] of Object.entries(bundle.fields)) {
      const value = asScriptValue(v[name]);
      const s = st[name];
      const choice = ch(name)?.find((c) => c.value === value);
      out[name] = {
        value,
        display: d[name] ?? choice?.label ?? (value === null ? '' : String(value)),
        label: info.label,
        visible: s?.visible ?? true,
        mandatory: s?.mandatory ?? false,
        readOnly: s?.readOnly ?? true,
      };
    }
    return out;
  }, [bundle]);

  const lookupDisplay = useCallback(
    (name: string, value: string) => {
      const info = bundle.fields[name];
      if (!info?.reference || !info.reference_display || !/^[0-9a-f-]{36}$/i.test(value)) return;
      void queryValues(info.reference, { query: `sys_id=${value}`, fields: [info.reference_display], limit: 1 })
        .then((r) => {
          const label = r.rows[0]?.[info.reference_display ?? ''];
          if (typeof label === 'string' && live.current.values[name] === value) setValue(name, value, label);
        })
        .catch(() => undefined);
    },
    [bundle, setValue],
  );

  const apply = useCallback(
    (cmd: Command): { old: ScriptValue } | null => {
      const field = 'field' in cmd ? cmd.field : null;
      if (field !== null && !bundle.fields[field]) {
        console.warn(`[client-script] field is not on the form: ${field}`);
        return null;
      }
      switch (cmd.op) {
        case 'setValue': {
          const info = bundle.fields[cmd.field];
          // ACL·딕셔너리 읽기전용(규칙 1)만 막는다. 정책·스크립트 읽기전용은 화면 입력만 막는다
          if (!info || readOnlyForm || !info.can_write || info.read_only) {
            console.warn(`[client-script] read-only field cannot be changed: ${cmd.field}`);
            return null;
          }
          const old = asScriptValue(live.current.values[cmd.field]);
          const value: FieldValue = info.type === 'boolean' && typeof cmd.value === 'string' ? cmd.value === 'true' : cmd.value;
          live.current = { ...live.current, values: { ...live.current.values, [cmd.field]: value } };
          const choice = choicesOf(cmd.field)?.find((c) => c.value === cmd.value);
          setValue(cmd.field, value, cmd.display ?? choice?.label ?? (info.type === 'reference' ? '' : undefined));
          if (cmd.display === undefined && info.type === 'reference' && typeof value === 'string') lookupDisplay(cmd.field, value);
          setChanged(true);
          return { old };
        }
        case 'setVisible':
        case 'setMandatory':
        case 'setReadOnly': {
          const key = cmd.op === 'setVisible' ? 'visible' : cmd.op === 'setMandatory' ? 'mandatory' : 'readOnly';
          setScriptOverrides((o) => ({ ...o, [cmd.field]: { ...o[cmd.field], [key]: cmd.flag } }));
          return null;
        }
        case 'addOption':
          setOptions((o) => {
            const current = o[cmd.field] ?? bundle.fields[cmd.field]?.choices ?? [];
            if (current.some((c) => c.value === cmd.value)) return o;
            return { ...o, [cmd.field]: [...current, { value: cmd.value, label: cmd.label, inactive: false }] };
          });
          return null;
        case 'removeOption':
          setOptions((o) => ({
            ...o,
            [cmd.field]: (o[cmd.field] ?? bundle.fields[cmd.field]?.choices ?? []).filter((c) => c.value !== cmd.value),
          }));
          return null;
        case 'clearOptions':
          setOptions((o) => ({ ...o, [cmd.field]: [] }));
          return null;
        case 'showFieldMsg':
          setFieldMessages((m) => ({ ...m, [cmd.field]: { text: cmd.message, type: cmd.messageType } }));
          return null;
        case 'hideFieldMsg':
          setFieldMessages((m) => Object.fromEntries(Object.entries(m).filter(([k]) => k !== cmd.field)));
          return null;
        case 'addInfoMessage':
        case 'addErrorMessage':
          setMessages((m) => {
            const next: FormMessage = { kind: cmd.op === 'addInfoMessage' ? 'info' : 'error', text: cmd.message };
            return [...m, next].slice(-20);
          });
          return null;
        case 'clearMessages':
          setMessages([]);
          return null;
        case 'log':
          return null;
      }
    },
    [bundle, readOnlyForm, setValue, choicesOf, lookupDisplay],
  );

  const bridge = useRef<ClientScriptBridge | null>(null);
  const host = useRef({ snapshot, apply });
  useLayoutEffect(() => {
    host.current = { snapshot, apply };
  });

  const userReady = user !== undefined;
  useEffect(() => {
    if (!userReady || !user || bundle.client_scripts.length === 0 || !canRunScripts()) return;
    const b = new ClientScriptBridge({
      scripts: bundle.client_scripts.map((s) => ({
        sys_id: s.sys_id,
        name: s.name,
        type: s.type,
        field: s.field,
        script: s.script ?? '',
        messages: s.messages ?? {},
      })),
      uiScripts: bundle.ui_scripts.map((u) => ({ sys_id: u.sys_id, name: u.name, script: u.script ?? '' })),
      user: { sys_id: user.sys_id, user_name: user.user_name, name: user.name, roles: user.roles },
      record: { table: bundle.table, sys_id: sysId, view, is_new: sysId === null },
      host: {
        snapshot: () => host.current.snapshot(),
        apply: (cmd) => host.current.apply(cmd),
        callInclude: callAjax,
        onScriptError: (e) => {
          const where = e.line ? ` (line ${e.line}${e.column ? `:${e.column}` : ''})` : '';
          console.error(`[client-script ${e.name} ${e.script_sys_id}] ${e.message}${where}`);
          setScriptErrors((list) => [...list, e].slice(-10));
        },
      },
      createWorker: createClientScriptWorker,
    });
    bridge.current = b;
    void b.start();
    return () => {
      b.dispose();
      bridge.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps -- 폼 하나당 Worker 1개 (FormEditor가 다시 만들어질 때만 새로)
  }, [userReady]);

  /** 사용자 입력 */
  const onUserChange = useCallback((name: string, old: FieldValue | undefined, value: FieldValue) => {
    setChanged(true);
    bridge.current?.change(name, asScriptValue(old), asScriptValue(value));
  }, []);

  const submit = useCallback(
    (action: 'insert' | 'update'): Promise<SubmitResult> => bridge.current?.submit(action) ?? Promise.resolve('ok'),
    [],
  );

  /** 스크립트 setValue까지 반영한 최신 값 (렌더 전에도). onSubmit 뒤 저장할 값 */
  const currentValues = useCallback(() => live.current.values, []);

  return { states, choicesOf, fieldMessages, messages, scriptErrors, onUserChange, submit, currentValues };
}
