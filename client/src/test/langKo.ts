import type { ClientMessages } from '../api/i18n';

interface Pack {
  entries: { table: string; payload: Record<string, unknown> }[];
}

/** 실제로 배포하는 한국어 언어팩 (server/src/main/resources/packages). 문구를 테스트에 복사하지 않는다 */
const packs = Object.values(
  import.meta.glob<Pack>('../../../server/src/main/resources/packages/lang-ko-*.json', { eager: true, import: 'default' }),
);
if (packs.length !== 1) throw new Error(`expected one lang-ko package, found ${packs.length}`);

export const koMessages: Record<string, string> = Object.fromEntries(
  (packs[0]?.entries ?? [])
    .filter((e) => e.table === 'sys_ui_message')
    .map((e) => [String(e.payload.key), String(e.payload.message)]),
);

export const koResult: ClientMessages = {
  language: 'ko',
  languages: [
    { id: 'en', native_name: 'English' },
    { id: 'ko', native_name: '한국어' },
  ],
  messages: koMessages,
};
