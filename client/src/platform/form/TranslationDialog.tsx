import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { createElement, useEffect, useId, useRef, useState } from 'react';
import type { FieldInfo } from '../../api/ui';
import { DEFAULT_DATE_SETTINGS } from '../../shared/format/datetime';
import { t, useI18n } from '../../shared/i18n';
import { SafeHtml } from '../../shared/SafeHtml';
import { widgetFor } from '../fields/registry';
import styles from './form.module.css';
import { isShared, loadTranslations, saveTranslations, type TranslationTarget } from './translations';

/** `sys_translated.label` 길이 */
const SHARED_MAX_LENGTH = 255;

interface Props {
  target: TranslationTarget;
  info: FieldInfo;
  onClose: () => void;
  onSaved: () => void;
}

/** 번역 필드의 언어별 값 편집 (P-19 §7). 폼의 저장과 별개로 번역 레코드를 바로 저장한다. 권한은 서버가 판단한다. */
export function TranslationDialog({ target, info, onClose, onSaved }: Props) {
  const { languages } = useI18n();
  const id = useId();
  const dialog = useRef<HTMLDialogElement>(null);
  const queryClient = useQueryClient();
  const [changes, setChanges] = useState<Record<string, string>>({});
  // 열 때마다 새로 읽는다. 편집 중에 다시 읽어 잠금 기준(sys_mod_count)이 바뀌지 않게 자동 재조회는 하지 않는다
  const queryKey = ['translations', target];
  const saved = useQuery({ queryKey, queryFn: () => loadTranslations(target), gcTime: 0, staleTime: Infinity });
  const save = useMutation({
    mutationFn: async () => {
      if (saved.data) await saveTranslations(target, saved.data, changes);
    },
    onSuccess: onSaved,
    // 앞 언어만 저장됐을 수 있으므로 다시 읽어 이어서 저장할 수 있게 한다
    onError: () => queryClient.invalidateQueries({ queryKey }),
  });

  useEffect(() => {
    const d = dialog.current;
    if (d && !d.open) {
      if (typeof d.showModal === 'function') d.showModal();
      else d.setAttribute('open', '');
    }
  }, []);

  const widgetInfo: FieldInfo = {
    ...info,
    mandatory: false,
    max_length: isShared(target) ? SHARED_MAX_LENGTH : null,
  };
  const widget = widgetFor(widgetInfo);

  return (
    <dialog ref={dialog} className={styles.translations} aria-labelledby={`${id}-title`} onClose={onClose}>
      <form
        noValidate
        onSubmit={(e) => {
          e.preventDefault();
          save.mutate();
        }}
      >
        <h2 id={`${id}-title`}>{t('translate.title', { field: info.label })}</h2>
        <div className={styles.translationRow}>
          <span>{t('translate.original')}</span>
          {info.type === 'translated_html' ? <SafeHtml html={target.original} /> : <span className={styles.original}>{target.original}</span>}
        </div>
        {saved.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
        {saved.isError && <p role="alert">{t('translate.loadFailed')}</p>}
        {saved.data &&
          languages.map((l) => {
            const inputId = `${id}-${l.id}`;
            return (
              <div key={l.id} className={styles.translationRow}>
                <label htmlFor={inputId} lang={l.id}>
                  {l.native_name}
                </label>
                <div>
                  {createElement(widget, {
                    id: inputId,
                    name: l.id,
                    info: widgetInfo,
                    value: changes[l.id] ?? saved.data.get(l.id)?.text ?? '',
                    display: '',
                    readOnly: false,
                    mandatory: false,
                    invalid: false,
                    values: {},
                    dates: DEFAULT_DATE_SETTINGS,
                    onChange: (v) => setChanges((c) => ({ ...c, [l.id]: typeof v === 'string' ? v : '' })),
                  })}
                </div>
              </div>
            );
          })}
        <p className={styles.muted}>
          {t('translate.emptyHelp')} {isShared(target) && t('translate.sharedHelp')}
        </p>
        {save.isError && (
          <p role="alert" className={styles.fieldError}>
            {save.error.message}
          </p>
        )}
        <div className={styles.buttons}>
          <button type="submit" className={styles.primary} disabled={!saved.data || saved.isFetching || save.isPending || Object.keys(changes).length === 0}>
            {save.isPending ? t('translate.saving') : t('translate.save')}
          </button>
          <button type="button" disabled={save.isPending} onClick={onClose}>
            {t('translate.cancel')}
          </button>
        </div>
      </form>
    </dialog>
  );
}
