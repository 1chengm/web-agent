export class ApiError extends Error {
  readonly status: number;
  readonly code?: string | number;
  readonly body?: unknown;

  constructor(status: number, message: string, body?: unknown, code?: string | number) {
    super(message);
    this.name = 'ApiError';
    this.status = status;
    this.body = body;
    this.code = code;
  }
}

export interface RequestOptions extends Omit<RequestInit, 'body'> {
  body?: unknown;
  /** Skip triggering global 401 redirect (used by /auth/login, /auth/register, silent /auth/me) */
  skipAuthRedirect?: boolean;
  /** Expect plain text instead of JSON when response content-type is text/* */
  acceptText?: boolean;
}

export interface ApiClientHooks {
  getToken?: () => string | null;
  onUnauthorized?: () => void;
}

let clientHooks: ApiClientHooks = {};

export function configureApiClient(hooks: ApiClientHooks): void {
  clientHooks = { ...clientHooks, ...hooks };
}

export function resetApiClientHooks(): void {
  clientHooks = {};
}

function isRecord(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

function extractErrorMessage(body: unknown, fallback: string): string {
  if (isRecord(body)) {
    const candidate = body.message ?? body.msg ?? body.detail ?? body.error ?? body.title;
    if (typeof candidate === 'string' && candidate.trim().length > 0) {
      return candidate.trim();
    }
  }
  if (typeof body === 'string' && body.trim().length > 0) {
    return body.trim();
  }
  return fallback || 'Request failed';
}

function isResultEnvelope(
  body: unknown,
): body is Record<string, unknown> & { data: unknown } {
  return isRecord(body) && 'data' in body && ('code' in body || 'success' in body);
}

function isFailureEnvelope(body: unknown): body is Record<string, unknown> {
  if (!isRecord(body)) return false;
  if (body.success === false) return true;
  if (
    'code' in body &&
    !isSuccessCode(body.code) &&
    ('message' in body ||
      'msg' in body ||
      'detail' in body ||
      'error' in body ||
      'title' in body ||
      'data' in body ||
      'success' in body)
  ) {
    return true;
  }
  return false;
}

function isSuccessCode(code: unknown): boolean {
  if (code === undefined || code === null) return true;
  if (typeof code === 'number') return code === 0 || code === 200;
  if (typeof code === 'string') {
    const upper = code.trim().toUpperCase();
    return upper === '0' || upper === '200' || upper === 'OK' || upper === 'SUCCESS';
  }
  return false;
}

export async function apiRequest<T>(
  url: string,
  options: RequestOptions = {},
): Promise<T> {
  const { body, skipAuthRedirect, acceptText, headers: rawHeaders, ...restInit } = options;

  const headers = new Headers(rawHeaders);
  if (!headers.has('Accept')) {
    headers.set('Accept', acceptText ? 'text/plain, application/json' : 'application/json');
  }

  const token = clientHooks.getToken?.();
  if (token && !headers.has('Authorization')) {
    headers.set('Authorization', `Bearer ${token}`);
  }

  let serializedBody: BodyInit | undefined;
  if (body !== undefined && body !== null) {
    if (
      typeof body === 'string' ||
      body instanceof FormData ||
      body instanceof Blob ||
      body instanceof URLSearchParams ||
      body instanceof ArrayBuffer
    ) {
      serializedBody = body;
    } else {
      serializedBody = JSON.stringify(body);
      if (!headers.has('Content-Type')) {
        headers.set('Content-Type', 'application/json');
      }
    }
  }

  const response = await fetch(url, {
    ...restInit,
    headers,
    body: serializedBody,
    credentials: restInit.credentials ?? 'include',
  });

  if (response.status === 204) {
    return undefined as T;
  }

  const contentType = response.headers.get('content-type') ?? '';
  const rawText = await response.text();
  let parsedBody: unknown = rawText;

  const isJsonContentType =
    contentType.includes('application/json') ||
    contentType.includes('application/problem+json') ||
    contentType.includes('+json');

  if (isJsonContentType) {
    if (rawText.trim().length > 0) {
      try {
        parsedBody = JSON.parse(rawText);
      } catch {
        parsedBody = rawText;
      }
    } else {
      parsedBody = null;
    }
  } else if (!acceptText && rawText.trim().length > 0) {
    const trimmed = rawText.trim();
    if (trimmed.startsWith('{') || trimmed.startsWith('[')) {
      try {
        parsedBody = JSON.parse(trimmed);
      } catch {
        parsedBody = rawText;
      }
    }
  }

  if (!response.ok) {
    const message = extractErrorMessage(parsedBody, response.statusText || `HTTP ${response.status}`);
    const code = isRecord(parsedBody)
      ? (parsedBody.code as string | number | undefined)
      : undefined;

    if (response.status === 401 && !skipAuthRedirect) {
      clientHooks.onUnauthorized?.();
    }

    throw new ApiError(response.status, message, parsedBody, code);
  }

  if (isFailureEnvelope(parsedBody)) {
    throw new ApiError(
      response.status,
      extractErrorMessage(parsedBody, 'Request failed'),
      parsedBody,
      parsedBody.code as string | number | undefined,
    );
  }

  if (isResultEnvelope(parsedBody)) {
    return parsedBody.data as T;
  }

  return parsedBody as T;
}

function parseContentDispositionFilename(header: string | null, fallback: string): string {
  if (!header) return fallback;
  const utf8Match = header.match(/filename\*=UTF-8''([^;]+)/i);
  if (utf8Match?.[1]) {
    try {
      return decodeURIComponent(utf8Match[1].trim());
    } catch {
      return utf8Match[1].trim();
    }
  }
  const quotedMatch = header.match(/filename="([^"]+)"/i) ?? header.match(/filename=([^;\s]+)/i);
  return quotedMatch?.[1]?.trim() || fallback;
}

export async function apiDownloadBlob(
  url: string,
  fallbackFilename: string,
): Promise<{ blob: Blob; filename: string }> {
  const headers = new Headers();
  const token = clientHooks.getToken?.();
  if (token) {
    headers.set('Authorization', `Bearer ${token}`);
  }

  const response = await fetch(url, {
    method: 'GET',
    headers,
    credentials: 'include',
  });

  if (!response.ok) {
    let parsedBody: unknown = '';
    try {
      const rawText = await response.text();
      parsedBody = rawText.trim().startsWith('{') ? JSON.parse(rawText) : rawText;
    } catch {
      // ignore parse failure
    }
    if (response.status === 401) {
      clientHooks.onUnauthorized?.();
    }
    throw new ApiError(
      response.status,
      extractErrorMessage(parsedBody, response.statusText || `HTTP ${response.status}`),
      parsedBody,
    );
  }

  const blob = await response.blob();
  const filename = parseContentDispositionFilename(
    response.headers.get('content-disposition'),
    fallbackFilename,
  );
  return { blob, filename };
}
