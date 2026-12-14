/**
 * 워크플로우 스크립트 스텝 전역 (P-13 §7.1). 서버 스크립트 전역(Record, gs, include)과 함께 로드된다.
 * 실행 사용자 권한으로 실행하고 외부 호출(RestMessage)은 할 수 없다. 외부 호출은 REST 스텝을 쓴다.
 */
/** 스텝 입력 (읽기 전용). `{{…}}` 값은 스텝을 실행하기 전에 치환된다 */
declare const inputs: { readonly [name: string]: unknown };
/** 스텝 출력. 스텝 설정에 선언한 이름만 다음 스텝에 남는다 */
declare const outputs: { [name: string]: unknown };
