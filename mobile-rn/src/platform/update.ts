import { Linking, Platform } from 'react-native';
import {
  applicationId,
  nativeApplicationVersion,
  nativeBuildVersion,
} from 'expo-application';
import type { Api } from '../core/api';
import { native } from './native';
export interface UpdateStatus {
  required: boolean;
  immediate: boolean;
  pending: boolean;
}

let compatible = Platform.OS !== 'android';
export const isCompatible = () => compatible;
let inFlight: Promise<UpdateStatus> | undefined;

async function withinBudget<T>(request: Promise<T>, abort?: () => void) {
  let timer: ReturnType<typeof setTimeout> | undefined;
  try {
    return await Promise.race([
      request,
      new Promise<never>((_, reject) => {
        timer = setTimeout(() => {
          abort?.();
          reject(new Error('Güncelleme kontrolü zaman aşımına uğradı.'));
        }, 5000);
      }),
    ]);
  } finally {
    clearTimeout(timer);
  }
}

async function readPolicy(
  api: Api,
  previous?: UpdateStatus,
): Promise<UpdateStatus> {
  const controller = new AbortController();
  const [backend, play] = await Promise.allSettled([
    withinBudget(
      api.request<{ minimumAndroidBuild: number }>('/app/version', {
        auth: false,
        timeout: 5000,
        signal: controller.signal,
      }),
      () => controller.abort(),
    ),
    previous ? undefined : withinBudget(native().playUpdateInfo()),
  ]);
  const minimum =
    backend.status === 'fulfilled'
      ? backend.value?.minimumAndroidBuild
      : undefined;
  const build = Number(nativeBuildVersion);
  const pending =
    !Number.isSafeInteger(minimum) ||
    !minimum ||
    minimum < 1 ||
    !Number.isSafeInteger(build) ||
    build < 1;
  const update = play.status === 'fulfilled' ? play.value : undefined;
  const required = !!(
    previous?.required ||
    update?.available ||
    update?.inProgress ||
    (minimum !== undefined && !pending && build < minimum)
  );
  compatible = !pending && !required;
  return {
    required,
    pending,
    immediate:
      previous?.immediate ?? !!(update?.immediateAllowed || update?.inProgress),
  };
}

export function checkUpdate(
  api: Api,
  previous?: UpdateStatus,
): Promise<UpdateStatus> {
  if (Platform.OS !== 'android')
    return Promise.resolve({
      required: false,
      immediate: false,
      pending: false,
    });
  if (!inFlight) {
    compatible = false;
    inFlight = readPolicy(api, previous).finally(() => {
      inFlight = undefined;
    });
  }
  return inFlight;
}

// Only a pending policy is retried. A connectivity transition can advance
// one scheduled attempt or trigger one last check after a prolonged outage.
export function recoverPolicy(
  api: Api,
  initial: UpdateStatus,
  onResult: (status: UpdateStatus) => void,
) {
  const delays = [2000, 5000, 10000];
  let timer: ReturnType<typeof setTimeout> | undefined;
  let stopped = false;
  let checking = false;
  let finalReconnect = true;
  let status = initial;
  const attempt = async () => {
    timer = undefined;
    checking = true;
    status = await checkUpdate(api, status);
    checking = false;
    if (stopped) return;
    onResult(status);
    schedule();
  };
  function schedule() {
    if (!status.pending || status.required || !delays.length) return;
    timer = setTimeout(attempt, delays.shift());
  }
  schedule();
  return {
    reconnect() {
      if (stopped || checking || !status.pending || status.required) return;
      if (timer === undefined) {
        if (!finalReconnect) return;
        finalReconnect = false;
      }
      clearTimeout(timer);
      void attempt();
    },
    stop() {
      stopped = true;
      clearTimeout(timer);
    },
  };
}
export async function performUpdate(status: UpdateStatus) {
  if (status.immediate) {
    try {
      if (await native().immediateUpdate()) return;
    } catch {
      /* Store is the supported fallback. */
    }
  }
  await Linking.openURL(
    `https://play.google.com/store/apps/details?id=${encodeURIComponent(applicationId ?? 'com.gorkem.ekspersiz')}`,
  );
}
export const appVersion = () =>
  `${nativeApplicationVersion ?? '1.0.0'} (${nativeBuildVersion ?? '52'})`;
