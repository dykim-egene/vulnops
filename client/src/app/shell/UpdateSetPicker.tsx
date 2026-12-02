import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { fetchCurrentUpdateSet, fetchInProgressUpdateSets, setCurrentUpdateSet } from '../../api/updateSet';
import { t } from '../../shared/i18n';
import { Dropdown } from './Dropdown';
import { useCurrentUser } from './queries';
import styles from './TopBar.module.css';

const CURRENT_KEY = ['updateSet', 'current'] as const;
const OPTIONS_KEY = ['updateSet', 'inProgress'] as const;

function OptionList({ currentId, onPicked }: { currentId: string | null; onPicked: () => void }) {
  const queryClient = useQueryClient();
  const options = useQuery({ queryKey: OPTIONS_KEY, queryFn: fetchInProgressUpdateSets });
  const pick = useMutation({
    mutationFn: (sysId: string) => setCurrentUpdateSet(sysId),
    onSuccess: (current) => {
      queryClient.setQueryData(CURRENT_KEY, current);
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
          <li key={set.sys_id}>
            <button
              type="button"
              className={styles.menuItem}
              aria-current={set.sys_id === currentId ? 'true' : undefined}
              disabled={pick.isPending}
              onClick={() => pick.mutate(set.sys_id)}
            >
              {set.name}
              {set.sys_id === currentId && <span className={styles.menuMeta}>{t('updateSet.current')}</span>}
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

/**
 * 상단바 현재 Update Set 선택기 (P-07 §7). 메타데이터 편집자(admin)에게만 보인다 — 권한 판단은 서버가 한다.
 * 세트 상세·Remote Update Set 화면은 M5 범용 렌더러 위에 만든다.
 */
export function UpdateSetPicker() {
  const { data: user } = useCurrentUser();
  const isAdmin = (user?.roles ?? []).includes('admin');
  const current = useQuery({ queryKey: CURRENT_KEY, queryFn: fetchCurrentUpdateSet, enabled: isAdmin });
  if (!isAdmin) return null;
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
      {(close) => <OptionList currentId={current.data?.sysId ?? null} onPicked={close} />}
    </Dropdown>
  );
}
