import type { ComponentType } from 'react';
import type { DisplayRecord, RecordValues } from '../../api/table';
import { BrandingPanel } from './BrandingPanel';
import { EmailPanel } from './EmailPanel';
import { JobPanel } from './JobPanel';
import { MailAccountPanel } from './MailAccountPanel';
import { NotificationPanel } from './NotificationPanel';
import { OAuthClientPanel } from './OAuthClientPanel';
import { RemoteInstancePanel } from './RemoteInstancePanel';
import { RequestFormPanel } from './RequestFormPanel';
import { RemoteUpdateSetPanel } from './RemoteUpdateSetPanel';
import { RestTestCollectionPanel } from './RestTestCollectionPanel';
import { ScheduledJobPanel } from './ScheduledJobPanel';
import { ScriptUsagesPanel } from './ScriptUsagesPanel';
import { TableFieldsPanel } from './TableFieldsPanel';
import { UiPagePanel } from './UiPagePanel';
import { UpdateSetPanel } from './UpdateSetPanel';
import { HolidayCalendarPanel } from '../sla/HolidayCalendarPanel';
import { SlaPreviewPanel } from '../sla/SlaPreviewPanel';
import { SlaRecordPanel } from '../sla/SlaRecordPanel';
import { ImportSetPanel } from '../importset/ImportSetPanel';
import { MappingPanel } from '../importset/MappingPanel';

export interface FormExtensionProps {
  table: string;
  sysId: string;
  /** 폼이 읽은 레코드 (`display_value=all`) */
  record: DisplayRecord;
  /** 패널 동작으로 레코드가 바뀌었을 때 폼을 다시 불러온다 */
  onChanged: () => void;
}

/** 폼이 모든 패널에 넘기는 값. 저장하지 않은 수정이 필요한 패널만 `values`를 받는다 */
export interface LiveFormExtensionProps extends FormExtensionProps {
  values: RecordValues;
}

/**
 * 플랫폼 `sys` 테이블 전용 폼 확장 패널 (P-08 §9.2). 앱(`x_`) 테이블은 등록할 수 없다 — 업무 화면은 메타데이터로만 만든다
 * (client/CLAUDE.md). 테이블 이름 분기는 이 레지스트리에만 둔다.
 */
const REGISTRY: Readonly<Record<string, readonly ComponentType<LiveFormExtensionProps>[]>> = {
  sys_db_object: [TableFieldsPanel],
  sys_update_set: [UpdateSetPanel],
  sys_remote_update_set: [RemoteUpdateSetPanel],
  sys_script_include: [ScriptUsagesPanel],
  sys_oauth_client: [OAuthClientPanel],
  sys_remote_instance: [RemoteInstancePanel],
  sys_rest_test_collection: [RestTestCollectionPanel],
  sys_job: [JobPanel],
  sysauto_script: [ScheduledJobPanel],
  sys_email: [EmailPanel],
  sys_email_account: [MailAccountPanel],
  sysevent_email_action: [NotificationPanel],
  sysevent_email_template: [NotificationPanel],
  sys_email_layout: [NotificationPanel],
  sys_holiday_calendar: [HolidayCalendarPanel],
  sys_ui_page: [UiPagePanel],
  sys_branding: [BrandingPanel],
  sys_request_form: [RequestFormPanel],
  sys_sla: [SlaPreviewPanel],
  sys_sla_record: [SlaRecordPanel],
  sys_import_set: [ImportSetPanel],
  sys_import_source: [MappingPanel],
  sys_transform_map: [MappingPanel],
};

export function formExtensions(table: string): readonly ComponentType<LiveFormExtensionProps>[] {
  if (!table.startsWith('sys') || !Object.hasOwn(REGISTRY, table)) return [];
  return REGISTRY[table] ?? [];
}
