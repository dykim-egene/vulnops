import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { fetchCurrentUser } from '../../api/navigation';
import {
  fetchCurrentScope,
  fetchCurrentUpdateSet,
  fetchInProgressUpdateSets,
  fetchScopes,
  setCurrentScope,
  setCurrentUpdateSet,
} from '../../api/updateSet';
import { ScopePicker, UpdateSetPicker } from './UpdateSetPicker';

vi.mock('../../api/navigation', () => ({
  fetchNavigator: vi.fn(),
  fetchCurrentUser: vi.fn(),
  fetchHomePage: vi.fn(),
}));

vi.mock('../../api/updateSet', () => ({
  fetchCurrentUpdateSet: vi.fn(),
  fetchInProgressUpdateSets: vi.fn(),
  setCurrentUpdateSet: vi.fn(),
  fetchCurrentScope: vi.fn(),
  fetchScopes: vi.fn(),
  setCurrentScope: vi.fn(),
}));

const admin = { sys_id: 'u-admin', user_name: 'admin', name: '관리자', roles: ['admin'], impersonator: null, tenant: 'demo' };
const set = (sysId: string, name: string, application = 'g') => ({
  sysId,
  name,
  state: 'in_progress',
  application,
  scope: application === 'g' ? 'global' : 'x_vuln',
});
const global = { sysId: 'g', scope: 'global', name: 'Global' };
const vuln = { sysId: 'v', scope: 'x_vuln', name: 'Vulnerability' };

function renderPickers() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <ScopePicker />
      <UpdateSetPicker />
    </QueryClientProvider>,
  );
}

beforeEach(() => {
  vi.mocked(fetchCurrentUser).mockResolvedValue(admin);
  vi.mocked(fetchCurrentScope).mockResolvedValue(global);
  vi.mocked(fetchScopes).mockResolvedValue([global, vuln]);
  vi.mocked(fetchCurrentUpdateSet).mockResolvedValue(set('s1', 'Default'));
  // 서버는 현재 스코프의 세트만 준다
  vi.mocked(fetchInProgressUpdateSets).mockResolvedValue([
    { sysId: 's1', name: 'Default' },
    { sysId: 's2', name: 'Feature A' },
  ]);
  vi.mocked(setCurrentUpdateSet).mockResolvedValue(set('s2', 'Feature A'));
  vi.mocked(setCurrentScope).mockResolvedValue(vuln);
});

afterEach(() => vi.clearAllMocks());

test('shows the sets of the current scope and switches to another in-progress set', async () => {
  renderPickers();
  expect(await screen.findByRole('button', { name: '스코프' })).toHaveTextContent('global');
  const button = screen.getByRole('button', { name: 'Update Set' });
  await waitFor(() => expect(button).toHaveTextContent('Default'));

  fireEvent.click(button);
  const current = await screen.findByRole('button', { name: /Default/ });
  expect(current).toHaveAttribute('aria-current', 'true');
  fireEvent.click(screen.getByRole('button', { name: 'Feature A' }));

  await waitFor(() => expect(setCurrentUpdateSet).toHaveBeenCalledWith('s2'));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Update Set' })).toHaveTextContent('Feature A'));
});

test('switching the scope shows that scope and its current set', async () => {
  renderPickers();
  fireEvent.click(await screen.findByRole('button', { name: '스코프' }));
  vi.mocked(fetchCurrentUpdateSet).mockResolvedValue(set('s3', 'Default', 'v'));
  vi.mocked(fetchInProgressUpdateSets).mockResolvedValue([{ sysId: 's3', name: 'Default' }]);
  fireEvent.click(await screen.findByRole('button', { name: /x_vuln/ }));

  await waitFor(() => expect(setCurrentScope).toHaveBeenCalledWith('v'));
  await waitFor(() => expect(screen.getByRole('button', { name: '스코프' })).toHaveTextContent('x_vuln'));
  await waitFor(() => expect(fetchCurrentUpdateSet).toHaveBeenCalledTimes(2));
  fireEvent.click(screen.getByRole('button', { name: 'Update Set' }));
  expect(await screen.findByRole('button', { name: /Default/ })).toHaveAttribute('aria-current', 'true');
  expect(screen.queryByRole('button', { name: 'Feature A' })).not.toBeInTheDocument();
});

test('shows an error when switching fails', async () => {
  vi.mocked(setCurrentUpdateSet).mockRejectedValue(new Error('UPDATE_SET_NOT_IN_PROGRESS'));
  renderPickers();
  fireEvent.click(await screen.findByRole('button', { name: 'Update Set' }));
  fireEvent.click(await screen.findByRole('button', { name: 'Feature A' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('Update Set을 바꾸지 못했습니다');
});

test('fulfillers without the admin role can also choose', async () => {
  vi.mocked(fetchCurrentUser).mockResolvedValue({ ...admin, roles: ['itil'] });
  renderPickers();
  expect(await screen.findByRole('button', { name: '스코프' })).toHaveTextContent('global');
  expect(screen.getByRole('button', { name: 'Update Set' })).toBeInTheDocument();
});

test('is hidden for users without any role', async () => {
  vi.mocked(fetchCurrentUser).mockResolvedValue({ ...admin, roles: [] });
  renderPickers();
  await waitFor(() => expect(fetchCurrentUser).toHaveBeenCalled());
  expect(screen.queryByRole('button', { name: 'Update Set' })).not.toBeInTheDocument();
  expect(screen.queryByRole('button', { name: '스코프' })).not.toBeInTheDocument();
  expect(fetchCurrentUpdateSet).not.toHaveBeenCalled();
  expect(fetchCurrentScope).not.toHaveBeenCalled();
});
