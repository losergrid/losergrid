import { ApiError } from './errors'
import type { TokenResponse } from './types'

/** sessionStorage key holding the refresh token. */
export const REFRESH_TOKEN_KEY = 'losergrid.refresh_token'

let accessToken: string | null = null
let refreshing: Promise<string | null> | null = null
const logoutListeners = new Set<() => void>()
const sessionListeners = new Set<() => void>()

/** Current access token (kept in memory only). */
export function getAccessToken(): string | null {
    return accessToken
}

/** Current refresh token (kept in sessionStorage so a reload can restore the session). */
export function getRefreshToken(): string | null {
    return sessionStorage.getItem(REFRESH_TOKEN_KEY)
}

/** True when an access token is held. */
export function isAuthenticated(): boolean {
    return accessToken !== null
}

/** Store tokens: access in memory, refresh in sessionStorage. */
export function setTokens(tokens: { access_token: string; refresh_token?: string }): void {
    accessToken = tokens.access_token
    if (tokens.refresh_token) sessionStorage.setItem(REFRESH_TOKEN_KEY, tokens.refresh_token)
    sessionListeners.forEach((l) => l())
}

/** Forget both tokens (does not call the server). */
export function clearTokens(): void {
    accessToken = null
    sessionStorage.removeItem(REFRESH_TOKEN_KEY)
    sessionListeners.forEach((l) => l())
}

/** Subscribe to session changes (login, refresh, clear). Returns an unsubscribe function. */
export function onSessionChange(listener: () => void): () => void {
    sessionListeners.add(listener)
    return () => sessionListeners.delete(listener)
}

/** Subscribe to forced logouts (refresh failed, token invalid). Returns an unsubscribe function. */
export function onLogout(listener: () => void): () => void {
    logoutListeners.add(listener)
    return () => logoutListeners.delete(listener)
}

/** Clear the session and notify listeners so the UI can route to the login page. */
export function signalLogout(): void {
    clearTokens()
    logoutListeners.forEach((l) => l())
}

async function postToken(body: Record<string, string>): Promise<TokenResponse> {
    let res: Response
    try {
        res = await fetch('/management/token', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json', Accept: 'application/json' },
            body: JSON.stringify(body),
        })
    } catch {
        throw new ApiError(0, 'network_error', 'Cannot reach the LoserGrid API')
    }
    const json = await res.json().catch(() => null)
    if (!res.ok) {
        throw new ApiError(
            res.status,
            json?.error ?? 'error',
            json?.error_description ?? json?.error ?? res.statusText,
        )
    }
    return json as TokenResponse
}

/** Log in with the admin password grant and store the tokens. */
export async function login(username: string, password: string): Promise<TokenResponse> {
    const tokens = await postToken({ grant_type: 'password', username, password })
    setTokens(tokens)
    return tokens
}

/**
 * Exchange the refresh token for a new token pair. Refresh tokens are single-use, so concurrent
 * callers share one request. Returns the new access token, or null when there is no valid refresh
 * token (the stored session is cleared in that case).
 */
export function refreshAccessToken(): Promise<string | null> {
    if (refreshing) return refreshing
    const refresh = getRefreshToken()
    if (!refresh) return Promise.resolve(null)
    refreshing = postToken({ grant_type: 'refresh_token', refresh_token: refresh })
        .then((tokens) => {
            setTokens(tokens)
            return tokens.access_token
        })
        .catch((e) => {
            if (e instanceof ApiError && e.status >= 400 && e.status < 500) clearTokens()
            return null
        })
        .finally(() => {
            refreshing = null
        })
    return refreshing
}

/** On page load: restore the session from the refresh token. Resolves true if signed in. */
export async function restoreSession(): Promise<boolean> {
    if (accessToken) return true
    return (await refreshAccessToken()) !== null
}

/** Revoke both tokens on the server (best effort), then clear local state. */
export async function logout(): Promise<void> {
    const tokens = [accessToken, getRefreshToken()].filter((t): t is string => !!t)
    const bearer = accessToken
    await Promise.allSettled(
        tokens.map((token) =>
            fetch('/management/token/revoke', {
                method: 'POST',
                headers: {
                    'Content-Type': 'application/json',
                    ...(bearer ? { Authorization: `Bearer ${bearer}` } : {}),
                },
                body: JSON.stringify({ token }),
            }),
        ),
    )
    clearTokens()
}
