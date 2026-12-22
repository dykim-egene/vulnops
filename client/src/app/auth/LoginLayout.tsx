import type { ReactNode } from 'react';
import type { Branding } from '../../api/branding';
import { brandingVars } from '../branding/useBranding';
import styles from './LoginPage.module.css';

const BACKGROUND_CLASS: Record<Branding['background'], string | undefined> = {
  plain: undefined,
  color: styles.bgColor,
  gradient: styles.bgGradient,
};

const LAYOUT_CLASS: Record<Branding['layout'], string | undefined> = {
  center: undefined,
  split_left: styles.splitLeft,
  split_right: styles.splitRight,
};

interface Props {
  branding: Branding;
  /** 제목 (브랜딩 제목, 없으면 테넌트 키) */
  title: string;
  /** 로그인 카드 내용. 안내 문구는 가운데 배치일 때 카드 안 맨 위에 넣는다 */
  children: (message: ReactNode) => ReactNode;
  /** 관리 화면 미리보기: 화면 전체 높이 대신 상자 안에 그린다 */
  preview?: boolean;
}

/**
 * 로그인 화면의 브랜딩 모양 (P-15 §A.2·§A.6). 정해진 항목만 바꾼다: 문구는 글자로만 그리고(HTML 해석 없음)
 * 색은 CSS 변수로만 넣는다. 관리 화면의 미리보기도 이 컴포넌트를 쓴다.
 */
export function LoginLayout({ branding, title, children, preview = false }: Props) {
  const split = branding.layout !== 'center';
  const message = branding.message ? (
    <p className={styles.message} data-testid="branding-message">
      {branding.message}
    </p>
  ) : null;
  const classes = [styles.page, BACKGROUND_CLASS[branding.background], LAYOUT_CLASS[branding.layout], preview && styles.preview].filter(Boolean).join(' ');
  const Root = preview ? 'div' : 'main';

  return (
    <Root className={classes} style={brandingVars(branding)} data-layout={branding.layout} data-background={branding.background}>
      <div className={styles.content}>
        {split && (
          <div className={styles.panel}>
            {/* 폼 제목(h1)과 같은 글자라 화면 읽기 프로그램에는 한 번만 읽힌다 */}
            <p className={styles.panelTitle} aria-hidden="true">
              {title}
            </p>
            {message}
          </div>
        )}
        {children(split ? null : message)}
      </div>
      {branding.footer && (
        <footer className={styles.footer} data-testid="branding-footer">
          {branding.footer}
        </footer>
      )}
    </Root>
  );
}
