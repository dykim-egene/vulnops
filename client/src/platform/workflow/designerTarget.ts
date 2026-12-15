import { createContext, useContext } from 'react';

/** 설계 화면이 편집하는 것: 워크플로우 또는 사용자 정의 액션 (M8.4d-4). 액션이면 단계·트리거 대신 입력·출력을 편집하고 값 선택기는 액션 API를 쓴다 */
export type DesignerTarget = 'workflow' | 'action';

export const DesignerTargetContext = createContext<DesignerTarget>('workflow');

export const useDesignerTarget = (): DesignerTarget => useContext(DesignerTargetContext);
