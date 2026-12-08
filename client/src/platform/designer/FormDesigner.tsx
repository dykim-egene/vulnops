import {
  closestCenter,
  DndContext,
  KeyboardSensor,
  PointerSensor,
  pointerWithin,
  useDraggable,
  useDroppable,
  useSensor,
  useSensors,
  type CollisionDetection,
  type DragEndEvent,
} from '@dnd-kit/core';
import { SortableContext, sortableKeyboardCoordinates, useSortable, verticalListSortingStrategy } from '@dnd-kit/sortable';
import { CSS } from '@dnd-kit/utilities';
import { useQuery, useQueryClient } from '@tanstack/react-query';
import { useMemo, useState, type ReactNode } from 'react';
import { Link, useSearchParams } from 'react-router';
import { ApiError } from '../../api/http';
import { createRecord, queryValues, updateRecord, type FieldValue, type RecordValues } from '../../api/table';
import { fetchDesignerBundle, type FormBundle, type FormLayout } from '../../api/ui';
import { NotFoundPage } from '../../app/pages/pages';
import { usePage } from '../../app/shell/usePage';
import { DEFAULT_DATE_SETTINGS } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { appPaths, isTableName } from '../../shared/url';
import { asObject } from '../admin/jsonDiff';
import { HIDDEN_TYPES } from '../fields/registry';
import { FormSections } from '../form/FormSections';
import { useLeaveGuard } from '../form/useLeaveGuard';
import styles from './designer.module.css';
import {
  addAnnotation,
  addField,
  addRelatedList,
  addSection,
  addSpacer,
  fromLayout,
  locate,
  moveElement,
  moveSection,
  moveToSection,
  moveWithin,
  paletteFields,
  removeElement,
  removeRelatedList,
  removeSection,
  removeUnknownFields,
  toggleSpan,
  toLayout,
  updateSection,
  validateLayout,
  type DesignerElement,
  type DesignerSection,
  type DesignerState,
  type LayoutProblem,
} from './designerModel';
import { NewFieldForm } from './NewFieldForm';

const VIEW_NAME = /^[a-z][a-z0-9_]{0,39}$/;

/** `/app/form-designer?table=&view=` (P-08 §10) */
export function FormDesignerPage() {
  const [params] = useSearchParams();
  const table = params.get('table') ?? undefined;
  const view = params.get('view') ?? '';
  if (!isTableName(table) || (view !== '' && !VIEW_NAME.test(view))) return <NotFoundPage />;
  return <FormDesigner key={`${table}/${view}`} table={table} view={view} />;
}

interface OwnForm {
  sys_id: string;
  sys_mod_count: number;
  layout: FormLayout;
}

function FormDesigner({ table, view }: { table: string; view: string }) {
  usePage(t('designer.title', { table }));
  const bundle = useQuery({ queryKey: ['ui', 'form', table, view, 'designer'], queryFn: () => fetchDesignerBundle(table, view) });
  const resolvedView = bundle.data?.view;
  const viewRow = useQuery({
    queryKey: ['table', 'sys_ui_view', `name=${resolvedView}`, ['sys_id']],
    queryFn: () => queryValues('sys_ui_view', { query: `name=${resolvedView}`, fields: ['sys_id'], limit: 1 }),
    enabled: !!resolvedView,
  });
  const viewId = viewRow.data?.rows[0]?.sys_id;
  const ownQuery = `table=${table}^view=${String(viewId)}`;
  const own = useQuery({
    queryKey: ['table', 'sys_ui_form', ownQuery, ['sys_id', 'sys_mod_count', 'layout']],
    queryFn: () => queryValues('sys_ui_form', { query: ownQuery, fields: ['sys_id', 'sys_mod_count', 'layout'], limit: 1 }),
    enabled: typeof viewId === 'string',
  });
  const [generation, setGeneration] = useState(0);
  // 다시 불러오면 편집기가 새로 만들어지므로 저장 안내는 여기서 들고 넘긴다
  const [notice, setNotice] = useState<Banner>(null);

  const error = bundle.error ?? viewRow.error ?? own.error;
  if (error) {
    return (
      <section className={styles.designer}>
        <h1>{t('designer.title', { table })}</h1>
        <p role="alert">{error instanceof ApiError && error.status === 403 ? t('form.forbidden') : t('designer.loadFailed')}</p>
      </section>
    );
  }
  if (!bundle.data || !own.data || typeof viewId !== 'string') return <p className={styles.muted}>{t('page.loading')}</p>;
  return (
    <DesignerEditor
      key={generation}
      bundle={bundle.data}
      viewId={viewId}
      own={toOwn(own.data.rows[0])}
      notice={notice}
      onReload={(next = null) => {
        setNotice(next);
        void Promise.all([bundle.refetch(), own.refetch()]).then(() => setGeneration((g) => g + 1));
      }}
    />
  );
}

function toOwn(row: RecordValues | undefined): OwnForm | null {
  if (!row) return null;
  const layout = asObject(row.layout);
  if (!layout || !Array.isArray(layout.sections)) return null;
  return { sys_id: String(row.sys_id), sys_mod_count: Number(row.sys_mod_count ?? 0), layout: layout as unknown as FormLayout };
}

/** 드래그 대상 종류별로 충돌 후보를 나눈다: 섹션 ↔ 섹션, 요소·팔레트 ↔ 요소·섹션 영역 */
const collision: CollisionDetection = (args) => {
  const draggingSection = String(args.active.id).startsWith('sec:');
  const scoped = { ...args, droppableContainers: args.droppableContainers.filter((c) => String(c.id).startsWith('sec:') === draggingSection) };
  const hits = pointerWithin(scoped);
  if (hits.length === 0) return closestCenter(scoped);
  // 요소 위가 섹션 영역보다 우선
  return [...hits].sort((a, b) => Number(String(a.id).startsWith('area:')) - Number(String(b.id).startsWith('area:')));
};

interface EditorProps {
  bundle: FormBundle;
  viewId: string;
  own: OwnForm | null;
  notice: Banner;
  onReload: (notice?: Banner) => void;
}

type Banner = { kind: 'error' | 'info'; text: string; conflict?: boolean } | null;

function DesignerEditor({ bundle, viewId, own, notice, onReload }: EditorProps) {
  const queryClient = useQueryClient();
  const [initial] = useState<DesignerState>(() => fromLayout(own?.layout ?? bundle.layout));
  const [state, setState] = useState(initial);
  const [selected, setSelected] = useState<string | null>(null);
  const [target, setTarget] = useState(initial.sections[0]?.id ?? '');
  const [filter, setFilter] = useState('');
  const [preview, setPreview] = useState(false);
  const [newField, setNewField] = useState(false);
  const [banner, setBanner] = useState<Banner>(notice);
  const [problems, setProblems] = useState<LayoutProblem[]>([]);
  const [saving, setSaving] = useState(false);
  const [announce, setAnnounce] = useState('');

  const fieldNames = useMemo(
    () => Object.entries(bundle.fields).filter(([, f]) => !HIDDEN_TYPES.has(f.type)).map(([name]) => name),
    [bundle.fields],
  );
  const known = useMemo(() => new Set(fieldNames), [fieldNames]);
  const palette = paletteFields(state, fieldNames).filter((f) => {
    const q = filter.trim().toLowerCase();
    return q === '' || f.includes(q) || (bundle.fields[f]?.label ?? '').toLowerCase().includes(q);
  });
  const dirty = JSON.stringify(toLayout(state)) !== JSON.stringify(toLayout(initial));
  useLeaveGuard(dirty && !saving);
  const unknownCount = validateLayout(state, known).filter((p) => p.code === 'unknownField').length;
  const targetId = state.sections.some((s) => s.id === target) ? target : (state.sections[0]?.id ?? '');

  const sensors = useSensors(
    useSensor(PointerSensor, { activationConstraint: { distance: 4 } }),
    useSensor(KeyboardSensor, { coordinateGetter: sortableKeyboardCoordinates }),
  );

  const label = (field: string) => bundle.fields[field]?.label ?? field;
  const change = (next: DesignerState, message?: string) => {
    setState(next);
    setProblems([]);
    if (message) setAnnounce(message);
  };

  function onDragEnd({ active, over }: DragEndEvent) {
    if (!over) return;
    const a = String(active.id);
    const o = String(over.id);
    if (a.startsWith('sec:')) {
      if (o.startsWith('sec:')) change(moveSection(state, a.slice(4), state.sections.findIndex((s) => s.id === o.slice(4))));
      return;
    }
    let sectionId: string;
    let index: number;
    if (o.startsWith('area:')) {
      sectionId = o.slice(5);
      index = state.sections.find((s) => s.id === sectionId)?.elements.length ?? 0;
    } else {
      const at = locate(state, o);
      const section = at ? state.sections[at.section] : undefined;
      if (!at || !section) return;
      sectionId = section.id;
      index = at.index;
    }
    if (a.startsWith('pal:')) change(addField(state, sectionId, a.slice(4), index), t('designer.announce.added', { field: label(a.slice(4)) }));
    else if (a !== o) change(moveElement(state, a, sectionId, index));
  }

  async function save() {
    const found = validateLayout(state, known);
    setProblems(found);
    if (found.length > 0) return;
    setSaving(true);
    setBanner(null);
    const layout = toLayout(state) as unknown as Record<string, unknown>;
    try {
      if (own) await updateRecord('sys_ui_form', own.sys_id, { layout }, own.sys_mod_count);
      else await createRecord('sys_ui_form', { table: bundle.table, view: viewId, layout, active: true });
      await queryClient.invalidateQueries({ queryKey: ['ui', 'form', bundle.table] });
      onReload({ kind: 'info', text: t('designer.saved') });
    } catch (e) {
      if (e instanceof ApiError && e.status === 409) setBanner({ kind: 'error', text: t('designer.conflict'), conflict: true });
      else if (e instanceof ApiError && e.errors.length > 0) setBanner({ kind: 'error', text: e.errors.map((x) => x.message).join(' / ') });
      else setBanner({ kind: 'error', text: e instanceof ApiError ? e.message : String(e) });
    } finally {
      setSaving(false);
    }
  }

  const source = bundle.resolved_from;
  const ownSource = source.startsWith(`${bundle.table}/`);

  return (
    <section className={styles.designer} aria-labelledby="designer-title">
      <header className={styles.header}>
        <h1 id="designer-title">{t('designer.title', { table: `${bundle.label} (${bundle.table})` })}</h1>
        <span className={styles.muted}>{t('designer.view', { view: bundle.view })}</span>
        <div className={styles.buttons}>
          <button type="button" className={styles.primary} disabled={saving || !dirty} onClick={() => void save()}>
            {saving ? t('form.saving') : t('form.save')}
          </button>
          <button type="button" aria-pressed={preview} onClick={() => setPreview((p) => !p)}>
            {preview ? t('designer.closePreview') : t('designer.preview')}
          </button>
          <Link to={appPaths.newRecord(bundle.table, bundle.view === 'default' ? '' : bundle.view)}>{t('designer.openForm')}</Link>
        </div>
      </header>
      {!own && source === 'auto' && <p className={styles.note}>{t('designer.autoLayout')}</p>}
      {!own && source !== 'auto' && (
        <p className={styles.note}>{ownSource ? t('designer.otherView', { source }) : t('designer.parentLayout', { source })}</p>
      )}
      {banner && (
        <div role={banner.kind === 'error' ? 'alert' : 'status'} className={banner.kind === 'error' ? styles.error : styles.info}>
          {banner.text}
          {banner.conflict && (
            <button type="button" onClick={() => (!dirty || window.confirm(t('form.reloadConfirm'))) && onReload(null)}>
              {t('form.reload')}
            </button>
          )}
        </div>
      )}
      {unknownCount > 0 && (
        <div role="alert" className={styles.warning}>
          {t('designer.unknownFields', { count: unknownCount })}{' '}
          <button type="button" onClick={() => change(removeUnknownFields(state, known))}>
            {t('designer.removeUnknown')}
          </button>
        </div>
      )}
      {problems.length > 0 && (
        <ul role="alert" className={styles.error}>
          {problems.map((p, i) => (
            <li key={i}>{problemText(p)}</li>
          ))}
        </ul>
      )}
      <p aria-live="polite" className={styles.srOnly}>
        {announce}
      </p>

      {preview ? (
        <Preview bundle={bundle} state={state} />
      ) : (
        <DndContext sensors={sensors} collisionDetection={collision} onDragEnd={onDragEnd}>
          <div className={styles.workspace}>
            <aside className={styles.palette} aria-labelledby="palette-title">
              <h2 id="palette-title">{t('designer.palette')}</h2>
              <label className={styles.stack}>
                {t('designer.filter')}
                <input type="search" value={filter} onChange={(e) => setFilter(e.target.value)} />
              </label>
              <label className={styles.stack}>
                {t('designer.targetSection')}
                <select value={targetId} onChange={(e) => setTarget(e.target.value)}>
                  {state.sections.map((s, i) => (
                    <option key={s.id} value={s.id}>
                      {sectionName(s, i)}
                    </option>
                  ))}
                </select>
              </label>
              <ul className={styles.paletteList}>
                {palette.map((f) => (
                  <PaletteItem
                    key={f}
                    field={f}
                    label={label(f)}
                    onAdd={() => change(addField(state, targetId, f), t('designer.announce.added', { field: label(f) }))}
                  />
                ))}
                {palette.length === 0 && <li className={styles.muted}>{t('designer.paletteEmpty')}</li>}
              </ul>
              <div className={styles.stack}>
                <button type="button" onClick={() => change(addSpacer(state, targetId))}>
                  {t('designer.addSpacer')}
                </button>
                <button
                  type="button"
                  onClick={() => {
                    const text = window.prompt(t('designer.annotationPrompt'));
                    if (text) change(addAnnotation(state, targetId, text));
                  }}
                >
                  {t('designer.addAnnotation')}
                </button>
                <button type="button" aria-expanded={newField} onClick={() => setNewField((v) => !v)}>
                  {t('designer.newField')}
                </button>
              </div>
              {newField && (
                <NewFieldForm
                  table={bundle.table}
                  onCancel={() => setNewField(false)}
                  onCreated={(element) => {
                    setNewField(false);
                    setAnnounce(t('designer.fieldCreated', { field: element }));
                    // 새 필드는 번들을 다시 읽어야 팔레트에 나온다. 편집 중인 레이아웃은 유지한다
                    void queryClient.invalidateQueries({ queryKey: ['ui', 'form', bundle.table] });
                  }}
                />
              )}
            </aside>

            <div className={styles.canvas}>
              <SortableContext items={state.sections.map((s) => `sec:${s.id}`)} strategy={verticalListSortingStrategy}>
                {state.sections.map((s, i) => (
                  <SectionBox
                    key={s.id}
                    section={s}
                    index={i}
                    count={state.sections.length}
                    onMove={(to) => change(moveSection(state, s.id, to), t('designer.announce.sectionMoved', { section: sectionName(s, i), position: to + 1 }))}
                    onRemove={() => {
                      if (s.elements.length === 0 || window.confirm(t('designer.removeSectionConfirm'))) change(removeSection(state, s.id));
                    }}
                    onUpdate={(patch) => change(updateSection(state, s.id, patch))}
                  >
                    <SortableContext items={s.elements.map((el) => el.key)} strategy={verticalListSortingStrategy}>
                      {s.elements.map((el, ei) => (
                        <ElementBox
                          key={el.key}
                          element={el}
                          label={'field' in el ? label(el.field) : el.type === 'spacer' ? t('designer.spacer') : t('designer.annotation')}
                          unknown={'field' in el && !known.has(el.field)}
                          selected={selected === el.key}
                          onSelect={() => setSelected(selected === el.key ? null : el.key)}
                          canUp={ei > 0}
                          canDown={ei < s.elements.length - 1}
                          canPrev={i > 0}
                          canNext={i < state.sections.length - 1}
                          onUp={() => change(moveWithin(state, el.key, -1))}
                          onDown={() => change(moveWithin(state, el.key, 1))}
                          onPrev={() => change(moveToSection(state, el.key, -1))}
                          onNext={() => change(moveToSection(state, el.key, 1))}
                          onSpan={() => change(toggleSpan(state, el.key))}
                          onRemove={() => {
                            setSelected(null);
                            change(removeElement(state, el.key));
                          }}
                        />
                      ))}
                    </SortableContext>
                  </SectionBox>
                ))}
              </SortableContext>
              <button type="button" onClick={() => change(addSection(state))}>
                {t('designer.addSection')}
              </button>
              <RelatedListsEditor state={state} onChange={change} />
            </div>
          </div>
        </DndContext>
      )}
    </section>
  );
}

function sectionName(s: DesignerSection, i: number): string {
  return s.title ? s.title : t('designer.sectionN', { n: i + 1 });
}

function problemText(p: LayoutProblem): string {
  switch (p.code) {
    case 'unknownField':
      return t('designer.problem.unknownField', { field: p.field, path: p.path });
    case 'duplicateField':
      return t('designer.problem.duplicateField', { field: p.field, path: p.path });
    case 'sectionId':
      return t('designer.problem.sectionId', { path: p.path });
    case 'tooMany':
      return t('designer.problem.tooMany', { path: p.path });
  }
}

function PaletteItem({ field, label, onAdd }: { field: string; label: string; onAdd: () => void }) {
  const { attributes, listeners, setNodeRef, transform, isDragging } = useDraggable({ id: `pal:${field}` });
  return (
    <li ref={setNodeRef} className={isDragging ? styles.dragging : styles.paletteItem} style={{ transform: CSS.Translate.toString(transform) }}>
      <button type="button" className={styles.handle} aria-label={t('designer.dragField', { field: label })} {...attributes} {...listeners}>
        ⠿
      </button>
      <span>
        {label} <span className={styles.muted}>{field}</span>
      </span>
      <button type="button" onClick={onAdd} aria-label={t('designer.addFieldTo', { field: label })}>
        {t('designer.add')}
      </button>
    </li>
  );
}

interface SectionProps {
  section: DesignerSection;
  index: number;
  count: number;
  children: ReactNode;
  onMove: (to: number) => void;
  onRemove: () => void;
  onUpdate: (patch: Partial<Pick<DesignerSection, 'title' | 'columns'>>) => void;
}

function SectionBox({ section, index, count, children, onMove, onRemove, onUpdate }: SectionProps) {
  const { attributes, listeners, setNodeRef, transform, transition } = useSortable({ id: `sec:${section.id}` });
  const { setNodeRef: setAreaRef, isOver } = useDroppable({ id: `area:${section.id}` });
  const name = sectionName(section, index);
  return (
    <section
      ref={setNodeRef}
      className={styles.section}
      style={{ transform: CSS.Translate.toString(transform), transition }}
      aria-label={name}
    >
      <div className={styles.sectionHead}>
        <button type="button" className={styles.handle} aria-label={t('designer.dragSection', { section: name })} {...attributes} {...listeners}>
          ⠿
        </button>
        <input
          aria-label={t('designer.sectionTitle', { section: name })}
          placeholder={t('designer.sectionTitlePlaceholder')}
          value={section.title ?? ''}
          maxLength={100}
          onChange={(e) => onUpdate({ title: e.target.value })}
        />
        <select aria-label={t('designer.columns', { section: name })} value={section.columns} onChange={(e) => onUpdate({ columns: e.target.value === '1' ? 1 : 2 })}>
          <option value={1}>{t('designer.oneColumn')}</option>
          <option value={2}>{t('designer.twoColumns')}</option>
        </select>
        <button type="button" disabled={index === 0} onClick={() => onMove(index - 1)} aria-label={t('designer.sectionUp', { section: name })}>
          ↑
        </button>
        <button type="button" disabled={index === count - 1} onClick={() => onMove(index + 1)} aria-label={t('designer.sectionDown', { section: name })}>
          ↓
        </button>
        <button type="button" disabled={count <= 1} onClick={onRemove} aria-label={t('designer.removeSection', { section: name })}>
          ✕
        </button>
      </div>
      <ol ref={setAreaRef} className={`${styles.elements} ${section.columns === 2 ? styles.twoCol : ''} ${isOver ? styles.over : ''}`}>
        {children}
        {section.elements.length === 0 && <li className={styles.muted}>{t('designer.emptySection')}</li>}
      </ol>
    </section>
  );
}

interface ElementProps {
  element: DesignerElement;
  label: string;
  unknown: boolean;
  selected: boolean;
  onSelect: () => void;
  canUp: boolean;
  canDown: boolean;
  canPrev: boolean;
  canNext: boolean;
  onUp: () => void;
  onDown: () => void;
  onPrev: () => void;
  onNext: () => void;
  onSpan: () => void;
  onRemove: () => void;
}

function ElementBox(p: ElementProps) {
  const { attributes, listeners, setNodeRef, transform, transition } = useSortable({ id: p.element.key });
  const sub = 'field' in p.element ? p.element.field : p.element.type === 'annotation' ? p.element.text : '';
  return (
    <li
      ref={setNodeRef}
      className={`${styles.element} ${p.element.span === 'full' ? styles.full : ''} ${p.unknown ? styles.unknown : ''} ${p.selected ? styles.selected : ''}`}
      style={{ transform: CSS.Translate.toString(transform), transition }}
    >
      <button type="button" className={styles.handle} aria-label={t('designer.dragField', { field: p.label })} {...attributes} {...listeners}>
        ⠿
      </button>
      <button type="button" className={styles.elementLabel} aria-pressed={p.selected} onClick={p.onSelect}>
        {p.label} {sub && <span className={styles.muted}>{sub}</span>}
      </button>
      {p.selected && (
        <span className={styles.tools} role="group" aria-label={t('designer.elementTools', { field: p.label })}>
          <button type="button" disabled={!p.canUp} onClick={p.onUp}>
            {t('designer.up')}
          </button>
          <button type="button" disabled={!p.canDown} onClick={p.onDown}>
            {t('designer.down')}
          </button>
          <button type="button" disabled={!p.canPrev} onClick={p.onPrev}>
            {t('designer.prevSection')}
          </button>
          <button type="button" disabled={!p.canNext} onClick={p.onNext}>
            {t('designer.nextSection')}
          </button>
          <button type="button" aria-pressed={p.element.span === 'full'} onClick={p.onSpan}>
            {t('designer.fullWidth')}
          </button>
          <button type="button" onClick={p.onRemove}>
            {t('designer.remove')}
          </button>
        </span>
      )}
    </li>
  );
}

function RelatedListsEditor({ state, onChange }: { state: DesignerState; onChange: (next: DesignerState) => void }) {
  const [table, setTable] = useState('');
  const [field, setField] = useState('');
  const [label, setLabel] = useState('');
  return (
    <section className={styles.related} aria-labelledby="related-title">
      <h2 id="related-title">{t('designer.relatedLists')}</h2>
      <ul>
        {state.related_lists.map((rl, i) => (
          <li key={`${rl.table}.${rl.field}`}>
            {rl.label || rl.table} <span className={styles.muted}>{`${rl.table}.${rl.field}`}</span>{' '}
            <button type="button" onClick={() => onChange(removeRelatedList(state, i))} aria-label={t('designer.removeRelated', { name: rl.label || rl.table })}>
              ✕
            </button>
          </li>
        ))}
      </ul>
      <form
        className={styles.toolbar}
        onSubmit={(e) => {
          e.preventDefault();
          if (!isTableName(table) || !/^[a-z][a-z0-9_]{0,79}$/.test(field)) return;
          onChange(addRelatedList(state, { table, field, label: label.trim(), view: '' }));
          setTable('');
          setField('');
          setLabel('');
        }}
      >
        <input aria-label={t('designer.relatedTable')} placeholder={t('designer.relatedTable')} value={table} onChange={(e) => setTable(e.target.value)} />
        <input aria-label={t('designer.relatedField')} placeholder={t('designer.relatedField')} value={field} onChange={(e) => setField(e.target.value)} />
        <input aria-label={t('designer.relatedLabel')} placeholder={t('designer.relatedLabel')} value={label} onChange={(e) => setLabel(e.target.value)} />
        <button type="submit">{t('designer.addRelated')}</button>
      </form>
    </section>
  );
}

/** 미리보기: 현재 레이아웃을 범용 폼 섹션으로, 새 레코드 모드·저장 없음 (P-08 §10) */
function Preview({ bundle, state }: { bundle: FormBundle; state: DesignerState }) {
  const [values, setValues] = useState<Record<string, FieldValue>>({});
  const previewBundle = useMemo(() => ({ ...bundle, layout: toLayout(state) }), [bundle, state]);
  return (
    <div className={styles.preview} aria-label={t('designer.preview')}>
      <p className={styles.muted}>{t('designer.previewNote')}</p>
      <FormSections
        bundle={previewBundle}
        values={values}
        displays={{}}
        errors={{}}
        readOnlyForm={false}
        dates={DEFAULT_DATE_SETTINGS}
        onChange={(name, value) => setValues((v) => ({ ...v, [name]: value }))}
      />
    </div>
  );
}
