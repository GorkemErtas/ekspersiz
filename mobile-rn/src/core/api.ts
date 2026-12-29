import { isRecord } from './contracts';
import { Session, StaleSessionError } from './session';
import { clearProtectedMedia } from './protectedResources';

export class ApiError extends Error {
  constructor(
    public status: number,
    message: string,
    public code?: string,
  ) {
    super(message);
  }
}

interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE';
  body?: unknown;
  auth?: boolean;
  timeout?: number;
  signal?: AbortSignal;
  binary?: boolean;
}

/** No automatic retries: mutations may consume credits or start paid analysis. */
export class Api {
  constructor(
    private baseUrl: string,
    private session: Session,
    private transport: typeof fetch = fetch,
    private compatible: () => boolean = () => true,
  ) {
    const url = new URL(baseUrl);
    if (
      !['http:', 'https:'].includes(url.protocol) ||
      url.username ||
      url.password ||
      url.search ||
      url.hash
    ) {
      throw new Error('API adresi geçersiz.');
    }
    this.baseUrl = baseUrl.replace(/\/$/, '');
  }
  async request<T = unknown>(
    path: string,
    options: RequestOptions = {},
  ): Promise<T> {
    if (
      !path.startsWith('/') ||
      path.startsWith('//') ||
      path.includes('://') ||
      path.includes('\\')
    ) {
      throw new Error('API yolu geçersiz.');
    }
    const policy =
      path === '/app/version' &&
      options.auth === false &&
      (!options.method || options.method === 'GET') &&
      options.body === undefined;
    if (!policy && !this.compatible())
      throw new ApiError(503, 'Güncelleme kontrolü tamamlanmadı.');
    const snapshot = this.session.getSnapshot();
    const auth = options.auth !== false;
    const controller = new AbortController();
    const untrack = this.session.track(controller);
    const abort = () => controller.abort();
    options.signal?.addEventListener('abort', abort, { once: true });
    if (options.signal?.aborted) controller.abort();
    let timedOut = false;
    const timer = setTimeout(() => {
      timedOut = true;
      controller.abort();
    }, options.timeout ?? 30_000);
    try {
      const multipart =
        typeof FormData !== 'undefined' && options.body instanceof FormData;
      const response = await this.transport(`${this.baseUrl}${path}`, {
        method: options.method ?? 'GET',
        headers: {
          Accept: 'application/json',
          ...(policy ? { 'Cache-Control': 'no-cache' } : {}),
          ...(!multipart ? { 'Content-Type': 'application/json' } : {}),
          ...(auth ? { 'X-Workspace': 'PERSONAL' } : {}),
          ...(auth && snapshot.token
            ? { Authorization: `Bearer ${snapshot.token}` }
            : {}),
        },
        ...(options.body !== undefined
          ? {
              body: multipart
                ? (options.body as FormData)
                : JSON.stringify(options.body),
            }
          : {}),
        signal: controller.signal,
      });
      this.session.check(snapshot.generation);
      // Pin requests during the rollback window. Legacy servers default to the user's last membership.
      const scope = response.headers.get('x-workspace');
      if (auth && response.ok && scope && scope !== 'PERSONAL')
        throw new ApiError(503, 'Sunucu hesabınızı doğrulamadı.');
      if (response.ok && options.binary) {
        const limit = 10 * 1024 * 1024;
        if (Number(response.headers.get('content-length')) > limit)
          throw new ApiError(413, 'Görsel çok büyük.');
        if (response.body?.getReader) {
          const reader = response.body.getReader(),
            chunks: Uint8Array[] = [];
          let total = 0;
          try {
            while (true) {
              const part = await reader.read();
              this.session.check(snapshot.generation);
              if (part.done) break;
              total += part.value.byteLength;
              if (total > limit) throw new ApiError(413, 'Görsel çok büyük.');
              chunks.push(part.value);
            }
          } catch (error) {
            try {
              await reader.cancel();
            } catch {
              /* The request may already have been aborted on a scope change. */
            }
            throw error;
          } finally {
            reader.releaseLock();
          }
          const bytes = new Uint8Array(total);
          let offset = 0;
          for (const chunk of chunks) {
            bytes.set(chunk, offset);
            offset += chunk.byteLength;
          }
          return bytes.buffer as T;
        }
        const bytes = await response.arrayBuffer();
        this.session.check(snapshot.generation);
        if (bytes.byteLength > limit)
          throw new ApiError(413, 'Görsel çok büyük.');
        return bytes as T;
      }
      const raw = await response.text();
      this.session.check(snapshot.generation);
      let body: unknown;
      try {
        body = raw ? (JSON.parse(raw) as unknown) : undefined;
      } catch {
        body = undefined;
      }
      if (!response.ok) {
        const errors =
          isRecord(body) && isRecord(body.validationErrors)
            ? body.validationErrors
            : undefined;
        const code = typeof errors?.code === 'string' ? errors.code : undefined;
        if (auth && response.status === 401) {
          if (snapshot.token !== this.session.getSnapshot().token)
            throw new StaleSessionError();
          await this.session.logout();
        }
        if (auth && response.status === 403) clearProtectedMedia();
        const message = isRecord(body)
          ? (body.message ?? body.detail ?? body.error)
          : undefined;
        throw new ApiError(
          response.status,
          typeof message === 'string'
            ? message
            : response.status === 401
              ? 'Oturumunuz sona erdi. Lütfen tekrar giriş yapın.'
              : 'Sunucu işlemi tamamlayamadı.',
          code,
        );
      }
      if (path === '/auth/change-password') {
        const authorization = response.headers.get('authorization');
        if (
          authorization?.startsWith('Bearer ') &&
          authorization.slice(7).trim()
        ) {
          await this.session.rotateToken(
            authorization.slice(7),
            snapshot.generation,
          );
        } else {
          // Older servers revoke tokens without providing a replacement.
          await this.session.logout();
        }
      }
      if (raw && body === undefined)
        throw new ApiError(502, 'Sunucudan geçersiz yanıt alındı.');
      return body as T;
    } catch (error) {
      if (!(error instanceof ApiError)) this.session.check(snapshot.generation);
      if (timedOut)
        throw new ApiError(408, 'Sunucu yanıt vermedi. Lütfen tekrar deneyin.');
      if (error instanceof TypeError)
        throw new ApiError(
          0,
          'Sunucuya bağlanılamadı. İnternet bağlantınızı kontrol edin.',
        );
      throw error;
    } finally {
      clearTimeout(timer);
      options.signal?.removeEventListener('abort', abort);
      untrack();
    }
  }
}
