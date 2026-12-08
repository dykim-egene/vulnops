import { useMutation, useQuery } from "@tanstack/react-query";
import { useState } from "react";
import { useNavigate } from "react-router";
import { ApiError } from "../../api/http";
import {
  fetchRemoteSourceSets,
  retrieveRemoteSet,
  testRemoteInstance,
  type RemoteSourceSet,
} from "../../api/updateSet";
import { useDateSettings } from "../../app/shell/queries";
import { DEFAULT_DATE_SETTINGS, formatDateTime } from "../../shared/format/datetime";
import { t } from "../../shared/i18n";
import { appPaths, isSysId } from "../../shared/url";
import styles from "./admin.module.css";
import type { FormExtensionProps } from "./formExtensions";

function message(e: unknown): string {
  return e instanceof ApiError ? e.message : String(e);
}

/**
 * 원격 인스턴스: 연결 테스트, 원격의 완료된 Update Set 목록, 가져오기 (P-10 §6.7). 가져오면 가져온 Update Set 폼으로 이동해
 * 기존 Preview·Commit 흐름을 탄다. 목록은 원격 호출이라 버튼을 눌렀을 때만 불러온다. allowlist·자격증명 검사는 서버가 한다.
 */
export function RemoteInstancePanel({ sysId, onChanged }: FormExtensionProps) {
  const navigate = useNavigate();
  const dates = useDateSettings().data ?? DEFAULT_DATE_SETTINGS;
  const [listRequested, setListRequested] = useState(false);

  const sets = useQuery({
    queryKey: ["remote-instance", sysId, "sets"],
    queryFn: () => fetchRemoteSourceSets(sysId),
    enabled: listRequested,
    retry: false,
    staleTime: 0,
  });
  const test = useMutation({ mutationFn: () => testRemoteInstance(sysId) });
  const retrieve = useMutation({
    mutationFn: (set: RemoteSourceSet) => retrieveRemoteSet(sysId, set.sys_id),
    onSuccess: (remote) => {
      onChanged();
      if (isSysId(remote.sysId))
        navigate(appPaths.record("sys_remote_update_set", remote.sysId));
    },
  });

  const busy = test.isPending || retrieve.isPending || sets.isFetching;
  const error = test.error ?? retrieve.error ?? sets.error;

  function load() {
    if (listRequested) void sets.refetch();
    else setListRequested(true);
  }

  return (
    <section className={styles.panel} aria-labelledby="remote-instance-panel">
      <h2 id="remote-instance-panel">{t("admin.remoteInstance.title")}</h2>
      <div className={styles.toolbar}>
        <button type="button" disabled={busy} onClick={() => test.mutate()}>
          {t("admin.remoteInstance.test")}
        </button>
        <button type="button" disabled={busy} onClick={load}>
          {t("admin.remoteInstance.load")}
        </button>
      </div>
      {test.isSuccess && (
        <p role="status">
          {t("admin.remoteInstance.testOk", { count: test.data.sets })}
        </p>
      )}
      {error && (
        <p role="alert" className={styles.error}>
          {message(error)}
        </p>
      )}
      {sets.data && sets.data.length === 0 && (
        <p className={styles.muted}>{t("admin.remoteInstance.empty")}</p>
      )}
      {sets.data && sets.data.length > 0 && (
        <table>
          <thead>
            <tr>
              <th>{t("admin.remoteInstance.name")}</th>
              <th>{t("admin.remoteInstance.scope")}</th>
              <th>{t("admin.remoteInstance.completed")}</th>
              <th>{t("admin.remoteInstance.entries")}</th>
              <th />
            </tr>
          </thead>
          <tbody>
            {sets.data.map((s) => (
              <tr key={s.sys_id}>
                <td>{s.name}</td>
                <td>{s.scope ?? ""}</td>
                <td>{formatDateTime(s.completed_on, dates)}</td>
                <td>{s.entries}</td>
                <td>
                  <button
                    type="button"
                    disabled={busy}
                    onClick={() => retrieve.mutate(s)}
                  >
                    {t("admin.remoteInstance.retrieve")}
                  </button>
                </td>
              </tr>
            ))}
          </tbody>
        </table>
      )}
    </section>
  );
}
