import { ko } from './ko';

export type MessageKey = keyof typeof ko;
type Params = Record<string, string | number>;

const messages: Record<MessageKey, string> = ko;

/** 메시지 키를 현재 언어(ko) 문구로 바꾼다. 다국어 전환은 P-17에서 추가. */
export function t(key: MessageKey, params?: Params): string {
  const message = messages[key];
  if (!params) return message;
  return message.replace(/\{(\w+)\}/g, (match, name: string) => {
    const value = params[name];
    return value === undefined ? match : String(value);
  });
}
