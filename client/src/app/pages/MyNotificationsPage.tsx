import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiError } from '../../api/http';
import { getNotificationPreferences, setNotificationPreference } from '../../api/notifications';
import { t } from '../../shared/i18n';
import { usePage } from '../shell/usePage';
import styles from './pages.module.css';

const KEY = ['notification-preferences'];

/**
 * `/app/my-notifications` — 내 알림 설정 (P-12 §B.6). 알림별로 끄고 켠다. 필수 알림은 끌 수 없다. 본인 설정만 읽고 쓴다.
 */
export function MyNotificationsPage() {
  const title = usePage(t('user.notifications'));
  const client = useQueryClient();
  const list = useQuery({ queryKey: KEY, queryFn: getNotificationPreferences });
  const toggle = useMutation({
    mutationFn: ({ sysId, enabled }: { sysId: string; enabled: boolean }) => setNotificationPreference(sysId, enabled),
    onSettled: () => client.invalidateQueries({ queryKey: KEY }),
  });

  return (
    <section className={styles.placeholder}>
      <h1>{title}</h1>
      <p className={styles.muted}>{t('notifications.hint')}</p>
      {list.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
      {list.isError && <p role="alert">{t('admin.loadFailed')}</p>}
      {list.data && list.data.length === 0 && <p>{t('notifications.none')}</p>}
      {list.data && list.data.length > 0 && (
        <ul className={styles.preferenceList}>
          {list.data.map((n) => (
            <li key={n.sysId}>
              <label>
                <input
                  type="checkbox"
                  checked={n.enabled}
                  disabled={n.mandatory || toggle.isPending}
                  onChange={(e) => toggle.mutate({ sysId: n.sysId, enabled: e.target.checked })}
                />{' '}
                <strong>{n.name}</strong>
                {n.mandatory && <span className={styles.muted}> {t('notifications.mandatory')}</span>}
              </label>
              {n.description && <p className={styles.muted}>{n.description}</p>}
            </li>
          ))}
        </ul>
      )}
      {toggle.error && (
        <p role="alert">{toggle.error instanceof ApiError ? toggle.error.message : String(toggle.error)}</p>
      )}
    </section>
  );
}
