import { getAccessToken, refreshAccessToken, signalLogout } from './auth'
import { ApiError } from './errors'

export { ApiError }

export interface ApiRequestOptions extends Omit<RequestInit, 'body'> {
    /** Request body. Plain objects and arrays are sent as JSON; strings, Blob and FormData as is. */
    body?: unknown
    /** Query parameters; undefined, null and empty values are skipped. */
    query?: Record<string, string | number | boolean | undefined | null>
}

/** Build an absolute URL path from segments, percent-encoding each one. */
export function join(...segments: string[]): string {
    return '/' + segments.map((s) => encodeURIComponent(s)).join('/')
}

function buildUrl(path: string, query?: ApiRequestOptions['query']): string {
    if (!query) return path
    const params = new URLSearchParams()
    for (const [k, v] of Object.entries(query)) {
        if (v !== undefined && v !== null && v !== '') params.set(k, String(v))
    }
    const qs = params.toString()
    return qs ? `${path}${path.includes('?') ? '&' : '?'}${qs}` : path
}

function isRawBody(b: unknown): b is BodyInit {
    return (
        typeof b === 'string' ||
        b instanceof Blob ||
        b instanceof FormData ||
        b instanceof ArrayBuffer ||
        b instanceof URLSearchParams
    )
}

async function send(path: string, opts: ApiRequestOptions, token: string | null) {
    const { body, query, headers: extra, ...init } = opts
    const headers = new Headers(extra)
    if (!headers.has('Accept')) headers.set('Accept', 'application/json')
    if (token) headers.set('Authorization', `Bearer ${token}`)
    let payload: BodyInit | undefined
    if (body !== undefined) {
        if (isRawBody(body)) payload = body
        else {
            payload = JSON.stringify(body)
            if (!headers.has('Content-Type')) headers.set('Content-Type', 'application/json')
        }
    }
    try {
        return await fetch(buildUrl(path, query), { ...init, headers, body: payload })
    } catch {
        throw new ApiError(0, 'network_error', 'Cannot reach the LoserGrid API')
    }
}

async function toError(res: Response): Promise<ApiError> {
    const json = await res.json().catch(() => null)
    const code = json?.error ?? `http_${res.status}`
    const message = json?.error_description ?? json?.error ?? res.statusText ?? 'Request failed'
    return new ApiError(res.status, code, message)
}

/** Fetch a response with auth, refresh-once-on-expiry and logout handling. Use for non-JSON bodies. */
export async function apiFetchRaw(path: string, opts: ApiRequestOptions = {}): Promise<Response> {
    let res = await send(path, opts, getAccessToken())
    if (res.status === 401) {
        const err = await toError(res.clone())
        if (err.code === 'expired_token') {
            const fresh = await refreshAccessToken()
            if (fresh) {
                res = await send(path, opts, fresh)
                if (res.status !== 401) {
                    if (!res.ok) throw await toError(res)
                    return res
                }
            }
        }
        signalLogout()
        throw await toError(res)
    }
    if (!res.ok) throw await toError(res)
    return res
}

/**
 * JSON API call. Adds the bearer token, parses Usergrid errors into {@link ApiError}, refreshes
 * once on `401 expired_token` and retries, otherwise signals logout on `401`.
 */
export async function apiFetch<T = unknown>(
    path: string,
    opts: ApiRequestOptions = {},
): Promise<T> {
    const res = await apiFetchRaw(path, opts)
    if (res.status === 204) return undefined as T
    const text = await res.text()
    return (text ? JSON.parse(text) : undefined) as T
}
