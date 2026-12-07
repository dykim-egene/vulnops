import type { Language } from '../shared/i18n';
import { apiFetch } from './http';

export interface ClientMessages {
  language: string;
  languages: Language[];
  messages: Record<string, string>;
}

/** 로그인한 사용자 언어의 화면 문구 (P-19 §4). 언어는 서버가 정하므로 파라미터가 없다 */
export function fetchMessages(): Promise<ClientMessages> {
  return apiFetch<ClientMessages>('/api/v1/i18n/messages');
}
