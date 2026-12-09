import { useMutation } from '@tanstack/react-query';
import { useId, useState } from 'react';
import { requestApproval, type ApprovalDocument, type ApprovalTemplateOption } from '../../api/approval';
import { ApiError } from '../../api/http';
import type { FieldInfo } from '../../api/ui';
import { DEFAULT_DATE_SETTINGS } from '../../shared/format/datetime';
import { t } from '../../shared/i18n';
import { ReferenceField } from '../fields/ReferenceField';
import styles from './approval.module.css';

interface Picked {
  sysId: string;
  name: string;
}

const USER_FIELD: FieldInfo = {
  label: '',
  type: 'reference',
  mandatory: false,
  read_only: false,
  max_length: null,
  choices: null,
  reference: 'sys_user',
  reference_display: 'name',
  attributes: {},
  default_value: null,
  auto_number: false,
  can_read: true,
  can_write: true,
};

/**
 * 결재 요청 (P-23 §7·§13). 양식을 고르고, 양식이 "요청할 때 선택"으로 둔 차수에는 결재자를 고른다. 결재자 검증(읽기 권한, 요청자 제외)은 서버가
 * 한다.
 */
export function RequestDialog({
  table,
  sysId,
  templates,
  onClose,
  onRequested,
}: {
  table: string;
  sysId: string;
  templates: ApprovalTemplateOption[];
  onClose: () => void;
  onRequested: (doc: ApprovalDocument) => void;
}) {
  const titleId = useId();
  const [templateId, setTemplateId] = useState(templates[0]?.sysId ?? '');
  const [chosen, setChosen] = useState<Record<number, Picked[]>>({});
  const template = templates.find((x) => x.sysId === templateId);
  const missing = (template?.choose ?? []).filter((o) => (chosen[o] ?? []).length === 0);
  const submit = useMutation({
    mutationFn: () =>
      requestApproval({
        template: templateId,
        table,
        document: sysId,
        approvers: Object.fromEntries(
          (template?.choose ?? []).map((o) => [o, (chosen[o] ?? []).map((p) => p.sysId)]),
        ),
      }),
    onSuccess: onRequested,
  });

  return (
    <div className={styles.backdrop}>
    <div role="dialog" aria-modal="true" aria-labelledby={titleId} className={styles.dialog}>
      <h2 id={titleId}>{t('approval.request')}</h2>
      <label>
        {t('approval.template')}{' '}
        <select
          value={templateId}
          onChange={(e) => {
            setTemplateId(e.target.value);
            setChosen({});
          }}
        >
          {templates.map((x) => (
            <option key={x.sysId} value={x.sysId}>
              {x.name}
            </option>
          ))}
        </select>
      </label>
      {template?.description && <p className={styles.muted}>{template.description}</p>}
      {(template?.choose ?? []).map((order) => (
        <ChooseApprovers
          key={`${templateId}:${order}`}
          order={order}
          picked={chosen[order] ?? []}
          onChange={(list) => setChosen((c) => ({ ...c, [order]: list }))}
        />
      ))}
      {submit.error && <p role="alert">{submit.error instanceof ApiError ? submit.error.message : String(submit.error)}</p>}
      <div className={styles.buttons}>
        <button
          type="button"
          className={styles.primary}
          disabled={!template || missing.length > 0 || submit.isPending}
          onClick={() => submit.mutate()}
        >
          {t('approval.submit')}
        </button>
        <button type="button" onClick={onClose}>
          {t('approval.cancel')}
        </button>
      </div>
    </div>
    </div>
  );
}

function ChooseApprovers({
  order,
  picked,
  onChange,
}: {
  order: number;
  picked: Picked[];
  onChange: (list: Picked[]) => void;
}) {
  const id = useId();
  const label = t('approval.chooseApprovers', { n: order });
  return (
    <div>
      <label htmlFor={id}>{label}</label>
      {picked.length > 0 && (
        <ul className={styles.chips}>
          {picked.map((p) => (
            <li key={p.sysId}>
              {p.name}{' '}
              <button
                type="button"
                aria-label={t('approval.removeApprover', { name: p.name })}
                onClick={() => onChange(picked.filter((x) => x.sysId !== p.sysId))}
              >
                ×
              </button>
            </li>
          ))}
        </ul>
      )}
      <ReferenceField
        id={id}
        name={`approvers-${order}`}
        info={{ ...USER_FIELD, label }}
        value=""
        display=""
        readOnly={false}
        mandatory
        invalid={false}
        values={{}}
        dates={DEFAULT_DATE_SETTINGS}
        onChange={(value, display) => {
          const sysId = typeof value === 'string' ? value : '';
          if (sysId && !picked.some((p) => p.sysId === sysId)) onChange([...picked, { sysId, name: display ?? sysId }]);
        }}
      />
    </div>
  );
}
