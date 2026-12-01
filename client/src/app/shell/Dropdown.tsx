import { useEffect, useId, useRef, useState, type ReactNode } from 'react';
import styles from './Dropdown.module.css';

interface DropdownProps {
  label: string;
  button: ReactNode;
  buttonClassName?: string;
  align?: 'start' | 'end';
  /** 패널 내용. `close`를 호출하면 닫히고 버튼으로 포커스가 돌아간다. */
  children: (close: () => void) => ReactNode;
}

/** 상단바 드롭다운. 바깥 클릭·Esc로 닫힌다. */
export function Dropdown({ label, button, buttonClassName, align = 'start', children }: DropdownProps) {
  const [open, setOpen] = useState(false);
  const rootRef = useRef<HTMLDivElement>(null);
  const buttonRef = useRef<HTMLButtonElement>(null);
  const panelId = useId();
  const buttonId = useId();

  useEffect(() => {
    if (!open) return;
    const onPointerDown = (event: PointerEvent) => {
      if (!rootRef.current?.contains(event.target as Node)) setOpen(false);
    };
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        setOpen(false);
        buttonRef.current?.focus();
      }
    };
    document.addEventListener('pointerdown', onPointerDown);
    document.addEventListener('keydown', onKeyDown);
    return () => {
      document.removeEventListener('pointerdown', onPointerDown);
      document.removeEventListener('keydown', onKeyDown);
    };
  }, [open]);

  // 렌더 중 호출되는 children에 넘기므로 ref 대신 id로 버튼을 찾는다 (react-hooks/refs).
  const close = () => {
    setOpen(false);
    document.getElementById(buttonId)?.focus();
  };

  return (
    <div className={styles.root} ref={rootRef}>
      <button
        ref={buttonRef}
        id={buttonId}
        type="button"
        className={buttonClassName}
        aria-label={label}
        title={label}
        aria-expanded={open}
        aria-controls={panelId}
        onClick={() => setOpen((v) => !v)}
      >
        {button}
      </button>
      {open && (
        <div id={panelId} role="region" aria-label={label} className={`${styles.panel} ${styles[align]}`}>
          {children(close)}
        </div>
      )}
    </div>
  );
}
