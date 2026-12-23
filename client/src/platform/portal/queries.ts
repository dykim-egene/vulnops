import { useQuery } from '@tanstack/react-query';
import { fetchFormDefinition, fetchMyRequests, fetchPortalForms, fetchPortalHome, fetchRequestDetail, type RequestState } from '../../api/portal';
import { useI18n } from '../../shared/i18n';

/** 포털 쿼리 키. 문구가 사용자 언어로 오므로 언어를 키에 넣는다. 제출하면 `portalKeys.all`을 무효화한다 */
export const portalKeys = {
  all: ['portal'] as const,
  home: (lang: string) => ['portal', 'home', lang] as const,
  forms: (lang: string, category: string) => ['portal', 'forms', lang, category] as const,
  form: (lang: string, formId: string) => ['portal', 'form', lang, formId] as const,
  requests: (lang: string, state: RequestState, offset: number) => ['portal', 'requests', lang, state, offset] as const,
  request: (lang: string, table: string, sysId: string) => ['portal', 'request', lang, table, sysId] as const,
};

export function usePortalHome() {
  const { language } = useI18n();
  return useQuery({ queryKey: portalKeys.home(language), queryFn: fetchPortalHome });
}

export function usePortalForms(category: string) {
  const { language } = useI18n();
  return useQuery({ queryKey: portalKeys.forms(language, category), queryFn: () => fetchPortalForms(category) });
}

export function useFormDefinition(formId: string) {
  const { language } = useI18n();
  // 작성 중에 다시 받으면 입력을 덮어쓸 수 있으므로 자동 재조회하지 않는다
  return useQuery({ queryKey: portalKeys.form(language, formId), queryFn: () => fetchFormDefinition(formId), staleTime: Infinity, retry: false });
}

export function useMyRequests(state: RequestState, offset: number) {
  const { language } = useI18n();
  return useQuery({ queryKey: portalKeys.requests(language, state, offset), queryFn: () => fetchMyRequests(state, offset) });
}

export function useRequestDetail(table: string, sysId: string) {
  const { language } = useI18n();
  return useQuery({ queryKey: portalKeys.request(language, table, sysId), queryFn: () => fetchRequestDetail(table, sysId), retry: false, enabled: !!table && !!sysId });
}
