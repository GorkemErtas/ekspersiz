import { QueryClient } from '@tanstack/react-query';
import { parseProfile, type UserProfile } from './contracts';
import { Session, StaleSessionError, type SessionStorage } from './session';

export const user: UserProfile = {
  id: 1,
  fullName: 'Deniz Yılmaz',
  email: 'deniz@example.com',
  subscriptionPlan: 'PRO',
};
function setup() {
  const values = new Map<string, string>();
  const storage: SessionStorage = {
    get: jest.fn(async (key) => values.get(key) ?? null),
    set: jest.fn(async (key, value) => {
      values.set(key, value);
    }),
    remove: jest.fn(async (key) => {
      values.delete(key);
    }),
  };
  const query = new QueryClient();
  const clear = jest.fn(() => query.clear());
  return {
    values,
    storage,
    query,
    clear,
    session: new Session(storage, clear),
  };
}
async function login(session: Session, profile = user) {
  const generation = session.beginLogin();
  await session.authenticate('token', profile, generation);
}
function deferred<T>() {
  let resolve!: (value: T) => void;
  const promise = new Promise<T>((done) => {
    resolve = done;
  });
  return { promise, resolve };
}

test('old preferences are erased on login and never determine the account', async () => {
  const { session, values } = setup();
  values.set('workspace.user.1', 'BUSINESS');
  await login(session);
  expect(values.has('workspace.user.1')).toBe(false);
  expect(session.getSnapshot().profile).toEqual(user);
  expect(session.getSnapshot()).not.toHaveProperty('workspace');
});
test('restoring a token clears old preferences even without a new login', async () => {
  const { session, values } = setup();
  values.set('workspace.user.1', 'PERSONAL');
  values.set('access_token', 'token');
  await session.restore();
  await session.refreshProfile(async () => user);
  expect(values.has('workspace.user.1')).toBe(false);
  expect(session.getSnapshot().token).toBe('token');
});
test('unsupported plans fail closed and obsolete profile fields are discarded', () => {
  expect(() =>
    parseProfile({ ...user, subscriptionPlan: 'BUSINESS' }),
  ).toThrow();
  expect(parseProfile({ ...user, businessAccount: { id: 9 } })).toEqual(user);
});
test('account changes abort work and evict private records', async () => {
  const { session, query } = setup();
  await login(session);
  const controller = new AbortController();
  session.track(controller);
  query.setQueryData(['private-report'], 'private');
  await login(session, { ...user, id: 2 });
  expect(controller.signal.aborted).toBe(true);
  expect(query.getQueryData(['private-report'])).toBeUndefined();
});
test('plan refresh during reconciliation retains request generation', async () => {
  const { session } = setup();
  await login(session);
  const generation = session.getSnapshot().generation;
  await session.refreshProfile(async () => ({
    ...user,
    subscriptionPlan: 'FREE',
  }));
  expect(session.getSnapshot().generation).toBe(generation);
});
test('older profile response cannot overwrite a newer refresh', async () => {
  const { session } = setup();
  await login(session);
  const old = deferred<UserProfile>();
  const request = session.refreshProfile(() => old.promise);
  await session.refreshProfile(async () => ({
    ...user,
    fullName: 'Yeni İsim',
  }));
  old.resolve(user);
  await expect(request).rejects.toBeInstanceOf(StaleSessionError);
  expect(session.getSnapshot().profile?.fullName).toBe('Yeni İsim');
});
test('logout cancels in-flight requests and blocks stale login acceptance', async () => {
  const { session } = setup();
  const generation = session.beginLogin();
  const controller = new AbortController();
  session.track(controller);
  await session.logout();
  expect(controller.signal.aborted).toBe(true);
  await expect(
    session.authenticate('old', user, generation),
  ).rejects.toBeInstanceOf(StaleSessionError);
});
test('secure writes serialize so pending login cannot resurrect credentials after logout', async () => {
  const { session, storage, values } = setup();
  const gate = deferred<void>();
  storage.set = jest.fn(async (key, value) => {
    await gate.promise;
    values.set(key, value);
  });
  const generation = session.beginLogin();
  const acceptance = session.authenticate('old', user, generation);
  await Promise.resolve();
  await Promise.resolve();
  const rejection =
    expect(acceptance).rejects.toBeInstanceOf(StaleSessionError);
  const logout = session.logout();
  gate.resolve();
  await rejection;
  await logout;
  expect(values.has('access_token')).toBe(false);
});
test('stale profile requests cannot cross a new login', async () => {
  const { session } = setup();
  await login(session);
  const pending = deferred<UserProfile>();
  const refresh = session.refreshProfile(() => pending.promise);
  await login(session, { ...user, id: 2 });
  pending.resolve(user);
  await expect(refresh).rejects.toBeInstanceOf(StaleSessionError);
  expect(session.getSnapshot().profile?.id).toBe(2);
});
