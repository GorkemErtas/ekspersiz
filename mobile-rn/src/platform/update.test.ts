import { Linking } from 'react-native';
import { api } from '../core/runtime';
import {
  checkUpdate,
  performUpdate,
  recoverPolicy,
  isCompatible,
} from './update';
jest.mock('react-native', () => ({
  Platform: { OS: 'android' },
  Linking: { openURL: jest.fn() },
}));
jest.mock('expo-application', () => ({
  applicationId: 'com.gorkem.ekspersiz.dev',
  nativeBuildVersion: '52',
}));
jest.mock('../core/runtime', () => ({ api: { request: jest.fn() } }));
jest.mock('./native', () => ({
  native: () => ({ playUpdateInfo: mockInfo, immediateUpdate: mockImmediate }),
}));
const mockInfo = jest.fn(),
  mockImmediate = jest.fn();
beforeEach(() => {
  jest.clearAllMocks();
  jest.mocked(api.request).mockResolvedValue({ minimumAndroidBuild: 53 });
  mockInfo.mockResolvedValue({
    available: false,
    inProgress: false,
    immediateAllowed: false,
  });
});
afterEach(() => jest.useRealTimers());
test('a stalled Play task falls back to backend policy within five seconds', async () => {
  jest.useFakeTimers();
  mockInfo.mockImplementationOnce(() => new Promise(() => undefined));
  const result = checkUpdate(api);
  await jest.advanceTimersByTimeAsync(5000);
  await expect(result).resolves.toEqual({
    required: true,
    pending: false,
    immediate: false,
  });
  expect(jest.getTimerCount()).toBe(0);
});
test('an interrupted immediate update is resumable', async () => {
  mockInfo.mockResolvedValue({
    available: false,
    inProgress: true,
    immediateAllowed: false,
  });
  await expect(checkUpdate(api)).resolves.toEqual({
    pending: false,
    required: true,
    immediate: true,
  });
});

test('Play and backend checks start together and preserve mandatory backend policy', async () => {
  let complete!: (value: unknown) => void;
  jest.mocked(api.request).mockImplementationOnce(
    () =>
      new Promise((resolve) => {
        complete = resolve;
      }),
  );
  mockInfo.mockRejectedValueOnce(new Error('Play unavailable'));
  const pending = checkUpdate(api);
  expect(mockInfo).toHaveBeenCalledTimes(1);
  complete({ minimumAndroidBuild: 53 });
  await expect(pending).resolves.toEqual({
    required: true,
    pending: false,
    immediate: false,
  });
});

test('backend unavailability does not hide a Play update', async () => {
  jest.mocked(api.request).mockRejectedValueOnce(new Error('offline'));
  mockInfo.mockResolvedValueOnce({
    available: true,
    inProgress: false,
    immediateAllowed: true,
  });
  await expect(checkUpdate(api)).resolves.toEqual({
    pending: true,
    required: true,
    immediate: true,
  });
});

test('two unavailable services consume one five-second startup budget', async () => {
  jest.useFakeTimers();
  jest
    .mocked(api.request)
    .mockImplementationOnce(
      () =>
        new Promise((_, reject) =>
          setTimeout(() => reject(new Error('timeout')), 5000),
        ),
    );
  mockInfo.mockImplementationOnce(() => new Promise(() => undefined));
  const result = checkUpdate(api);
  await jest.advanceTimersByTimeAsync(5000);
  await expect(result).resolves.toEqual({
    required: false,
    pending: true,
    immediate: false,
  });
  expect(jest.getTimerCount()).toBe(0);
});
test('failed native update opens the installed application listing', async () => {
  mockImmediate.mockRejectedValueOnce(new Error('not installed by Play'));
  await performUpdate({ required: true, pending: false, immediate: true });
  expect(Linking.openURL).toHaveBeenCalledWith(
    'https://play.google.com/store/apps/details?id=com.gorkem.ekspersiz.dev',
  );
});

test('concurrent cold starts share one decision and block operations until confirmed', async () => {
  jest.mocked(api.request).mockResolvedValueOnce({ minimumAndroidBuild: 52 });
  const first = checkUpdate(api);
  expect(checkUpdate(api)).toBe(first);
  expect(isCompatible()).toBe(false);
  await expect(first).resolves.toMatchObject({
    pending: false,
    required: false,
  });
  expect(isCompatible()).toBe(true);
  expect(api.request).toHaveBeenCalledTimes(1);
  expect(mockInfo).toHaveBeenCalledTimes(1);
});

test.each([
  undefined,
  {},
  { minimumAndroidBuild: 0 },
  { minimumAndroidBuild: 52.5 },
  { minimumAndroidBuild: '52' },
])('invalid policy %p remains pending', async (value) => {
  jest.mocked(api.request).mockResolvedValueOnce(value);
  expect(await checkUpdate(api)).toMatchObject({ pending: true });
  expect(isCompatible()).toBe(false);
});

test('offline recovery coalesces reconnects and enforces a newly discovered minimum', async () => {
  jest.useFakeTimers();
  jest.mocked(api.request).mockRejectedValueOnce(new Error('offline'));
  const result = jest.fn();
  const recovery = recoverPolicy(api, await checkUpdate(api), result);
  recovery.reconnect();
  recovery.reconnect();
  await jest.runAllTimersAsync();
  expect(result).toHaveBeenCalledWith(
    expect.objectContaining({ required: true, pending: false }),
  );
  expect(isCompatible()).toBe(false);
  expect(api.request).toHaveBeenCalledTimes(2);
  expect(mockInfo).toHaveBeenCalledTimes(1);
});

test('sleeping backend recovers on a timed retry without repeating Play', async () => {
  jest.useFakeTimers();
  jest
    .mocked(api.request)
    .mockRejectedValueOnce(new Error('unavailable'))
    .mockResolvedValueOnce({ minimumAndroidBuild: 52 });
  const result = jest.fn();
  recoverPolicy(api, await checkUpdate(api), result);
  await jest.advanceTimersByTimeAsync(2000);
  expect(result).toHaveBeenCalledWith(
    expect.objectContaining({ required: false, pending: false }),
  );
  expect(isCompatible()).toBe(true);
  expect(mockInfo).toHaveBeenCalledTimes(1);
});

test('persistent outage exhausts three retries and one reconnect without a storm', async () => {
  jest.useFakeTimers();
  jest.mocked(api.request).mockRejectedValue(new Error('offline'));
  const recovery = recoverPolicy(api, await checkUpdate(api), jest.fn());
  await jest.runAllTimersAsync();
  expect(api.request).toHaveBeenCalledTimes(4);
  recovery.reconnect();
  await jest.runAllTimersAsync();
  recovery.reconnect();
  expect(api.request).toHaveBeenCalledTimes(5);
  expect(jest.getTimerCount()).toBe(0);
  expect(isCompatible()).toBe(false);
});

test('a late compatible response cannot override the next mandatory decision', async () => {
  jest.useFakeTimers();
  let finish!: (value: unknown) => void;
  jest.mocked(api.request).mockImplementationOnce(
    () =>
      new Promise((resolve) => {
        finish = resolve;
      }),
  );
  const first = checkUpdate(api);
  await jest.advanceTimersByTimeAsync(5000);
  expect(await first).toMatchObject({ pending: true });
  expect(jest.mocked(api.request).mock.calls[0]?.[1]?.signal?.aborted).toBe(
    true,
  );
  expect(await checkUpdate(api)).toMatchObject({ required: true });
  finish({ minimumAndroidBuild: 1 });
  await Promise.resolve();
  expect(isCompatible()).toBe(false);
});

test('reconnection after the scheduled retries restores compatibility', async () => {
  jest.useFakeTimers();
  jest.mocked(api.request).mockRejectedValue(new Error('offline'));
  const result = jest.fn();
  const recovery = recoverPolicy(api, await checkUpdate(api), result);
  await jest.runAllTimersAsync();
  jest.mocked(api.request).mockResolvedValueOnce({ minimumAndroidBuild: 52 });
  recovery.reconnect();
  await jest.runAllTimersAsync();
  expect(isCompatible()).toBe(true);
  expect(result).toHaveBeenLastCalledWith(
    expect.objectContaining({ pending: false, required: false }),
  );
});

test('unmount cancels scheduled recovery and ignores late callbacks', async () => {
  jest.useFakeTimers();
  jest.mocked(api.request).mockRejectedValueOnce(new Error('offline'));
  const result = jest.fn();
  const recovery = recoverPolicy(api, await checkUpdate(api), result);
  recovery.stop();
  recovery.reconnect();
  await jest.runAllTimersAsync();
  expect(result).not.toHaveBeenCalled();
  expect(api.request).toHaveBeenCalledTimes(1);
});
