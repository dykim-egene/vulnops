/** monaco-editor가 타입을 주지 않는 모듈에서 쓰는 부분만 선언한다. `monaco.typescript`·`monaco.languages.typescript`는 이 진입점에 없다 */
declare module 'monaco-editor/language/typescript/monaco.contribution' {
  interface LanguageServiceDefaults {
    setExtraLibs(libs: { content: string; filePath?: string }[]): void;
    setCompilerOptions(options: Record<string, unknown>): void;
    setDiagnosticsOptions(options: Record<string, unknown>): void;
  }
  export const javascriptDefaults: LanguageServiceDefaults;
}
