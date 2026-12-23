import { Route, Routes } from 'react-router';
import { AuthProvider } from './auth/AuthProvider';
import { LoginPage } from './auth/LoginPage';
import { RequireAuth } from './auth/RequireAuth';
import { FormPage, HomePage, HomeRedirect, ListPage, NotFoundPage, SearchPage } from './pages/pages';
import { ProfilePage } from './pages/ProfilePage';
import { MyNotificationsPage } from './pages/MyNotificationsPage';
import { BackgroundScriptPage } from '../platform/admin/BackgroundScriptPage';
import { BasicSettingsPage } from '../platform/admin/BasicSettingsPage';
import { ImportPage } from '../platform/admin/ImportPage';
import { RestExplorerPage } from '../platform/admin/RestExplorerPage';
import { DocumentPage } from '../platform/approval/DocumentPage';
import { InboxPage } from '../platform/approval/InboxPage';
import { FormDesignerPage } from '../platform/designer/FormDesigner';
import { AppShell } from './shell/AppShell';
import { UiPageView } from '../platform/page/UiPageView';
import { WorkflowDesignerPage } from '../platform/workflow/WorkflowDesignerPage';
import { WorkflowListPage } from '../platform/workflow/WorkflowListPage';
import { TasksPage } from '../platform/workflow/TasksPage';
import { ActionDesignerPage } from '../platform/workflow/ActionDesignerPage';
import { ActionListPage } from '../platform/workflow/ActionListPage';
import { RunDetailPage } from '../platform/workflow/RunDetailPage';
import { RunListPage } from '../platform/workflow/RunListPage';
import { DataImportPage } from '../platform/importset/DataImportPage';
import { PortalLayout } from '../platform/portal/PortalLayout';
import { PortalHome, PortalNotFound } from '../platform/portal/PortalHome';
import { FormListPage } from '../platform/portal/FormListPage';
import { RequestFormPage } from '../platform/portal/RequestFormPage';
import { MyRequestsPage } from '../platform/portal/MyRequestsPage';
import { RequestDetailPage } from '../platform/portal/RequestDetailPage';

/**
 * 셸 라우트 (P-09 §2.3). 한 단계는 고정 페이지, `/app/{table}/…`는 범용 리스트·폼, `/p/{page_id}`는 UI 페이지 (P-20).
 * `/portal/**`은 앱 셸 밖의 포털 레이아웃 (P-15 §B.2).
 * `/login`만 공개, 나머지는 로그인 필요 (P-04 §6).
 */
export function App() {
  return (
    <AuthProvider>
      <Routes>
        <Route path="login" element={<LoginPage />} />
        <Route element={<RequireAuth />}>
      <Route path="portal" element={<PortalLayout />}>
        <Route index element={<PortalHome />} />
        <Route path="forms" element={<FormListPage />} />
        <Route path="forms/:formId" element={<RequestFormPage />} />
        <Route path="requests" element={<MyRequestsPage />} />
        <Route path="requests/:table/:sysId" element={<RequestDetailPage />} />
        <Route path="*" element={<PortalNotFound />} />
      </Route>
      <Route element={<AppShell />}>
        <Route index element={<HomeRedirect />} />
        <Route path="app">
          <Route path="home" element={<HomePage />} />
          <Route path="profile" element={<ProfilePage />} />
          <Route path="my-notifications" element={<MyNotificationsPage />} />
          <Route path="search" element={<SearchPage />} />
          <Route path="basic-settings" element={<BasicSettingsPage />} />
          <Route path="updateset-import" element={<ImportPage />} />
          <Route path="script-background" element={<BackgroundScriptPage />} />
          <Route path="rest-explorer" element={<RestExplorerPage />} />
          <Route path="form-designer" element={<FormDesignerPage />} />
          <Route path="approvals" element={<InboxPage />} />
          <Route path="approvals/:id" element={<DocumentPage />} />
          <Route path="workflows" element={<WorkflowListPage />} />
          <Route path="tasks" element={<TasksPage />} />
          <Route path="workflow-designer/:id" element={<WorkflowDesignerPage />} />
          <Route path="workflow-actions" element={<ActionListPage />} />
          <Route path="workflow-action/:id" element={<ActionDesignerPage />} />
          <Route path="workflow-runs" element={<RunListPage />} />
          <Route path="workflow-run/:id" element={<RunDetailPage />} />
          <Route path="data-import" element={<DataImportPage />} />
          <Route path=":table/list" element={<ListPage />} />
          <Route path=":table/new" element={<FormPage isNew />} />
          <Route path=":table/:sysId" element={<FormPage />} />
          <Route path="*" element={<NotFoundPage />} />
        </Route>
        <Route path="p/:pageId" element={<UiPageView />} />
        <Route path="*" element={<NotFoundPage />} />
      </Route>
        </Route>
      </Routes>
    </AuthProvider>
  );
}
