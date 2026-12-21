import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useId, useState, type DragEvent } from 'react';
import { useSearchParams } from 'react-router';
import { fetchImportSources, importKeys, uploadImport } from '../../api/importSet';
import { usePage } from '../../app/shell/usePage';
import { t } from '../../shared/i18n';
import { ImportActions, useImportSet } from './ImportActions';
import { errorText } from './importText';
import styles from './importset.module.css';

/** 화면에서 먼저 막는 크기. 서버 상한(`vulnops.import.max_file_mb`)과 같다 */
export const MAX_FILE_MB = 25;

/**
 * `/app/data-import` — 정의 선택 → 파일 → 읽은 행 → 미리 실행 → 실행 → 진행률·결과 (P-14 §10).
 * 올린 가져오기는 `?set=`으로 다시 열 수 있고, 화면을 닫아도 실행은 계속된다.
 */
export function DataImportPage() {
  const title = usePage(t('import.page.title'));
  const [params, setParams] = useSearchParams();
  const setId = params.get('set');
  const set = useImportSet(setId);

  return (
    <section className={styles.page}>
      <h1>{title}</h1>
      {setId === null ? (
        <UploadStep onUploaded={(id) => setParams({ set: id })} />
      ) : (
        <>
          <div className={styles.toolbar}>
            <button type="button" onClick={() => setParams({})}>
              {t('import.another')}
            </button>
          </div>
          {set.isError && (
            <p role="alert" className={styles.bad}>
              {errorText(set.error)}
            </p>
          )}
          {set.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
          {set.data && <ImportActions set={set.data} />}
        </>
      )}
    </section>
  );
}

function UploadStep({ onUploaded }: { onUploaded: (id: string) => void }) {
  const id = useId();
  const queryClient = useQueryClient();
  const sources = useQuery({ queryKey: importKeys.sources, queryFn: fetchImportSources });
  const [source, setSource] = useState('');
  const [file, setFile] = useState<File | null>(null);
  const [dragging, setDragging] = useState(false);
  const tooLarge = file !== null && file.size > MAX_FILE_MB * 1024 * 1024;
  const upload = useMutation({
    mutationFn: () => uploadImport(source, file as File),
    onSuccess: (set) => {
      queryClient.setQueryData(importKeys.set(set.sys_id), set);
      onUploaded(set.sys_id);
    },
  });

  if (sources.isError)
    return (
      <p role="alert" className={styles.bad}>
        {errorText(sources.error)}
      </p>
    );
  if (!sources.data) return <p className={styles.muted}>{t('page.loading')}</p>;
  if (sources.data.length === 0) return <p>{t('import.noSources')}</p>;

  const chosen = sources.data.find((s) => s.api_name === source);
  const drop = (e: DragEvent) => {
    e.preventDefault();
    setDragging(false);
    const f = e.dataTransfer.files[0];
    if (f) setFile(f);
  };

  return (
    <form
      className={styles.steps}
      onSubmit={(e) => {
        e.preventDefault();
        upload.mutate();
      }}
    >
      <div>
        <label htmlFor={`${id}-source`}>{t('import.source')}</label>{' '}
        <select id={`${id}-source`} value={source} onChange={(e) => setSource(e.target.value)}>
          <option value="">{t('import.chooseSource')}</option>
          {sources.data.map((s) => (
            <option key={s.api_name} value={s.api_name}>
              {s.name} ({s.format.toUpperCase()})
            </option>
          ))}
        </select>
        {chosen?.description && <p className={styles.muted}>{chosen.description}</p>}
      </div>
      <div
        className={dragging ? `${styles.drop} ${styles.dropActive}` : styles.drop}
        onDragOver={(e) => {
          e.preventDefault();
          setDragging(true);
        }}
        onDragLeave={() => setDragging(false)}
        onDrop={drop}
      >
        <label htmlFor={`${id}-file`}>{t('import.file', { mb: MAX_FILE_MB })}</label>
        <input id={`${id}-file`} type="file" accept=".csv,.txt,.xml,.nessus,.json" onChange={(e) => setFile(e.target.files?.[0] ?? null)} />
        {file && <span>{t('import.fileChosen', { name: file.name, kb: Math.ceil(file.size / 1024) })}</span>}
      </div>
      {tooLarge && (
        <p role="alert" className={styles.bad}>
          {t('import.tooLarge', { mb: MAX_FILE_MB })}
        </p>
      )}
      {upload.isError && (
        <p role="alert" className={styles.bad}>
          {errorText(upload.error)}
        </p>
      )}
      <div className={styles.toolbar}>
        <button type="submit" disabled={!source || !file || tooLarge || upload.isPending}>
          {upload.isPending ? t('import.uploading') : t('import.upload')}
        </button>
        <span className={styles.muted}>{t('import.uploadNote')}</span>
      </div>
    </form>
  );
}
