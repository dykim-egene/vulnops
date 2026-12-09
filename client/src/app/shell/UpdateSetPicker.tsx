import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import {
  fetchCurrentScope,
  fetchCurrentUpdateSet,
  fetchInProgressUpdateSets,
  fetchScopes,
  setCurrentScope,
  setCurrentUpdateSet,
  type CurrentScope,
} from '../../api/updateSet';
import { t } from '../../shared/i18n';
import { Dropdown } from './Dropdown';
import { useCurrentUser } from './queries';
import styles from './TopBar.module.css';

const CURRENT_KEY = ['updateSet', 'current'] as const;
const SCOPE_KEY = ['updateSet', 'scope'] as const;
const SCOPES_KEY = ['updateSet', 'scopes'] as const;

/** Role이 하나 이상 있는 사용자(fulfiller)만 스코프·세트를 고른다 (P-07 §2). 권한 판단은 서버가 한다 */
function useIsFulfiller(): boolean {
  const { data: user } = useCurrentUser();
  return (user?.roles ?? []).length > 0;
}

function SetList({
  scope,
  currentId,
  onPicked,
}: {
  scope: CurrentScope;
  currentId: string | null;
  onPicked: () => void;
}) {
  const queryClient = useQueryClient();
  const options = useQuery({
    queryKey: ['updateSet', 'inProgress', scope.sysId],
    queryFn: fetchInProgressUpdateSets,
  });
  const pick = useMutation({
    mutationFn: (sysId: string) => setCurrentUpdateSet(sysId),
    onSuccess: (current) => {
      queryClient.setQueryData(CURRENT_KEY, current);
      // 세트를 고르면 세트의 스코프가 현재 스코프가 된다
      void queryClient.invalidateQueries({ queryKey: SCOPE_KEY });
      onPicked();
    },
  });
  if (options.isPending) return <p className={styles.menuEmpty}>{t('updateSet.loading')}</p>;
  if (options.isError) return <p className={styles.menuError}>{t('updateSet.loadFailed')}</p>;
  if (options.data.length === 0) return <p className={styles.menuEmpty}>{t('updateSet.empty')}</p>;
  return (
    <>
      <p className={styles.menuHeading}>{t('updateSet.choose')}</p>
      <ul className={styles.menuList}>
        {options.data.map((set) => (
          <li key={set.sysId}>
            <button
              type="button"
              className={styles.menuItem}
              aria-current={set.sysId === currentId ? 'true' : undefined}
              disabled={pick.isPending}
              onClick={() => pick.mutate(set.sysId)}
            >
              {set.name}
              {set.sysId === currentId && <span className={styles.menuMeta}>{t('updateSet.current')}</span>}
            </button>
          </li>
        ))}
      </ul>
      {pick.isError && (
        <p role="alert" className={styles.menuError}>
          {t('updateSet.switchFailed')}
        </p>
      )}
    </>
  );
}

function ScopeList({ currentId, onPicked }: { currentId: string | null; onPicked: () => void }) {
  const queryClient = useQueryClient();
  const options = useQuery({ queryKey: SCOPES_KEY, queryFn: fetchScopes });
  const pick = useMutation({
    mutationFn: (sysId: string) => setCurrentScope(sysId),
    onSuccess: (scope) => {
      queryClient.setQueryData(SCOPE_KEY, scope);
      // 스코프가 바뀌면 그 스코프에서 고른 세트(없으면 Default)가 현재 세트가 된다
      void queryClient.invalidateQueries({ queryKey: CURRENT_KEY });
      onPicked();
    },
  });
  if (options.isPending) return <p className={styles.menuEmpty}>{t('updateSet.loading')}</p>;
  if (options.isError) return <p className={styles.menuError}>{t('scope.loadFailed')}</p>;
  return (
    <>
      <p className={styles.menuHeading}>{t('scope.choose')}</p>
      <ul className={styles.menuList}>
        {options.data.map((s) => (
          <li key={s.sysId}>
            <button
              type="button"
              className={styles.menuItem}
              aria-current={s.sysId === currentId ? 'true' : undefined}
              disabled={pick.isPending}
              onClick={() => pick.mutate(s.sysId)}
            >
              {s.scope}
              {s.name && s.name !== s.scope && <span className={styles.menuMeta}>{s.name}</span>}
            </button>
          </li>
        ))}
      </ul>
      {pick.isError && (
        <p role="alert" className={styles.menuError}>
          {t('scope.switchFailed')}
        </p>
      )}
    </>
  );
}

/**
 * 상단바 현재 스코프 선택기 (P-07 §2). 기본은 global이고, 고른 스코프는 사용자 기본설정으로 남는다. 새 메타데이터 레코드는 이 스코프로 만들어지고,
 * 다른 스코프의 레코드는 바꿀 수 없다 (서버가 판단).
 */
export function ScopePicker() {
  const isFulfiller = useIsFulfiller();
  const scope = useQuery({ queryKey: SCOPE_KEY, queryFn: fetchCurrentScope, enabled: isFulfiller });
  if (!isFulfiller) return null;
  return (
    <Dropdown
      label={t('scope.label')}
      align="end"
      buttonClassName={styles.updateSetButton}
      button={
        <>
          <span className={styles.menuMeta}>{t('scope.label')}</span>
          <span className={styles.updateSetName}>{scope.data?.scope ?? 'global'}</span>
        </>
      }
    >
      {(close) => <ScopeList currentId={scope.data?.sysId ?? null} onPicked={close} />}
    </Dropdown>
  );
}

/**
 * 상단바 현재 Update Set 선택기 (P-07 §7). 현재 스코프의 진행 중인 세트만 보여 준다. Role이 있는 사용자(fulfiller)에게 보인다 — 권한 판단은 서버가 한다.
 */
export function UpdateSetPicker() {
  const isFulfiller = useIsFulfiller();
  const scope = useQuery({ queryKey: SCOPE_KEY, queryFn: fetchCurrentScope, enabled: isFulfiller });
  const current = useQuery({ queryKey: CURRENT_KEY, queryFn: fetchCurrentUpdateSet, enabled: isFulfiller });
  if (!isFulfiller) return null;
  const name = current.data?.name ?? t('updateSet.none');
  return (
    <Dropdown
      label={t('updateSet.label')}
      align="end"
      buttonClassName={styles.updateSetButton}
      button={
        <>
          <span className={styles.menuMeta}>{t('updateSet.label')}</span>
          <span className={styles.updateSetName}>{name}</span>
        </>
      }
    >
      {(close) =>
        scope.data ? (
          <SetList scope={scope.data} currentId={current.data?.sysId ?? null} onPicked={close} />
        ) : (
          <p className={styles.menuEmpty}>{t('updateSet.loading')}</p>
        )
      }
    </Dropdown>
  );
}
