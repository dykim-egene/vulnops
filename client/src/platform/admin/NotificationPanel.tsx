import { useMutation, useQuery } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { ApiError } from '../../api/http';
import {
  getNotificationVariables,
  previewNotification,
  type NotificationPreview,
  type NotificationVariable,
} from '../../api/notifications';
import { rawValue, type FieldValue } from '../../api/table';
import type { FieldInfo } from '../../api/ui';
import { ReferenceField } from '../fields/ReferenceField';
import { DEFAULT_DATE_SETTINGS } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { SafeHtml } from '../../shared/SafeHtml';
import styles from './admin.module.css';
import type { FormExtensionProps } from './formExtensions';

const NOTIFICATION = 'sysevent_email_action';
const LAYOUT = 'sys_email_layout';

const text = (v: FieldValue): string => (v === null || v === undefined ? '' : String(v));

/** 선언한 변수 이름. JSON이 잘못됐으면 빈 목록 (저장할 때 서버가 거부한다) */
export function declaredVariables(json: string): string[] {
  if (json.trim() === '') return [];
  try {
    const parsed: unknown = JSON.parse(json);
    if (!Array.isArray(parsed)) return [];
    return parsed.flatMap((v: unknown) =>
      typeof v === 'object' && v !== null && 'name' in v && typeof v.name === 'string' ? [v.name] : [],
    );
  } catch {
    return [];
  }
}

/** 미리보기에서 레코드·사용자를 고르는 참조 입력 */
function referenceInfo(table: string, display: string | null, label: string): FieldInfo {
  return {
    label,
    type: 'reference',
    mandatory: false,
    read_only: false,
    max_length: null,
    choices: null,
    reference: table,
    reference_display: display,
    attributes: {},
    default_value: null,
    auto_number: false,
    can_read: true,
    can_write: true,
  };
}

function Picker({ info, value, onChange }: { info: FieldInfo; value: string; onChange: (v: string) => void }) {
  const id = useId();
  return (
    <label className={styles.field} htmlFor={id}>
      <span>{info.label}</span>
      <ReferenceField
        id={id}
        name={id}
        info={info}
        value={value}
        display=""
        readOnly={false}
        mandatory={false}
        invalid={false}
        values={{}}
        dates={DEFAULT_DATE_SETTINGS}
        onChange={(v) => onChange(text(v))}
      />
    </label>
  );
}

/**
 * 알림·템플릿·레이아웃: 쓸 수 있는 변수와 미리보기 (P-12 §B.8). 저장한 값으로 계산한다. 변수를 누르면 복사되고 편집기에 붙여 넣는다.
 */
export function NotificationPanel({ table, sysId, record }: FormExtensionProps) {
  const layout = table === LAYOUT;
  const tableName = text(rawValue(record.table_name));
  const sendWhen = table === NOTIFICATION ? text(rawValue(record.send_when)) : '';
  const declared = table === NOTIFICATION ? declaredVariables(text(rawValue(record.variables))) : [];
  const vars = useQuery({
    queryKey: ['notification-variables', tableName, sendWhen, declared, layout],
    queryFn: () => getNotificationVariables({ table: tableName, sendWhen, variables: declared, layout }),
  });
  const [filter, setFilter] = useState('');
  const [copied, setCopied] = useState<string | null>(null);
  const [recipient, setRecipient] = useState('');
  const [document, setDocument] = useState('');
  const preview = useMutation({
    mutationFn: () =>
      previewNotification({
        ...(table === NOTIFICATION ? { notification: sysId } : { template: sysId }),
        ...(document ? { document } : {}),
        recipient,
      }),
  });

  const copy = (v: NotificationVariable) => {
    void navigator.clipboard?.writeText(v.variable).then(
      () => setCopied(v.variable),
      () => setCopied(null),
    );
  };
  const needle = filter.trim().toLowerCase();
  const shown = (vars.data?.variables ?? []).filter(
    (v) => needle === '' || v.variable.toLowerCase().includes(needle) || v.label.toLowerCase().includes(needle),
  );

  return (
    <section className={styles.panel} aria-labelledby="notification-panel">
      <h2 id="notification-panel">{t('admin.notification.variables')}</h2>
      <p className={styles.muted}>{t('admin.notification.variablesHint')}</p>
      {vars.isError && <p role="alert">{t('admin.loadFailed')}</p>}
      <input
        type="search"
        aria-label={t('admin.notification.filter')}
        placeholder={t('admin.notification.filter')}
        value={filter}
        onChange={(e) => setFilter(e.target.value)}
      />
      <ul className={styles.variableList}>
        {shown.map((v) => (
          <li key={v.variable}>
            <button type="button" onClick={() => copy(v)} title={t('admin.notification.copy')}>
              <code>{v.variable}</code>
            </button>{' '}
            <span className={styles.muted}>{v.label}</span>
          </li>
        ))}
      </ul>
      {copied && (
        <p role="status" className={styles.muted}>
          {t('admin.notification.copied', { variable: copied })}
        </p>
      )}

      {!layout && (
        <>
          <h2>{t('admin.notification.preview')}</h2>
          <p className={styles.muted}>{t('admin.notification.previewHint')}</p>
          <Picker
            info={referenceInfo('sys_user', 'name', t('admin.notification.recipient'))}
            value={recipient}
            onChange={setRecipient}
          />
          {vars.data?.table && (
            <Picker
              info={referenceInfo(vars.data.table, vars.data.displayField, t('admin.notification.record'))}
              value={document}
              onChange={setDocument}
            />
          )}
          <div className={styles.toolbar}>
            <button type="button" disabled={!recipient || preview.isPending} onClick={() => preview.mutate()}>
              {t('admin.notification.showPreview')}
            </button>
          </div>
          {preview.error && (
            <p role="alert" className={styles.error}>
              {preview.error instanceof ApiError ? preview.error.message : String(preview.error)}
            </p>
          )}
          {preview.data && <PreviewView preview={preview.data} />}
        </>
      )}
    </section>
  );
}

function PreviewView({ preview }: { preview: NotificationPreview }) {
  if (preview.skipped) return <p role="status">{t('admin.notification.noAccess')}</p>;
  return (
    <div className={styles.preview} data-testid="notification-preview">
      <p>
        <strong>{t('admin.notification.subject')}</strong> {preview.subject}
      </p>
      <SafeHtml html={preview.html ?? ''} />
      <details>
        <summary>{t('admin.notification.textBody')}</summary>
        <pre>{preview.text}</pre>
      </details>
    </div>
  );
}
