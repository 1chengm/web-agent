export type ChannelType = 'web' | 'feishu' | 'qq_bot' | 'telegram';

export type ChannelChatScope = 'dm' | 'group';

export type ChannelIdentityScope = 'unified' | 'dm' | 'group_member';

export interface ChannelBindCodeResponse {
  code: string;
  expiresInSeconds: number;
  commandHint: string;
}

export interface ChannelBindingItem {
  id: number;
  channelType: ChannelType | string;
  appId?: string;
  identityScope: ChannelIdentityScope | string;
  externalGroupId?: string | null;
  externalUserId?: string | null;
  externalNickname?: string | null;
  lastActiveAt?: string | null;
  createdAt?: string | null;
}
