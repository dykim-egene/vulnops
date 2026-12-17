import { useEffect, useRef, useState } from 'react';
import { t } from '../../shared/i18n';
import { loadMonaco } from '../script/monaco/loadMonaco';
import type { Monaco, ScriptApi } from '../script/monaco/monacoSetup';
import styles from './fields.module.css';
import { asText, type FieldWidgetProps } from './types';
import { CodeField } from './widgets';

/** 서버 구문 오류 메시지 `line L, column C: …` (P-06 422) */
const POSITION = /^line (\d+), column (\d+): (.*)$/s;

type Editor = ReturnType<Monaco['editor']['create']>;

const SCRIPT_APIS: readonly ScriptApi[] = ['client', 'rest', 'event', 'workflow', 'page'];
const editorLanguage = (declared: string | undefined) => (declared === 'html' || declared === 'css' ? declared : 'javascript');

/**
 * script·json 필드: Monaco 편집기 (P-08 §6.3, 지연 로드). 불러오기 전이나 실패하면 고정폭 textarea.
 * script는 `attributes.script_api`로 자동완성 정의를 고르고(없으면 server), `attributes.language`가 html·css면 그 언어로 연다(P-20). 422 줄·열은 편집기 마커로도 표시한다.
 */
export function CodeEditorField(p: FieldWidgetProps) {
  const language = p.info.type === 'json' ? 'json' : editorLanguage(p.info.attributes.language);
  const declared = p.info.attributes.script_api;
  const api: ScriptApi = SCRIPT_APIS.find((a) => a === declared) ?? 'server';
  const host = useRef<HTMLDivElement>(null);
  const editor = useRef<Editor | null>(null);
  const monacoRef = useRef<Monaco | null>(null);
  const [ready, setReady] = useState(false);
  const [failed, setFailed] = useState(false);
  const onChange = useRef(p.onChange);
  const text = asText(p.value);

  useEffect(() => {
    onChange.current = p.onChange;
  });

  // 편집기 생성은 한 번 (값·읽기전용·마커는 아래 효과들로 갱신)
  useEffect(() => {
    let disposed = false;
    loadMonaco()
      .then((m) => {
        if (disposed || !host.current) return;
        const monaco = m.setup();
        if (language === 'javascript') m.selectScriptApi(api);
        const created = monaco.editor.create(host.current, {
          value: text,
          language,
          readOnly: p.readOnly,
          automaticLayout: true,
          minimap: { enabled: false },
          scrollBeyondLastLine: false,
          fontSize: 13,
          tabSize: 2,
          ariaLabel: p.info.label,
        });
        created.onDidChangeModelContent(() => onChange.current(created.getValue()));
        // 같은 화면에 서버·클라이언트 스크립트가 함께 있으면 초점을 받은 편집기의 정의로 바꾼다
        created.onDidFocusEditorText(() => {
          if (language === 'javascript') m.selectScriptApi(api);
        });
        editor.current = created;
        monacoRef.current = monaco;
        setReady(true);
      })
      .catch(() => {
        if (!disposed) setFailed(true);
      });
    return () => {
      disposed = true;
      editor.current?.getModel()?.dispose();
      editor.current?.dispose();
      editor.current = null;
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps -- 마운트 시 1회 생성
  }, []);

  // 외부에서 바뀐 값(다시 불러오기·스크립트 setValue)만 편집기에 반영 (입력 중 커서가 튀지 않게)
  useEffect(() => {
    const e = editor.current;
    if (e && e.getValue() !== text) e.setValue(text);
  }, [text, ready]);

  useEffect(() => {
    editor.current?.updateOptions({ readOnly: p.readOnly });
  }, [p.readOnly, ready]);

  useEffect(() => {
    const e = editor.current;
    const monaco = monacoRef.current;
    const model = e?.getModel();
    if (!monaco || !model) return;
    const m = p.message ? POSITION.exec(p.message) : null;
    monaco.editor.setModelMarkers(
      model,
      'server',
      m
        ? [
            {
              severity: monaco.MarkerSeverity.Error,
              message: m[3] ?? '',
              startLineNumber: Number(m[1]),
              startColumn: Number(m[2]),
              endLineNumber: Number(m[1]),
              endColumn: Number(m[2]) + 1,
            },
          ]
        : [],
    );
  }, [p.message, ready]);

  if (failed) return <CodeField {...p} />;
  return (
    <div className={styles.editorWrap}>
      {api === 'client' && language === 'javascript' && !p.readOnly && <p className={styles.hint}>{t('field.clientScriptWarning')}</p>}
      {!ready && <CodeField {...p} />}
      <div
        ref={host}
        id={ready ? p.id : undefined}
        className={styles.editor}
        hidden={!ready}
        data-field={p.name}
        aria-invalid={p.invalid || undefined}
        aria-describedby={p.describedBy}
      />
      {!ready && <span className={styles.hint}>{t('field.editorLoading')}</span>}
    </div>
  );
}
