import { createRecord, deleteRecord, queryValues, runSerialized, updateRecord, type RecordValues } from '../../api/table';

/** 리스트 개인 설정(`sys_ui_list_user`)·뷰 기본값(`sys_ui_list`) 저장 (P-09 §7.3·§7.4) */

const PERSONAL = 'sys_ui_list_user';
const VIEW_DEFAULT = 'sys_ui_list';

async function findId(table: string, query: string): Promise<string | null> {
  const page = await queryValues(table, { query, fields: ['sys_id'], limit: 1 });
  const id = page.rows[0]?.sys_id;
  return typeof id === 'string' ? id : null;
}

function upsert(table: string, query: string, create: RecordValues, changes: RecordValues): Promise<void> {
  return runSerialized(`${table}:${query}`, async () => {
    const id = await findId(table, query);
    if (id) await updateRecord(table, id, changes);
    else await createRecord(table, { ...create, ...changes });
  });
}

/** 개인 설정 저장. 서버가 user를 현재 사용자로 강제하므로 조회만 user 조건을 쓴다 */
export function savePersonal(userSysId: string, table: string, viewSysId: string, changes: { columns?: { field: string }[]; page_size?: number }) {
  return upsert(PERSONAL, `user=${userSysId}^table=${table}^view=${viewSysId}`, { table, view: viewSysId }, changes);
}

/** 개인 설정 초기화 = 레코드 삭제 */
export function resetPersonal(userSysId: string, table: string, viewSysId: string): Promise<void> {
  const query = `user=${userSysId}^table=${table}^view=${viewSysId}`;
  return runSerialized(`${PERSONAL}:${query}`, async () => {
    const id = await findId(PERSONAL, query);
    if (id) await deleteRecord(PERSONAL, id);
  });
}

/** admin: 뷰 기본 컬럼 저장 (Update Set에 캡처됨) */
export function saveViewDefault(table: string, viewSysId: string, columns: { field: string }[]) {
  return upsert(VIEW_DEFAULT, `table=${table}^view=${viewSysId}`, { table, view: viewSysId }, { columns });
}
