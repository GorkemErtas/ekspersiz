export interface UserProfile {
  id: number;
  fullName: string;
  email: string;
  subscriptionPlan: string;
}

export interface AuthResponse extends Omit<UserProfile, 'id'> {
  userId: number;
  accessToken: string;
  tokenType: string;
  expiresIn: number;
}

export function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

export function parseProfile(value: unknown, login = false): UserProfile {
  if (!isRecord(value)) throw new Error('Kullanıcı bilgileri alınamadı.');
  const id = login ? value.userId : value.id;
  if (
    !Number.isSafeInteger(id) ||
    (id as number) <= 0 ||
    typeof value.fullName !== 'string' ||
    typeof value.email !== 'string' ||
    typeof value.subscriptionPlan !== 'string' ||
    !['FREE', 'PLUS', 'PRO'].includes(value.subscriptionPlan)
  ) {
    throw new Error('Sunucudan geçersiz kullanıcı bilgisi alındı.');
  }
  return {
    id: id as number,
    fullName: value.fullName,
    email: value.email,
    subscriptionPlan: value.subscriptionPlan,
  };
}
