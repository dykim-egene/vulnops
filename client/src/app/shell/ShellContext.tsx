import { createContext, useCallback, useContext, useEffect, useMemo, useReducer, useRef, type ReactNode, type RefObject } from 'react';
import {
  addBookmark,
  addHistory,
  PREF_PINNED,
  removeBookmark,
  savePreference,
  SHELL_HISTORY_LIMIT,
  touchHistory,
  type ShellUserData,
} from '../../api/navigation';
import { useMediaQuery } from '../../shared/useMediaQuery';
import { useCurrentUser, useShellUserData } from './queries';

export const HISTORY_LIMIT = SHELL_HISTORY_LIMIT;
export const NARROW_QUERY = '(max-width: 1023px)';
export const NAVIGATOR_ID = 'shell-navigator';

export type NavTab = 'all' | 'favorites' | 'history';
export type NavMode = 'docked' | 'overlay';

export interface PageLink {
  url: string;
  title: string;
  /** 서버에 저장된 레코드 sys_id (저장 전이면 없음) */
  sysId?: string;
}

interface State {
  pinned: boolean;
  /** 첫 로드 전에 사용자가 고정 상태를 바꿨는지 (그러면 늦게 온 서버 값으로 되돌리지 않는다) */
  pinnedTouched: boolean;
  dockedOpen: boolean;
  overlayOpen: boolean;
  tab: NavTab;
  favorites: PageLink[];
  history: PageLink[];
  /** 사용자가 직접 펼치거나 접은 애플리케이션 (없으면 기본값 사용) */
  expanded: Record<string, boolean>;
  /** 서버 데이터를 반영했는지 */
  hydrated: boolean;
}

type Action =
  | { type: 'toggle'; mode: NavMode }
  | { type: 'closeOverlay' }
  | { type: 'setPinned'; pinned: boolean }
  | { type: 'openTab'; tab: NavTab; mode: NavMode }
  | { type: 'setTab'; tab: NavTab }
  | { type: 'toggleFavorite'; link: PageLink }
  | { type: 'visit'; link: PageLink }
  | { type: 'setExpanded'; id: string; expanded: boolean }
  | { type: 'hydrate'; data: ShellUserData }
  | { type: 'linkSaved'; list: 'favorites' | 'history'; url: string; sysId: string };

const initialState: State = {
  pinned: true,
  pinnedTouched: false,
  dockedOpen: true,
  overlayOpen: false,
  tab: 'all',
  favorites: [],
  history: [],
  expanded: {},
  hydrated: false,
};

const toPageLink = (l: { sys_id: string; title: string; url: string }): PageLink => ({ url: l.url, title: l.title, sysId: l.sys_id });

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
        ? { ...state, pinned: true, pinnedTouched: true, dockedOpen: true, overlayOpen: false }
        : { ...state, pinned: false, pinnedTouched: true, overlayOpen: true };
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
      // 이미 있는 URL은 서버 행(sysId)을 유지한 채 맨 위로 (재방문은 새 행이 아니라 방문 시각 갱신)
      const existing = state.history.find((h) => h.url === action.link.url);
      const link = existing?.sysId ? { ...action.link, sysId: existing.sysId } : action.link;
      const rest = state.history.filter((h) => h.url !== action.link.url);
      return { ...state, history: [link, ...rest].slice(0, HISTORY_LIMIT) };
    }
    case 'setExpanded':
      return { ...state, expanded: { ...state.expanded, [action.id]: action.expanded } };
    case 'hydrate': {
      // 서버 값 + 그 사이 로컬에서 생긴 항목 (히스토리는 로컬이 더 최신)
      const favorites = action.data.bookmarks.map(toPageLink);
      for (const f of state.favorites) if (!favorites.some((x) => x.url === f.url)) favorites.push(f);
      // 로컬 항목(순서·제목)을 앞에 두되, 같은 URL의 서버 행이 있으면 그 sysId를 붙인다 (재방문 시 새 행 대신 갱신)
      const server = action.data.history.map(toPageLink);
      const history = state.history.map((h) => {
        const saved = h.sysId ? undefined : server.find((x) => x.url === h.url);
        return saved?.sysId ? { ...h, sysId: saved.sysId } : h;
      });
      for (const h of server) if (!history.some((x) => x.url === h.url)) history.push(h);
      const pinned = state.pinnedTouched ? state.pinned : (action.data.pinned ?? state.pinned);
      return {
        ...state,
        hydrated: true,
        favorites,
        history: history.slice(0, HISTORY_LIMIT),
        pinned,
        dockedOpen: pinned ? true : state.dockedOpen,
      };
    }
    case 'linkSaved': {
      const update = (links: PageLink[]) => links.map((l) => (l.url === action.url ? { ...l, sysId: action.sysId } : l));
      return { ...state, [action.list]: update(state[action.list]) };
    }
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

/** 서버 저장 실패는 화면 상태를 되돌리지 않는다 (다음 로드 때 서버 값으로 맞춰짐) */
function warn(error: unknown) {
  console.warn('Could not save shell user data', error);
}

/**
 * 셸 UI 상태. 화면은 로컬 상태로 즉시 바꾸고, 즐겨찾기·히스토리·고정 상태는 Table API로 저장한다 (P-09 §7.5).
 * 처음 로드 시 서버 값을 한 번 반영한다.
 */
export function ShellProvider({ children }: { children: ReactNode }) {
  const [state, rawDispatch] = useReducer(reducer, initialState);
  const narrow = useMediaQuery(NARROW_QUERY);
  const navToggleRef = useRef<HTMLButtonElement>(null);
  const mode: NavMode = state.pinned && !narrow ? 'docked' : 'overlay';
  const userId = useCurrentUser().data?.sys_id;
  const { data: userData } = useShellUserData();
  // 콜백이 최신 상태로 서버 쓰기를 판단하도록 같은 reducer로 따라간다 (렌더 중 ref 쓰기 금지)
  const stateRef = useRef(initialState);
  const pendingVisit = useRef<PageLink | null>(null);
  const pendingPinned = useRef<boolean | null>(null);
  const dispatch = useCallback((action: Action) => {
    stateRef.current = reducer(stateRef.current, action);
    rawDispatch(action);
  }, []);

  /** URL별 진행 중인 히스토리 POST. 응답 전에 다시 방문하면 새 POST 대신 그 행을 갱신한다 */
  const pendingAdds = useRef(new Map<string, Promise<string>>());

  /** 방문 기록 서버 저장: 같은 URL의 서버 행이 있으면 POST하지 않고 방문 시각만 갱신한다 */
  const saveVisit = useCallback(
    (link: PageLink, known: PageLink | undefined) => {
      if (known?.sysId) {
        touchHistory(known.sysId, link.title).catch(warn);
        return;
      }
      const inFlight = pendingAdds.current.get(link.url);
      if (inFlight) {
        inFlight.then((sysId) => touchHistory(sysId, link.title)).catch(warn);
        return;
      }
      const adding = addHistory(link.title, link.url);
      pendingAdds.current.set(link.url, adding);
      adding
        .then((sysId) => dispatch({ type: 'linkSaved', list: 'history', url: link.url, sysId }))
        .catch(warn)
        .finally(() => pendingAdds.current.delete(link.url));
    },
    [dispatch],
  );

  useEffect(() => {
    if (!userData || stateRef.current.hydrated) return;
    const pending = pendingVisit.current;
    pendingVisit.current = null;
    dispatch({ type: 'hydrate', data: userData });
    if (pendingPinned.current !== null && userId) {
      savePreference(userId, PREF_PINNED, String(pendingPinned.current)).catch(warn);
      pendingPinned.current = null;
    }
    if (pending) saveVisit(pending, userData.history.map(toPageLink).find((h) => h.url === pending.url));
  }, [userData, userId, dispatch, saveVisit]);

  const toggleNav = useCallback(() => dispatch({ type: 'toggle', mode }), [dispatch, mode]);
  const closeOverlay = useCallback(() => dispatch({ type: 'closeOverlay' }), [dispatch]);
  const setPinned = useCallback(
    (pinned: boolean) => {
      dispatch({ type: 'setPinned', pinned });
      // 현재 사용자를 아직 못 읽었으면 첫 로드(hydrate) 때 저장한다
      if (userId) savePreference(userId, PREF_PINNED, String(pinned)).catch(warn);
      else pendingPinned.current = pinned;
    },
    [dispatch, userId],
  );
  const openTab = useCallback((tab: NavTab) => dispatch({ type: 'openTab', tab, mode }), [dispatch, mode]);
  const setTab = useCallback((tab: NavTab) => dispatch({ type: 'setTab', tab }), [dispatch]);
  const toggleFavorite = useCallback(
    (link: PageLink) => {
      const existing = stateRef.current.favorites.find((f) => f.url === link.url);
      dispatch({ type: 'toggleFavorite', link });
      if (existing) {
        if (existing.sysId) removeBookmark(existing.sysId).catch(warn);
      } else {
        addBookmark(link.title, link.url)
          .then((sysId) => {
            // 저장 중에 다시 해제했거나(sysId가 없어 삭제를 못 보냄) 다른 행이 먼저 연결됐으면 이 행은 지운다.
            // 첫 로드(hydrate)가 이 행을 이미 읽어 같은 sysId로 연결했으면 그대로 둔다
            const now = stateRef.current.favorites.find((f) => f.url === link.url);
            if (now?.sysId === sysId) return;
            if (!now || now.sysId) return removeBookmark(sysId);
            dispatch({ type: 'linkSaved', list: 'favorites', url: link.url, sysId });
          })
          .catch((e: unknown) => {
            // 저장 실패(긴 URL 등)면 별 표시를 되돌린다. 남겨 두면 저장된 것처럼 보이다 새로고침 후 사라진다
            const now = stateRef.current.favorites.find((f) => f.url === link.url);
            if (now && !now.sysId) dispatch({ type: 'toggleFavorite', link });
            warn(e);
          });
      }
    },
    [dispatch],
  );
  const recordVisit = useCallback(
    (link: PageLink) => {
      const current = stateRef.current;
      const [latest] = current.history;
      if (latest && latest.url === link.url && latest.title === link.title) return;
      dispatch({ type: 'visit', link });
      if (!current.hydrated) {
        // 서버 히스토리를 읽은 뒤 마지막 방문만 저장 (중복 방지)
        pendingVisit.current = link;
        return;
      }
      saveVisit(link, current.history.find((h) => h.url === link.url));
    },
    [dispatch, saveVisit],
  );
  const setExpanded = useCallback(
    (id: string, expanded: boolean) => dispatch({ type: 'setExpanded', id, expanded }),
    [dispatch],
  );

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
