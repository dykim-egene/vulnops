import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { fetchCurrentUser } from '../../api/navigation';
import { fetchCurrentUpdateSet, fetchInProgressUpdateSets, setCurrentUpdateSet } from '../../api/updateSet';
import { UpdateSetPicker } from './UpdateSetPicker';

vi.mock('../../api/navigation', () => ({
  fetchNavigator: vi.fn(),
  fetchCurrentUser: vi.fn(),
  fetchHomePage: vi.fn(),
}));

vi.mock('../../api/updateSet', () => ({
  fetchCurrentUpdateSet: vi.fn(),
  fetchInProgressUpdateSets: vi.fn(),
  setCurrentUpdateSet: vi.fn(),
}));

const admin = { sys_id: 'u-admin', user_name: 'admin', name: '관리자', roles: ['admin'], impersonator: null, tenant: 'demo' };
const set = (sysId: string, name: string) => ({ sysId, name, state: 'in_progress', application: 'g' });

function renderPicker() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } });
  return render(
    <QueryClientProvider client={client}>
      <UpdateSetPicker />
    </QueryClientProvider>,
  );
}

beforeEach(() => {
  vi.mocked(fetchCurrentUser).mockResolvedValue(admin);
  vi.mocked(fetchCurrentUpdateSet).mockResolvedValue(set('s1', 'Default'));
  vi.mocked(fetchInProgressUpdateSets).mockResolvedValue([
    { sys_id: 's1', name: 'Default' },
    { sys_id: 's2', name: 'Feature A' },
  ]);
  vi.mocked(setCurrentUpdateSet).mockResolvedValue(set('s2', 'Feature A'));
});

afterEach(() => vi.clearAllMocks());

test('shows the current update set and switches to another in-progress set', async () => {
  renderPicker();
  const button = await screen.findByRole('button', { name: 'Update Set' });
  await waitFor(() => expect(button).toHaveTextContent('Default'));

  fireEvent.click(button);
  const current = await screen.findByRole('button', { name: /Default/ });
  expect(current).toHaveAttribute('aria-current', 'true');
  fireEvent.click(screen.getByRole('button', { name: 'Feature A' }));

  await waitFor(() => expect(setCurrentUpdateSet).toHaveBeenCalledWith('s2'));
  await waitFor(() => expect(screen.getByRole('button', { name: 'Update Set' })).toHaveTextContent('Feature A'));
});

test('shows an error when switching fails', async () => {
  vi.mocked(setCurrentUpdateSet).mockRejectedValue(new Error('UPDATE_SET_NOT_IN_PROGRESS'));
  renderPicker();
  fireEvent.click(await screen.findByRole('button', { name: 'Update Set' }));
  fireEvent.click(await screen.findByRole('button', { name: 'Feature A' }));
  expect(await screen.findByRole('alert')).toHaveTextContent('Update Set을 바꾸지 못했습니다');
});

test('is hidden for users without the admin role', async () => {
  vi.mocked(fetchCurrentUser).mockResolvedValue({ ...admin, roles: ['itil'] });
  renderPicker();
  await waitFor(() => expect(fetchCurrentUser).toHaveBeenCalled());
  expect(screen.queryByRole('button', { name: 'Update Set' })).not.toBeInTheDocument();
  expect(fetchCurrentUpdateSet).not.toHaveBeenCalled();
});
