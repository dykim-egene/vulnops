import { useEffect, useLayoutEffect, useRef } from 'react';
import { EditorContent, useEditor, useEditorState, type Editor } from '@tiptap/react';
import StarterKit from '@tiptap/starter-kit';
import { TableKit } from '@tiptap/extension-table';
import { t } from '../../../shared/i18n';
import type { MessageKey } from '../../../shared/i18n';
import styles from './richtext.module.css';

/** 링크 허용 스킴 — 서버 HtmlSanitizer(P-08 §6.6)와 같다 */
const SAFE_URL = /^(https?:|mailto:)/i;
export const LINK_REL = 'noopener noreferrer nofollow';
/** 입력 중 폼 값 반영 간격 (Client Script onChange 빈도 제한, §6.5) */
export const CHANGE_DELAY_MS = 300;

export interface RichTextEditorProps {
  id: string;
  value: string;
  invalid?: boolean;
  mandatory?: boolean;
  describedBy?: string;
  onChange: (html: string) => void;
}

/**
 * html 필드 리치 텍스트 편집기 (P-08 §6.5, Tiptap 3). 허용 요소는 편집기 스키마로 제한되어, 붙여넣은 이미지·스크립트·허용 밖 서식은
 * 문서에 들어오지 않는다. 값은 HTML 문자열이고 빈 문서는 ''이다. 서버도 저장 시 같은 허용 목록으로 정리한다.
 */
export default function RichTextEditor(p: RichTextEditorProps) {
  const onChange = useRef(p.onChange);
  useLayoutEffect(() => {
    onChange.current = p.onChange;
  });
  /** 마지막으로 폼에 알린 값 — 외부 변경(Client Script setValue 등)과 구분 */
  const emitted = useRef(p.value);
  const pending = useRef<string | null>(null);
  const timer = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const aria = useRef({ invalid: p.invalid, mandatory: p.mandatory, describedBy: p.describedBy });

  const flush = () => {
    clearTimeout(timer.current);
    if (pending.current === null) return;
    const html = pending.current;
    pending.current = null;
    emitted.current = html;
    onChange.current(html);
  };

  const editor = useEditor({
    extensions: [
      StarterKit.configure({
        heading: { levels: [2, 3, 4] },
        // 문서 끝 빈 문단 자동 추가는 저장 값에 `<p></p>`를 남긴다
        trailingNode: false,
        link: {
          openOnClick: false,
          autolink: true,
          protocols: ['mailto'],
          isAllowedUri: (url) => SAFE_URL.test(url),
          HTMLAttributes: { rel: LINK_REL, target: '_blank' },
        },
      }),
      TableKit.configure({ table: { resizable: false } }),
    ],
    content: p.value,
    editorProps: {
      // 함수로 주면 ProseMirror가 뷰를 갱신할 때마다 다시 읽는다 (마운트 전 view 접근 없이 상태 반영)
      attributes: () => {
        const a = aria.current;
        const out: Record<string, string> = {
          id: p.id,
          role: 'textbox',
          'aria-multiline': 'true',
          class: styles.content ?? '',
        };
        if (a.invalid) out['aria-invalid'] = 'true';
        if (a.mandatory) out['aria-required'] = 'true';
        if (a.describedBy) out['aria-describedby'] = a.describedBy;
        return out;
      },
    },
    onUpdate: ({ editor: e }) => {
      pending.current = e.isEmpty ? '' : e.getHTML();
      clearTimeout(timer.current);
      timer.current = setTimeout(flush, CHANGE_DELAY_MS);
    },
    onBlur: flush,
  });

  // 접근성 속성은 상태에 따라 바뀐다 — 빈 트랜잭션으로 뷰 속성을 다시 그린다(문서 변경 없음 → onUpdate 없음)
  useEffect(() => {
    aria.current = { invalid: p.invalid, mandatory: p.mandatory, describedBy: p.describedBy };
    if (editor && editor.isInitialized && !editor.isDestroyed) editor.view.dispatch(editor.state.tr);
  }, [editor, p.invalid, p.mandatory, p.describedBy]);

  // 외부에서 바뀐 값(Client Script setValue, 다시 불러오기)을 편집기에 반영
  useEffect(() => {
    if (!editor || editor.isDestroyed || p.value === emitted.current) return;
    emitted.current = p.value;
    pending.current = null;
    clearTimeout(timer.current);
    const current = editor.isEmpty ? '' : editor.getHTML();
    if (current !== p.value) editor.commands.setContent(p.value, { emitUpdate: false });
  }, [editor, p.value]);

  // 언마운트(읽기 전용 전환·화면 이동) 전에 남은 입력을 반영
  useEffect(() => () => flush(), []);

  return (
    <div className={`${styles.wrap} ${p.invalid ? styles.invalid : ''}`}>
      {editor && <Toolbar editor={editor} />}
      <EditorContent editor={editor} />
    </div>
  );
}

interface Tool {
  key: string;
  /** 기호 (언어와 무관) 또는 번역할 짧은 이름 */
  label?: string;
  labelKey?: MessageKey;
  title: MessageKey;
  run: (e: Editor) => void;
  active?: (e: Editor) => boolean;
}

const TOOLS: Tool[][] = [
  [
    { key: 'h2', label: 'H2', title: 'richText.heading2', run: (e) => e.chain().focus().toggleHeading({ level: 2 }).run(), active: (e) => e.isActive('heading', { level: 2 }) },
    { key: 'h3', label: 'H3', title: 'richText.heading3', run: (e) => e.chain().focus().toggleHeading({ level: 3 }).run(), active: (e) => e.isActive('heading', { level: 3 }) },
  ],
  [
    { key: 'bold', label: 'B', title: 'richText.bold', run: (e) => e.chain().focus().toggleBold().run(), active: (e) => e.isActive('bold') },
    { key: 'italic', label: 'I', title: 'richText.italic', run: (e) => e.chain().focus().toggleItalic().run(), active: (e) => e.isActive('italic') },
    { key: 'underline', label: 'U', title: 'richText.underline', run: (e) => e.chain().focus().toggleUnderline().run(), active: (e) => e.isActive('underline') },
    { key: 'strike', label: 'S', title: 'richText.strike', run: (e) => e.chain().focus().toggleStrike().run(), active: (e) => e.isActive('strike') },
    { key: 'code', label: '</>', title: 'richText.code', run: (e) => e.chain().focus().toggleCode().run(), active: (e) => e.isActive('code') },
  ],
  [
    { key: 'bullet', label: '•', title: 'richText.bulletList', run: (e) => e.chain().focus().toggleBulletList().run(), active: (e) => e.isActive('bulletList') },
    { key: 'ordered', label: '1.', title: 'richText.orderedList', run: (e) => e.chain().focus().toggleOrderedList().run(), active: (e) => e.isActive('orderedList') },
    { key: 'quote', label: '❝', title: 'richText.blockquote', run: (e) => e.chain().focus().toggleBlockquote().run(), active: (e) => e.isActive('blockquote') },
    { key: 'codeBlock', label: '{ }', title: 'richText.codeBlock', run: (e) => e.chain().focus().toggleCodeBlock().run(), active: (e) => e.isActive('codeBlock') },
    { key: 'hr', label: '―', title: 'richText.horizontalRule', run: (e) => e.chain().focus().setHorizontalRule().run() },
  ],
  [
    { key: 'link', label: '🔗', title: 'richText.link', run: editLink, active: (e) => e.isActive('link') },
    { key: 'table', label: '▦', title: 'richText.table', run: (e) => e.chain().focus().insertTable({ rows: 3, cols: 3, withHeaderRow: true }).run() },
    { key: 'clear', label: 'Tx', title: 'richText.clearFormat', run: (e) => e.chain().focus().unsetAllMarks().clearNodes().run() },
  ],
];

const TABLE_TOOLS: Tool[] = [
  { key: 'rowAfter', labelKey: 'richText.addRowShort', title: 'richText.addRow', run: (e) => e.chain().focus().addRowAfter().run() },
  { key: 'colAfter', labelKey: 'richText.addColumnShort', title: 'richText.addColumn', run: (e) => e.chain().focus().addColumnAfter().run() },
  { key: 'rowDel', labelKey: 'richText.deleteRowShort', title: 'richText.deleteRow', run: (e) => e.chain().focus().deleteRow().run() },
  { key: 'colDel', labelKey: 'richText.deleteColumnShort', title: 'richText.deleteColumn', run: (e) => e.chain().focus().deleteColumn().run() },
  { key: 'tableDel', labelKey: 'richText.deleteTableShort', title: 'richText.deleteTable', run: (e) => e.chain().focus().deleteTable().run() },
];

/** 링크 추가·수정·제거. 빈 값이면 제거, 허용 밖 스킴은 거절 */
function editLink(e: Editor) {
  const previous = (e.getAttributes('link').href as string | undefined) ?? '';
  const input = window.prompt(t('richText.linkPrompt'), previous);
  if (input === null) return;
  const url = input.trim();
  if (url === '') {
    e.chain().focus().extendMarkRange('link').unsetLink().run();
    return;
  }
  if (!SAFE_URL.test(url)) {
    window.alert(t('richText.linkInvalid'));
    return;
  }
  e.chain().focus().extendMarkRange('link').setLink({ href: url }).run();
}

function Toolbar({ editor }: { editor: Editor }) {
  const state = useEditorState({
    editor,
    selector: ({ editor: e }) => ({
      active: Object.fromEntries(TOOLS.flat().map((tool) => [tool.key, tool.active?.(e) ?? false])),
      inTable: e.isActive('table'),
    }),
  });
  const button = (tool: Tool) => (
    <button
      key={tool.key}
      type="button"
      className={styles.tool}
      aria-label={t(tool.title)}
      title={t(tool.title)}
      aria-pressed={tool.active ? Boolean(state.active[tool.key]) : undefined}
      onMouseDown={(ev) => ev.preventDefault()}
      onClick={() => tool.run(editor)}
    >
      {tool.labelKey ? t(tool.labelKey) : tool.label}
    </button>
  );
  return (
    <div className={styles.toolbar} role="toolbar" aria-label={t('richText.toolbar')}>
      {TOOLS.map((group, i) => (
        <div key={i} className={styles.group}>
          {group.map(button)}
        </div>
      ))}
      {state.inTable && <div className={styles.group}>{TABLE_TOOLS.map(button)}</div>}
    </div>
  );
}
