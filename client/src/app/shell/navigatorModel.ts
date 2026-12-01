import type { NavApplication, NavModule } from '../../api/navigation';
import { toSafeLink } from '../../shared/url';

/** 렌더링 가능한 모듈만 남긴다. 링크가 안전하지 않은 모듈은 버리고, 이동 가능한 모듈이 없는 애플리케이션은 숨긴다. */
export function visibleApplications(apps: NavApplication[]): NavApplication[] {
  return apps
    .map((app) => ({
      ...app,
      modules: app.modules.filter((m) => m.link_type === 'SEPARATOR' || toSafeLink(m.url) !== null),
    }))
    .filter((app) => app.modules.some((m) => m.link_type !== 'SEPARATOR'));
}

const normalize = (value: string) => value.trim().toLocaleLowerCase();

/**
 * 내비게이터 필터 (P-09 §2.2). 애플리케이션 제목이 일치하면 하위 모듈 전체,
 * 아니면 제목이 일치하는 모듈만 남긴다. 필터 중에는 구분선을 숨긴다.
 */
export function filterApplications(apps: NavApplication[], query: string): NavApplication[] {
  const q = normalize(query);
  if (!q) return apps;
  const result: NavApplication[] = [];
  for (const app of apps) {
    if (app.title.toLocaleLowerCase().includes(q)) {
      result.push(app);
      continue;
    }
    const modules = app.modules.filter((m) => m.link_type !== 'SEPARATOR' && m.title.toLocaleLowerCase().includes(q));
    if (modules.length > 0) result.push({ ...app, modules });
  }
  return result;
}

export interface ModuleMatch {
  module: NavModule;
  application: NavApplication;
}

/** 전역 검색 드롭다운용 모듈 검색 (이동 가능한 모듈만). */
export function searchModules(apps: NavApplication[], query: string, limit = 8): ModuleMatch[] {
  const q = normalize(query);
  if (!q) return [];
  const matches: ModuleMatch[] = [];
  for (const application of apps) {
    for (const module of application.modules) {
      if (module.link_type !== 'SEPARATOR' && module.title.toLocaleLowerCase().includes(q)) {
        matches.push({ module, application });
        if (matches.length >= limit) return matches;
      }
    }
  }
  return matches;
}

export function findModuleByUrl(apps: NavApplication[] | undefined, url: string): NavModule | undefined {
  for (const app of apps ?? []) {
    const found = app.modules.find((m) => m.url === url);
    if (found) return found;
  }
  return undefined;
}

export interface TextPart {
  text: string;
  match: boolean;
}

/** 강조 표시용으로 텍스트를 일치/불일치 조각으로 나눈다 (HTML 삽입 없이 렌더링하기 위함). */
export function splitMatches(text: string, query: string): TextPart[] {
  const q = normalize(query);
  if (!q) return [{ text, match: false }];
  const lower = text.toLocaleLowerCase();
  const parts: TextPart[] = [];
  let index = 0;
  while (index < text.length) {
    const found = lower.indexOf(q, index);
    if (found < 0) break;
    if (found > index) parts.push({ text: text.slice(index, found), match: false });
    parts.push({ text: text.slice(found, found + q.length), match: true });
    index = found + q.length;
  }
  if (index < text.length) parts.push({ text: text.slice(index), match: false });
  return parts;
}
