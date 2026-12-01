import { createContext, useCallback, useContext, useMemo, useReducer, useRef, type ReactNode, type RefObject } from 'react';
import { useMediaQuery } from '../../shared/useMediaQuery';

export const HISTORY_LIMIT = 30;
export const NARROW_QUERY = '(max-width: 1023px)';
export const NAVIGATOR_ID = 'shell-navigator';

export type NavTab = 'all' | 'favorites' | 'history';
export type NavMode = 'docked' | 'overlay';

export interface PageLink {
  url: string;
  title: string;
}

interface State {
  pinned: boolean;
  dockedOpen: boolean;
  overlayOpen: boolean;
  tab: NavTab;
  favorites: PageLink[];
  history: PageLink[];
  /** 사용자가 직접 펼치거나 접은 애플리케이션 (없으면 기본값 사용) */
  expanded: Record<string, boolean>;
}

type Action =
  | { type: 'toggle'; mode: NavMode }
  | { type: 'closeOverlay' }
  | { type: 'setPinned'; pinned: boolean }
  | { type: 'openTab'; tab: NavTab; mode: NavMode }
  | { type: 'setTab'; tab: NavTab }
  | { type: 'toggleFavorite'; link: PageLink }
  | { type: 'visit'; link: PageLink }
  | { type: 'setExpanded'; id: string; expanded: boolean };

const initialState: State = {
  pinned: true,
  dockedOpen: true,
  overlayOpen: false,
  tab: 'all',
  favorites: [],
  history: [],
  expanded: {},
};

function reducer(state: State, action: Action): State {
  switch (action.type) {
    case 'toggle':
      return action.mode === 'docked'
        ? { ...state, dockedOpen: !state.dockedOpen }
        : { ...state, overlayOpen: !state.overlayOpen };
    case 'closeOverlay':
      return state.overlayOpen ? { ...state, overlayOpen: false } : state;
    case 'setPinned':
      // 고정하면 펼친 상태로 붙이고, 해제하면 같은 내비게이터를 오버레이로 계속 보여 준다.
      return action.pinned
        ? { ...state, pinned: true, dockedOpen: true, overlayOpen: false }
        : { ...state, pinned: false, overlayOpen: true };
    case 'openTab':
      return action.mode === 'docked'
        ? { ...state, tab: action.tab, dockedOpen: true }
        : { ...state, tab: action.tab, overlayOpen: true };
    case 'setTab':
      return { ...state, tab: action.tab };
    case 'toggleFavorite': {
      const exists = state.favorites.some((f) => f.url === action.link.url);
      return {
        ...state,
        favorites: exists ? state.favorites.filter((f) => f.url !== action.link.url) : [...state.favorites, action.link],
      };
    }
    case 'visit': {
      const [latest] = state.history;
      if (latest && latest.url === action.link.url && latest.title === action.link.title) return state;
      const rest = state.history.filter((h) => h.url !== action.link.url);
      return { ...state, history: [action.link, ...rest].slice(0, HISTORY_LIMIT) };
    }
    case 'setExpanded':
      return { ...state, expanded: { ...state.expanded, [action.id]: action.expanded } };
  }
}

export interface ShellApi {
  mode: NavMode;
  navOpen: boolean;
  pinned: boolean;
  tab: NavTab;
  favorites: PageLink[];
  history: PageLink[];
  expanded: Record<string, boolean>;
  navToggleRef: RefObject<HTMLButtonElement | null>;
  toggleNav: () => void;
  closeOverlay: () => void;
  setPinned: (pinned: boolean) => void;
  openTab: (tab: NavTab) => void;
  setTab: (tab: NavTab) => void;
  isFavorite: (url: string) => boolean;
  toggleFavorite: (link: PageLink) => void;
  recordVisit: (link: PageLink) => void;
  setExpanded: (id: string, expanded: boolean) => void;
}

const ShellContext = createContext<ShellApi | null>(null);

/** 셸 UI 상태. M1.5에서는 메모리에만 두고(새로고침 시 초기화), M5에서 사용자 설정·테이블에 저장한다. */
export function ShellProvider({ children }: { children: ReactNode }) {
  const [state, dispatch] = useReducer(reducer, initialState);
  const narrow = useMediaQuery(NARROW_QUERY);
  const navToggleRef = useRef<HTMLButtonElement>(null);
  const mode: NavMode = state.pinned && !narrow ? 'docked' : 'overlay';

  const toggleNav = useCallback(() => dispatch({ type: 'toggle', mode }), [mode]);
  const closeOverlay = useCallback(() => dispatch({ type: 'closeOverlay' }), []);
  const setPinned = useCallback((pinned: boolean) => dispatch({ type: 'setPinned', pinned }), []);
  const openTab = useCallback((tab: NavTab) => dispatch({ type: 'openTab', tab, mode }), [mode]);
  const setTab = useCallback((tab: NavTab) => dispatch({ type: 'setTab', tab }), []);
  const toggleFavorite = useCallback((link: PageLink) => dispatch({ type: 'toggleFavorite', link }), []);
  const recordVisit = useCallback((link: PageLink) => dispatch({ type: 'visit', link }), []);
  const setExpanded = useCallback((id: string, expanded: boolean) => dispatch({ type: 'setExpanded', id, expanded }), []);

  const value = useMemo<ShellApi>(
    () => ({
      mode,
      navOpen: mode === 'docked' ? state.dockedOpen : state.overlayOpen,
      pinned: state.pinned,
      tab: state.tab,
      favorites: state.favorites,
      history: state.history,
      expanded: state.expanded,
      navToggleRef,
      toggleNav,
      closeOverlay,
      setPinned,
      openTab,
      setTab,
      isFavorite: (url: string) => state.favorites.some((f) => f.url === url),
      toggleFavorite,
      recordVisit,
      setExpanded,
    }),
    [mode, state, toggleNav, closeOverlay, setPinned, openTab, setTab, toggleFavorite, recordVisit, setExpanded],
  );

  return <ShellContext.Provider value={value}>{children}</ShellContext.Provider>;
}

export function useShell(): ShellApi {
  const context = useContext(ShellContext);
  if (!context) throw new Error('useShell must be used inside ShellProvider');
  return context;
}
