import '@testing-library/jest-dom/vitest';
import { beforeEach } from 'vitest';
import { applyMessages } from '../shared/i18n';
import { koResult } from './langKo';

// 화면 테스트의 기본은 한국어 브라우저 + 한국어 사용자. 영어는 각 테스트가 applyEnglish() 등으로 바꾼다
Object.defineProperty(window.navigator, 'languages', { value: ['ko-KR', 'en'], configurable: true });
beforeEach(() => applyMessages(koResult));
