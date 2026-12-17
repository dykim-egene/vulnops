import * as monaco from 'monaco-editor/editor/editor.api';
// 에디터 기능(contrib)과 그 서비스(registerSingleton)를 첫 에디터 생성 전에 등록한다 (0.57의 editor.all 대체).
// 빠지면 JSON·TS 언어 모드가 지연 로드(jsonMode → internal/common/workers)하며 contrib를 뒤늦게 끌어와,
// 서비스 초기화 뒤 등록된 탓에 두 번째 에디터부터 "depends on UNKNOWN service ICodeLensCache" 등이 난다.
import 'monaco-editor/features/register.all';
import { javascriptDefaults } from 'monaco-editor/language/typescript/monaco.contribution';
import 'monaco-editor/language/json/monaco.contribution';
import 'monaco-editor/languages/definitions/css/register';
import 'monaco-editor/languages/definitions/html/register';
import 'monaco-editor/languages/definitions/javascript/register';
import EditorWorker from 'monaco-editor/editor/editor.worker?worker';
import JsonWorker from 'monaco-editor/language/json/json.worker?worker';
import TsWorker from 'monaco-editor/language/typescript/ts.worker?worker';
import clientLib from '../types/client.d.ts?raw';
import eventLib from '../types/event.d.ts?raw';
import pageLib from '../types/page.d.ts?raw';
import restLib from '../types/rest.d.ts?raw';
import serverLib from '../types/server.d.ts?raw';
import workflowLib from '../types/workflow.d.ts?raw';

/**
 * Monaco 설정 (P-08 §9.3). 지연 로드 청크로만 import한다 (`loadMonaco`). 래퍼 라이브러리 없이 Vite `?worker`로 언어 Worker를 연결한다.
 * Monaco Worker는 같은 출처 파일이라 페이지 CSP `worker-src 'self'`로 동작한다.
 */

/** rest = Scripted REST operation (서버 API + request/response), event = 이벤트 스크립트 액션 (서버 API + event), workflow = 워크플로우 스크립트 스텝 (서버 API + inputs/outputs), page = UI 페이지 스크립트 (page API + DOM) */
export type ScriptApi = 'server' | 'client' | 'rest' | 'event' | 'workflow' | 'page';
export type Monaco = typeof monaco;

const LIBS: Record<ScriptApi, string> = {
  server: serverLib,
  client: clientLib,
  rest: `${serverLib}\n${restLib}`,
  event: `${serverLib}\n${eventLib}`,
  workflow: `${serverLib}\n${workflowLib}`,
  page: pageLib,
};

/** DOM 정의는 UI 페이지에만 준다. 다른 스크립트에는 DOM이 없다 */
const compilerOptions = (dom: boolean) => ({
  target: 99,
  allowNonTsExtensions: true,
  allowJs: true,
  checkJs: false,
  lib: dom ? ['lib.es2022.d.ts', 'lib.dom.d.ts', 'lib.dom.iterable.d.ts'] : ['lib.es2022.d.ts'],
});

let configured = false;

export function setup(): Monaco {
  if (configured) return monaco;
  configured = true;
  (globalThis as unknown as { MonacoEnvironment: unknown }).MonacoEnvironment = {
    getWorker(_id: string, label: string) {
      if (label === 'json') return new JsonWorker();
      if (label === 'typescript' || label === 'javascript') return new TsWorker();
      return new EditorWorker();
    },
  };
  javascriptDefaults.setCompilerOptions(compilerOptions(false));
  // 다른 스크립트·UI Script가 정의한 전역을 알 수 없으므로 의미 검사는 끄고 구문 검사·자동완성만
  javascriptDefaults.setDiagnosticsOptions({ noSemanticValidation: true, noSyntaxValidation: false });
  return monaco;
}

/** 지금 편집하는 스크립트 종류의 API 정의만 남긴다 (서버·클라이언트 전역이 섞이지 않게) */
export function selectScriptApi(api: ScriptApi): void {
  javascriptDefaults.setCompilerOptions(compilerOptions(api === 'page'));
  javascriptDefaults.setExtraLibs([{ content: LIBS[api], filePath: `file:///vulnops-${api}.d.ts` }]);
}
