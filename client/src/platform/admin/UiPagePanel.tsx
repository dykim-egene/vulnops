import { useQuery } from '@tanstack/react-query';
import { useState } from 'react';
import { Link } from 'react-router';
import { displayText, queryRecords, queryValues, rawValue, type FieldValue } from '../../api/table';
import { fetchUiPage } from '../../api/ui';
import { useCurrentUser } from '../../app/shell/queries';
import { t } from '../../shared/i18n';
import { appPaths } from '../../shared/url';
import { PageFrame } from '../page/PageFrame';
import type { PageContent } from '../page/pageBridge';
import { pageContent } from '../page/UiPageView';
import styles from './admin.module.css';
import type { LiveFormExtensionProps } from './formExtensions';

const text = (v: FieldValue | undefined) => (typeof v === 'string' ? v : '');

/**
 * UI 페이지 폼의 주소·미리보기·ACL (P-20 §8). 미리보기는 버튼을 눌렀을 때만 실행한다:
 * 멈추는 스크립트를 저장했어도 편집 화면은 열려야 한다.
 */
export function UiPagePanel({ record, values }: LiveFormExtensionProps) {
  const pageId = text(rawValue(record.page_id));
  const address = window.location.origin + appPaths.uiPage(pageId);
  const me = useCurrentUser().data;
  const [copied, setCopied] = useState(false);
  const [preview, setPreview] = useState<{ run: number; title: string; content: PageContent } | null>(null);
  const [ignored, setIgnored] = useState<string | null>(null);

  async function run() {
    if (!me) return;
    // 문구는 서버가 사용자 언어로 바꾼다. 저장된 페이지의 문구를 쓰고, 읽을 수 없으면(비활성 등) 키를 그대로 보인다
    const messages = await fetchUiPage(pageId).then((p) => p.messages, () => ({}));
    const content = pageContent(
      {
        html: text(values.html),
        css: text(values.css),
        script: text(values.script),
        access: values.access === 'public' ? 'public' : 'authenticated',
        messages,
      },
      {},
      me,
    );
    setIgnored(null);
    setPreview((p) => ({ run: (p?.run ?? 0) + 1, title: text(values.title), content }));
  }

  return (
    <section className={styles.panel} aria-labelledby="ui-page-panel">
      <h2 id="ui-page-panel">{t('admin.uiPage.title')}</h2>
      <div className={styles.toolbar}>
        <code>{address}</code>
        <button
          type="button"
          onClick={() => {
            void navigator.clipboard.writeText(address).then(() => setCopied(true));
          }}
        >
          {copied ? t('admin.uiPage.copied') : t('admin.uiPage.copy')}
        </button>
        <a href={address} target="_blank" rel="noopener noreferrer">
          {t('admin.uiPage.open')}
        </a>
        <button type="button" disabled={!me} onClick={() => void run()}>
          {t('admin.uiPage.preview')}
        </button>
        {preview && (
          <button type="button" onClick={() => setPreview(null)}>
            {t('admin.uiPage.closePreview')}
          </button>
        )}
      </div>
      <p className={styles.muted}>{t('admin.uiPage.previewNote')}</p>
      {ignored && <p role="status">{t('admin.uiPage.navigateIgnored', { path: ignored })}</p>}
      {preview && (
        <div className={styles.preview}>
          <PageFrame
            key={preview.run}
            title={t('admin.uiPage.previewTitle', { title: preview.title })}
            content={preview.content}
            onNavigate={setIgnored}
            showErrors
          />
        </div>
      )}
      <PageAcls pageId={pageId} isPublic={rawValue(record.access) === 'public'} />
    </section>
  );
}

function PageAcls({ pageId, isPublic }: { pageId: string; isPublic: boolean }) {
  const query = `type=ui_page^name=${pageId}`;
  const acls = useQuery({
    queryKey: ['table', 'sys_security_acl', query],
    queryFn: async () => {
      const { rows } = await queryValues('sys_security_acl', { query, fields: ['sys_id', 'active', 'script'], limit: 50 });
      return Promise.all(
        rows.map(async (acl) => {
          const roles = await queryRecords('sys_security_acl_role', {
            query: `sys_security_acl=${String(acl.sys_id)}`,
            fields: ['sys_user_role'],
            limit: 100,
          });
          return {
            id: String(acl.sys_id),
            active: acl.active === true,
            script: text(acl.script) !== '',
            roles: roles.rows.map((r) => displayText(r.sys_user_role)),
          };
        }),
      );
    },
  });
  return (
    <>
      <h3>{t('admin.uiPage.acl')}</h3>
      {isPublic && <p>{t('admin.uiPage.aclPublic')}</p>}
      {acls.isPending && <p className={styles.muted}>{t('page.loading')}</p>}
      {acls.isError && <p className={styles.error}>{t('admin.uiPage.aclFailed')}</p>}
      {acls.data?.length === 0 && <p>{t('admin.uiPage.aclNone')}</p>}
      {acls.data && acls.data.length > 0 && (
        <>
          <table className={styles.table}>
            <thead>
              <tr>
                <th scope="col">{t('admin.uiPage.aclRoles')}</th>
                <th scope="col">{t('admin.uiPage.aclScript')}</th>
                <th scope="col">{t('admin.uiPage.aclActive')}</th>
                <th scope="col" />
              </tr>
            </thead>
            <tbody>
              {acls.data.map((acl) => (
                <tr key={acl.id}>
                  <td>{acl.roles.length > 0 ? acl.roles.join(', ') : t('admin.uiPage.aclEveryone')}</td>
                  <td>{acl.script ? t('admin.uiPage.yes') : t('admin.uiPage.no')}</td>
                  <td>{acl.active ? t('admin.uiPage.yes') : t('admin.uiPage.no')}</td>
                  <td>
                    <Link to={appPaths.record('sys_security_acl', acl.id)}>{t('admin.uiPage.aclOpen')}</Link>
                  </td>
                </tr>
              ))}
            </tbody>
          </table>
          <p className={styles.muted}>{t('admin.uiPage.aclNote')}</p>
        </>
      )}
    </>
  );
}
