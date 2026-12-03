import { useQuery } from '@tanstack/react-query';
import { queryRecords } from '../../api/table';
import { fetchListBundle } from '../../api/ui';

/** 리스트 번들 (P-09 §7.3). 쿼리 키 `['ui', 'list', table, view]` */
export const useListBundle = (table: string | null, view = '') =>
  useQuery({
    queryKey: ['ui', 'list', table, view],
    queryFn: () => fetchListBundle(table ?? '', view),
    enabled: !!table,
    staleTime: 60_000,
  });

/** 리스트 데이터. 쿼리 키 `['table', table, query, fields, limit, offset]` (P-09 §7.4) */
export const useTableRows = (table: string, query: string, fields: string[], limit: number, offset: number, enabled = true) =>
  useQuery({
    queryKey: ['table', table, query, fields, limit, offset],
    queryFn: () => queryRecords(table, { query, fields, limit, offset }),
    enabled,
  });
