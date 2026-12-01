/// <reference types="vite/client" />

interface ImportMetaEnv {
  /** 로그인 화면의 테넌트 기본값 (local 개발: demo) */
  readonly VITE_DEFAULT_TENANT?: string;
}

interface ImportMeta {
  readonly env: ImportMetaEnv;
}
