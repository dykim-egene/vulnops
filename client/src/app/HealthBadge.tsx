import { useQuery } from '@tanstack/react-query';
import { fetchHealth } from '../api/health';

export function HealthBadge() {
  const { data, isPending, isError } = useQuery({
    queryKey: ['platform', 'health'],
    queryFn: ({ signal }) => fetchHealth(signal),
    refetchInterval: 30_000,
  });

  const label = isPending ? '확인 중' : isError ? '연결 실패' : data.status;
  return (
    <span role="status" aria-label="server-health" data-status={isError ? 'ERROR' : (data?.status ?? 'PENDING')}>
      서버 상태: {label}
    </span>
  );
}
