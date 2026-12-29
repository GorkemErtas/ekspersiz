import type { UserProfile } from './contracts';

export interface SessionState {
  ready: boolean;
  token: string | null;
  profile: UserProfile | null;
  generation: number;
}

export class StaleSessionError extends Error {
  constructor() {
    super('Oturum değişti. İşlemi yeniden açın.');
  }
}

export interface SessionStorage {
  get(key: string): Promise<string | null>;
  set(key: string, value: string): Promise<void>;
  remove(key: string): Promise<void>;
}

/** One native credential queue: old writes cannot finish after logout/new login. */
export class Session {
  private state: SessionState = {
    ready: false,
    token: null,
    profile: null,
    generation: 0,
  };
  private listeners = new Set<() => void>();
  private controllers = new Set<AbortController>();
  private writes: Promise<void> = Promise.resolve();
  private profileRequest = 0;
  constructor(
    private storage: SessionStorage,
    private clearProtectedData: () => void,
  ) {}

  getSnapshot = (): SessionState => this.state;
  subscribe = (listener: () => void): (() => void) => {
    this.listeners.add(listener);
    return () => this.listeners.delete(listener);
  };
  check(generation: number): void {
    if (this.state.generation !== generation) throw new StaleSessionError();
  }
  track(controller: AbortController): () => void {
    this.controllers.add(controller);
    return () => this.controllers.delete(controller);
  }
  private publish(next: Partial<SessionState>, boundary = false): void {
    if (boundary) {
      for (const controller of this.controllers) controller.abort();
      this.controllers.clear();
      this.profileRequest++;
      this.clearProtectedData();
    }
    this.state = {
      ...this.state,
      ...next,
      generation: this.state.generation + (boundary ? 1 : 0),
    };
    for (const listener of this.listeners) listener();
  }
  private write(action: () => Promise<void>): Promise<void> {
    const next = this.writes.then(action);
    this.writes = next.catch(() => undefined);
    return next;
  }
  async restore(): Promise<void> {
    const generation = this.state.generation;
    const token = await this.storage.get('access_token');
    this.check(generation);
    this.publish({ token, ready: true });
  }
  beginLogin(): number {
    this.publish({ token: null, profile: null, ready: true }, true);
    // Queue synchronously; a later successful login writes after this removal.
    void this.write(() => this.storage.remove('access_token')).catch(
      () => undefined,
    );
    return this.state.generation;
  }
  async authenticate(
    token: string,
    profile: UserProfile,
    generation: number,
  ): Promise<void> {
    this.check(generation);
    if (!token.trim())
      throw new Error('Sunucudan geçerli bir erişim anahtarı alınamadı.');
    await this.write(() => this.storage.set('access_token', token));
    this.check(generation);
    await this.clearLegacyPreference(profile.id);
    this.check(generation);
    this.publish({ token, profile }, true);
  }
  async logout(): Promise<void> {
    this.publish({ token: null, profile: null, ready: true }, true);
    await this.write(() => this.storage.remove('access_token'));
  }
  async rotateToken(token: string, generation: number): Promise<void> {
    this.check(generation);
    await this.write(() => this.storage.set('access_token', token));
    this.check(generation);
    this.publish({ token });
  }
  async refreshProfile(load: () => Promise<UserProfile>): Promise<void> {
    const request = ++this.profileRequest;
    const generation = this.state.generation;
    const profile = await load();
    this.check(generation);
    if (request !== this.profileRequest) throw new StaleSessionError();
    if (this.state.profile && profile.id !== this.state.profile.id)
      throw new Error('Kullanıcı kimliği değişti.');
    if (!this.state.profile) {
      await this.clearLegacyPreference(profile.id);
      this.check(generation);
      if (request !== this.profileRequest) throw new StaleSessionError();
    }
    // A profile refresh must not interrupt a payment or an in-flight request.
    this.publish({ profile });
  }
  private clearLegacyPreference(id: number) {
    return this.write(() => this.storage.remove(`workspace.user.${id}`)).catch(
      () => undefined,
    );
  }
}
