import { useQuery } from '@tanstack/react-query';
import { fetchHealth } from '../api/health';
import { t } from '../shared/i18n';

export function HealthBadge() {
  const { data, isPending, isError } = useQuery({
    queryKey: ['platform', 'health'],
    queryFn: ({ signal }) => fetchHealth(signal),
    refetchInterval: 30_000,
  });

  const label = isPending ? t('health.pending') : isError ? t('health.error') : data.status;
  return (
    <span role="status" aria-label="server-health" data-status={isError ? 'ERROR' : (data?.status ?? 'PENDING')}>
      {t('health.label', { status: label })}
    </span>
  );
}
