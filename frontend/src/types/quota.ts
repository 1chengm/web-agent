export interface UserQuota {
  userId: number;
  resourceCode: string;
  quotaTier: number;
  quotaTierLabel: string;
  unlimited: boolean;
  totalAmount: number;
  frozenAmount: number;
  usedAmount: number;
  availableAmount: number;
  cacheReadDiscount: number;
  updatedAt?: string | null;
}

export type QuotaActionType = 'GRANT' | 'FREEZE' | 'SETTLE' | 'RELEASE' | 'ADJUST';

export interface QuotaLedgerItem {
  id: number;
  userId: number;
  resourceCode: string;
  bizNo: string;
  freezeBizNo?: string | null;
  actionType: QuotaActionType | string;
  amount: number;
  releasedFrozen: number;
  availableAfter: number;
  remark?: string | null;
  createdAt: string;
}

export interface QuotaLedgerPage {
  items: QuotaLedgerItem[];
  total: number;
  page: number;
  size: number;
}

export interface QuotaOperationPayload {
  userId: number;
  resourceCode?: string;
  bizNo?: string;
  amount?: number;
  quotaTier?: number;
  syncBaseline?: boolean;
  remark?: string;
}

export interface UserSummary {
  id: number;
  email?: string | null;
  nickname: string;
  avatarUrl?: string | null;
  status: number;
  roles: string[];
  quotaTier: number;
  quotaTierLabel: string;
  unlimited: boolean;
  totalAmount: number;
  frozenAmount: number;
  usedAmount: number;
  availableAmount: number;
  lastLoginAt?: string | null;
  createdAt?: string | null;
}

export interface UserPage {
  items: UserSummary[];
  total: number;
  page: number;
  size: number;
}
