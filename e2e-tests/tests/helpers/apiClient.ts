import { env } from './env.ts';

export type AuthMode = 'cookie' | 'bearer' | 'both' | 'none';
export type ConversationMode = 'chat' | 'web_app';

export interface UserDto {
  id: number;
  username: string;
}

export interface AuthRegisterResponse {
  user: UserDto;
}

export interface AuthLoginResponse {
  token: string;
  user: UserDto;
}

export interface ArtifactSummary {
  id?: number;
  artifactId?: number;
  kind?: string;
  status?: string;
  title?: string;
  version?: number;
  siteId?: number;
  previewUrl?: string;
  downloadUrl?: string | null;
  meta?: Record<string, unknown>;
}

export interface SiteDto {
  id: number;
  userId?: number;
  conversationId?: number;
  title?: string;
  workspaceRef?: string;
  currentVersion: number | null;
  previewVersion: number | null;
  status: string;
  publishUrl?: string | null;
  previewUrl?: string | null;
}

export interface ConversationDto {
  id: number;
  userId?: number;
  agentId?: string;
  mode: ConversationMode | string;
  parentConversationId?: number | null;
  seedContext?: string | null;
  title: string;
  sessionId: string;
  siteId?: number | null;
  lastMessageAt?: string;
  messageCount?: number;
}

export interface ConversationListResponse {
  items: ConversationDto[];
  total: number;
}

export interface ConversationDetailResponse {
  conversation: ConversationDto;
  latestArtifact: ArtifactSummary | null;
  site?: SiteDto | null;
}

export interface MessageBlock {
  type: string;
  text?: string;
  artifactId?: number;
  kind?: string;
  siteId?: number;
  version?: number;
  previewUrl?: string;
  [key: string]: unknown;
}

export interface MessageDto {
  id: number;
  conversationId?: number;
  turnId?: number;
  role: 'user' | 'assistant' | 'system' | 'tool' | string;
  blocks: MessageBlock[];
  textPreview?: string;
  finishReason?: string | null;
  finish_reason?: string | null;
  createdAt?: string;
}

export interface MessageListResponse {
  items: MessageDto[];
  hasMore: boolean;
}

export interface ForkResponse {
  id: number;
  parentConversationId: number;
  mode: ConversationMode | string;
  seedContext?: string | null;
  siteId?: number | null;
  sessionId?: string;
  title?: string;
}

export interface TurnSubmitResponse {
  turnId: number;
  status?: string;
}

export interface TurnStopResponse {
  turnId: number;
  status: string;
}

export interface DeployVersionDto {
  id?: number;
  version: number;
  status: string;
  contentHash: string;
  fileCount: number;
  sizeBytes: number;
  createdAt?: string;
  activatedAt?: string | null;
  previewUrl?: string;
}

export interface SiteFileNode {
  name: string;
  path: string;
  type?: 'file' | 'directory' | 'dir' | string;
  size?: number;
  children?: SiteFileNode[];
}

export interface SiteFileContentResponse {
  path: string;
  content: string;
}

export interface ParsedSetCookie {
  name: string;
  value: string;
  attributes: Map<string, string | true>;
}

export interface ApiResponse<T = unknown> {
  status: number;
  headers: Headers;
  rawText: string;
  data: T;
  durationMs: number;
  setCookies: string[];
}

export interface RequestOptions {
  body?: unknown;
  rawBody?: string;
  headers?: Record<string, string>;
  authMode?: AuthMode;
  redirect?: RequestRedirect;
  baseUrlOverride?: string;
  timeoutMs?: number;
}

export function parseSetCookieHeader(line: string): ParsedSetCookie {
  const parts = line.split(';').map((p) => p.trim());
  const [nameValue, ...attrParts] = parts;
  const eqIdx = (nameValue ?? '').indexOf('=');
  const name = eqIdx >= 0 ? nameValue.slice(0, eqIdx).trim() : (nameValue ?? '').trim();
  const value = eqIdx >= 0 ? nameValue.slice(eqIdx + 1).trim() : '';
  const attributes = new Map<string, string | true>();
  for (const attr of attrParts) {
    if (!attr) continue;
    const attrEq = attr.indexOf('=');
    if (attrEq >= 0) {
      attributes.set(attr.slice(0, attrEq).trim().toLowerCase(), attr.slice(attrEq + 1).trim());
    } else {
      attributes.set(attr.toLowerCase(), true);
    }
  }
  return { name, value, attributes };
}

function getSetCookieHeaders(headers: Headers): string[] {
  const withMethod = headers as Headers & { getSetCookie?: () => string[] };
  if (typeof withMethod.getSetCookie === 'function') {
    return withMethod.getSetCookie();
  }
  const single = headers.get('set-cookie');
  return single ? [single] : [];
}

function unwrapPayload<T>(parsed: unknown): T {
  if (parsed !== null && typeof parsed === 'object' && !Array.isArray(parsed)) {
    const obj = parsed as Record<string, unknown>;
    const keys = Object.keys(obj);
    if (
      'code' in obj &&
      'data' in obj &&
      typeof obj.code === 'number' &&
      keys.length <= 4 &&
      obj.data !== undefined &&
      obj.data !== null
    ) {
      return obj.data as T;
    }
  }
  return parsed as T;
}

export function extractSiteId(
  detail?: Partial<ConversationDetailResponse> | null,
  conv?: Partial<ConversationDto> | null,
): number | undefined {
  if (detail?.site?.id && detail.site.id > 0) return detail.site.id;
  if (detail?.conversation?.siteId && detail.conversation.siteId > 0) {
    return detail.conversation.siteId;
  }
  if (conv?.siteId && conv.siteId > 0) return conv.siteId;
  const metaSiteId = detail?.latestArtifact?.meta?.siteId;
  if (typeof metaSiteId === 'number' && metaSiteId > 0) return metaSiteId;
  if (detail?.latestArtifact?.siteId && detail.latestArtifact.siteId > 0) {
    return detail.latestArtifact.siteId;
  }
  return undefined;
}

export function flattenFilePaths(nodes: unknown): string[] {
  const paths: string[] = [];
  const visit = (item: unknown): void => {
    if (!item) return;
    if (Array.isArray(item)) {
      for (const child of item) visit(child);
      return;
    }
    if (typeof item === 'string') {
      paths.push(item);
      return;
    }
    if (typeof item === 'object') {
      const node = item as Record<string, unknown>;
      if (Array.isArray(node.children) && node.children.length > 0) {
        for (const child of node.children) visit(child);
        return;
      }
      if (Array.isArray(node.files)) {
        for (const child of node.files) visit(child);
        return;
      }
      if (Array.isArray(node.items)) {
        for (const child of node.items) visit(child);
        return;
      }
      if (typeof node.path === 'string' && node.type !== 'directory' && node.type !== 'dir') {
        paths.push(node.path);
      } else if (typeof node.name === 'string' && !node.children) {
        paths.push(node.name);
      }
    }
  };
  visit(nodes);
  return paths;
}

export class ApiClient {
  public readonly baseUrl: string;
  public readonly backendUrl: string | undefined;
  public token: string | undefined;
  public user: UserDto | undefined;
  public cookies = new Map<string, string>();
  public defaultAuthMode: AuthMode = 'both';

  constructor(
    baseUrl = env.baseUrl,
    backendUrl?: string,
    defaultAuthMode: AuthMode = 'both',
  ) {
    this.baseUrl = baseUrl.replace(/\/+$/, '');
    const resolvedBackendUrl = arguments.length >= 2 ? backendUrl : env.backendUrl;
    this.backendUrl = resolvedBackendUrl ? resolvedBackendUrl.replace(/\/+$/, '') : undefined;
    this.defaultAuthMode = defaultAuthMode;
  }

  public get cookieHeader(): string | undefined {
    if (this.cookies.size === 0) return undefined;
    return Array.from(this.cookies.entries())
      .map(([k, v]) => `${k}=${v}`)
      .join('; ');
  }

  public clearSession(): void {
    this.token = undefined;
    this.user = undefined;
    this.cookies.clear();
  }

  public async request<T = unknown>(
    method: string,
    path: string,
    opts: RequestOptions = {},
  ): Promise<ApiResponse<T>> {
    const base = (opts.baseUrlOverride ?? this.baseUrl).replace(/\/+$/, '');
    const normalizedPath = path.startsWith('/') ? path : `/${path}`;
    const url = `${base}${normalizedPath}`;
    const authMode = opts.authMode ?? this.defaultAuthMode;

    const headers = new Headers(opts.headers ?? {});
    if (
      (authMode === 'bearer' || authMode === 'both') &&
      this.token &&
      !headers.has('Authorization')
    ) {
      headers.set('Authorization', `Bearer ${this.token}`);
    }
    if ((authMode === 'cookie' || authMode === 'both') && !headers.has('Cookie')) {
      const ch = this.cookieHeader;
      if (ch) headers.set('Cookie', ch);
    }

    let bodyPayload: string | undefined;
    if (opts.rawBody !== undefined) {
      bodyPayload = opts.rawBody;
      if (!headers.has('Content-Type')) {
        headers.set('Content-Type', 'application/json');
      }
    } else if (opts.body !== undefined) {
      bodyPayload = JSON.stringify(opts.body);
      if (!headers.has('Content-Type')) {
        headers.set('Content-Type', 'application/json');
      }
    }

    const start = performance.now();
    const res = await fetch(url, {
      method,
      headers,
      body: bodyPayload,
      redirect: opts.redirect ?? 'follow',
      signal: opts.timeoutMs ? AbortSignal.timeout(opts.timeoutMs) : undefined,
    });
    const rawText = await res.text();
    const durationMs = performance.now() - start;

    const setCookies = getSetCookieHeaders(res.headers);
    for (const sc of setCookies) {
      const parsed = parseSetCookieHeader(sc);
      if (!parsed.name) continue;
      const maxAge = parsed.attributes.get('max-age');
      if (parsed.value === '' || maxAge === '0') {
        this.cookies.delete(parsed.name);
      } else {
        this.cookies.set(parsed.name, parsed.value);
      }
    }

    let data: unknown = rawText;
    if (rawText.trim().length > 0) {
      try {
        data = unwrapPayload<T>(JSON.parse(rawText));
      } catch {
        data = rawText;
      }
    } else {
      data = null;
    }

    return {
      status: res.status,
      headers: res.headers,
      rawText,
      data: data as T,
      durationMs,
      setCookies,
    };
  }

  public async register(
    username: string,
    password: string,
  ): Promise<ApiResponse<AuthRegisterResponse>> {
    return this.request<AuthRegisterResponse>('POST', '/api/auth/register', {
      body: { username, password },
      authMode: 'none',
    });
  }

  public async login(
    username: string,
    password: string,
  ): Promise<ApiResponse<AuthLoginResponse>> {
    const res = await this.request<AuthLoginResponse>('POST', '/api/auth/login', {
      body: { username, password },
      authMode: 'none',
    });
    if (res.status >= 200 && res.status < 300 && res.data && typeof res.data === 'object') {
      if (res.data.token) {
        this.token = res.data.token;
        if (!this.cookies.has('access_token')) {
          this.cookies.set('access_token', res.data.token);
        }
      }
      if (res.data.user) {
        this.user = res.data.user;
      }
    }
    return res;
  }

  public async logout(authMode: AuthMode = 'both'): Promise<ApiResponse<unknown>> {
    return this.request('POST', '/api/auth/logout', { authMode });
  }

  public async me(authMode?: AuthMode, customHeaders?: Record<string, string>): Promise<ApiResponse<UserDto>> {
    return this.request<UserDto>('GET', '/api/auth/me', {
      authMode,
      headers: customHeaders,
    });
  }

  public async checkSiteAuthzDirect(
    originalUri?: string,
    cookieValue?: string,
  ): Promise<ApiResponse<unknown>> {
    if (!this.backendUrl) {
      throw new Error('BACKEND_URL is not configured');
    }
    const headers: Record<string, string> = {};
    if (originalUri !== undefined) {
      headers['X-Original-URI'] = originalUri;
    }
    if (cookieValue !== undefined) {
      headers['Cookie'] = `access_token=${cookieValue}`;
    } else if (this.cookies.has('access_token')) {
      headers['Cookie'] = `access_token=${this.cookies.get('access_token')}`;
    } else if (this.token) {
      headers['Cookie'] = `access_token=${this.token}`;
    }
    return this.request('GET', '/internal/site-authz', {
      baseUrlOverride: this.backendUrl,
      authMode: 'none',
      redirect: 'manual',
      headers,
    });
  }

  public async createConversation(
    mode: string,
    title?: string,
  ): Promise<ApiResponse<ConversationDto>> {
    const body: Record<string, unknown> = { mode };
    if (title !== undefined) body.title = title;
    return this.request<ConversationDto>('POST', '/api/chat/conversations', { body });
  }

  public async listConversations(params?: {
    page?: number;
    size?: number;
  }): Promise<ApiResponse<ConversationListResponse>> {
    const qs = new URLSearchParams();
    if (params?.page !== undefined) qs.set('page', String(params.page));
    if (params?.size !== undefined) qs.set('size', String(params.size));
    const query = qs.toString();
    return this.request<ConversationListResponse>(
      'GET',
      `/api/chat/conversations${query ? `?${query}` : ''}`,
    );
  }

  public async getConversation(
    id: number | string,
  ): Promise<ApiResponse<ConversationDetailResponse>> {
    return this.request<ConversationDetailResponse>('GET', `/api/chat/conversations/${id}`);
  }

  public async getMessages(
    id: number | string,
    params?: { beforeId?: number; limit?: number },
  ): Promise<ApiResponse<MessageListResponse>> {
    const qs = new URLSearchParams();
    if (params?.beforeId !== undefined) qs.set('beforeId', String(params.beforeId));
    if (params?.limit !== undefined) qs.set('limit', String(params.limit));
    const query = qs.toString();
    return this.request<MessageListResponse>(
      'GET',
      `/api/chat/conversations/${id}/messages${query ? `?${query}` : ''}`,
    );
  }

  public async forkConversation(
    id: number | string,
    targetMode: string,
  ): Promise<ApiResponse<ForkResponse>> {
    return this.request<ForkResponse>('POST', `/api/chat/conversations/${id}/fork`, {
      body: { targetMode },
    });
  }

  public async submitTurn(
    conversationId: number | string,
    content: string,
    attachmentIds?: unknown,
  ): Promise<ApiResponse<TurnSubmitResponse>> {
    const body: Record<string, unknown> = { conversationId, content };
    if (attachmentIds !== undefined) {
      body.attachmentIds = attachmentIds;
    }
    return this.request<TurnSubmitResponse>('POST', '/api/chat/turns', { body });
  }

  public async stopTurn(turnId: number | string): Promise<ApiResponse<TurnStopResponse>> {
    return this.request<TurnStopResponse>('POST', `/api/chat/turns/${turnId}/stop`);
  }

  public async listSites(): Promise<ApiResponse<SiteDto[] | { items: SiteDto[] }>> {
    return this.request<SiteDto[] | { items: SiteDto[] }>('GET', '/api/sites');
  }

  public async getSite(siteId: number | string): Promise<ApiResponse<SiteDto>> {
    return this.request<SiteDto>('GET', `/api/sites/${siteId}`);
  }

  public async getSiteVersions(
    siteId: number | string,
  ): Promise<ApiResponse<DeployVersionDto[] | { items: DeployVersionDto[] }>> {
    return this.request<DeployVersionDto[] | { items: DeployVersionDto[] }>(
      'GET',
      `/api/sites/${siteId}/versions`,
    );
  }

  public async getSiteFiles(
    siteId: number | string,
    version: number | string,
  ): Promise<ApiResponse<SiteFileNode[] | Record<string, unknown>>> {
    return this.request<SiteFileNode[] | Record<string, unknown>>(
      'GET',
      `/api/sites/${siteId}/files?version=${encodeURIComponent(String(version))}`,
    );
  }

  public async getSiteFile(
    siteId: number | string,
    version: number | string,
    filePath: string,
  ): Promise<ApiResponse<SiteFileContentResponse>> {
    return this.request<SiteFileContentResponse>(
      'GET',
      `/api/sites/${siteId}/file?version=${encodeURIComponent(String(version))}&path=${encodeURIComponent(filePath)}`,
    );
  }

  public async publishSite(
    siteId: number | string,
    version?: number,
  ): Promise<ApiResponse<{ siteId: number; currentVersion: number; publishUrl: string }>> {
    const body = version !== undefined ? { version } : {};
    return this.request('POST', `/api/sites/${siteId}/publish`, { body });
  }

  public async rollbackSite(
    siteId: number | string,
    version: number,
  ): Promise<ApiResponse<{ siteId: number; currentVersion: number; publishUrl: string }>> {
    return this.request('POST', `/api/sites/${siteId}/rollback`, { body: { version } });
  }

  public async getArtifactContent(artifactId: number | string): Promise<ApiResponse<unknown>> {
    return this.request('GET', `/api/artifacts/${artifactId}/content`);
  }

  public async downloadArtifact(artifactId: number | string): Promise<ApiResponse<unknown>> {
    return this.request('GET', `/api/artifacts/${artifactId}/download`);
  }

  public async fetchStatic(
    path: string,
    opts?: { redirect?: RequestRedirect; authMode?: AuthMode; cookieOverride?: string },
  ): Promise<ApiResponse<string>> {
    const headers: Record<string, string> = {};
    if (opts?.cookieOverride !== undefined) {
      headers['Cookie'] = `access_token=${opts.cookieOverride}`;
    }
    return this.request<string>('GET', path, {
      redirect: opts?.redirect ?? 'manual',
      authMode: opts?.cookieOverride !== undefined ? 'none' : (opts?.authMode ?? 'cookie'),
      headers,
    });
  }
}

export function normalizeArrayPayload<T>(payload: T[] | { items?: T[] } | null | undefined): T[] {
  if (Array.isArray(payload)) return payload;
  if (payload && typeof payload === 'object' && Array.isArray(payload.items)) {
    return payload.items;
  }
  return [];
}
