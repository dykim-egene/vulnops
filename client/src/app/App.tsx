import { Route, Routes } from 'react-router';
import { FormPage, HomePage, HomeRedirect, ListPage, NotFoundPage, SearchPage } from './pages/pages';
import { AppShell } from './shell/AppShell';

/** 셸 라우트 (P-09 §2.3). 한 단계는 고정 페이지, `/app/{table}/…`는 범용 리스트·폼. */
export function App() {
  return (
    <Routes>
      <Route element={<AppShell />}>
        <Route index element={<HomeRedirect />} />
        <Route path="app">
          <Route path="home" element={<HomePage />} />
          <Route path="search" element={<SearchPage />} />
          <Route path=":table/list" element={<ListPage />} />
          <Route path=":table/new" element={<FormPage isNew />} />
          <Route path=":table/:sysId" element={<FormPage />} />
          <Route path="*" element={<NotFoundPage />} />
        </Route>
        <Route path="*" element={<NotFoundPage />} />
      </Route>
    </Routes>
  );
}
