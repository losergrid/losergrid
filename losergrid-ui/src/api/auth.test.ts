import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import {
    clearTokens,
    getAccessToken,
    getRefreshToken,
    login,
    logout,
    REFRESH_TOKEN_KEY,
    restoreSession,
    setTokens,
} from './auth'

const json = (status: number, body: unknown) =>
    new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })

let fetchMock: ReturnType<typeof vi.fn>
beforeEach(() => {
    clearTokens()
    fetchMock = vi.fn()
    vi.stubGlobal('fetch', fetchMock)
})
afterEach(() => vi.unstubAllGlobals())

describe('token storage', () => {
    it('keeps the access token in memory and the refresh token in sessionStorage', () => {
        setTokens({ access_token: 'a', refresh_token: 'r' })
        expect(getAccessToken()).toBe('a')
        expect(getRefreshToken()).toBe('r')
        expect(sessionStorage.getItem(REFRESH_TOKEN_KEY)).toBe('r')
        expect(localStorage.length).toBe(0)
        expect(JSON.stringify({ ...sessionStorage })).not.toContain('"a"')
    })

    it('clearTokens forgets both', () => {
        setTokens({ access_token: 'a', refresh_token: 'r' })
        clearTokens()
        expect(getAccessToken()).toBeNull()
        expect(getRefreshToken()).toBeNull()
    })
})

describe('login', () => {
    it('posts the password grant and stores the tokens', async () => {
        fetchMock.mockResolvedValueOnce(json(200, { access_token: 'a', refresh_token: 'r' }))
        await login('ada', 'pw')
        const [url, init] = fetchMock.mock.calls[0]
        expect(url).toBe('/management/token')
        expect(JSON.parse(init.body)).toEqual({
            grant_type: 'password',
            username: 'ada',
            password: 'pw',
        })
        expect(getAccessToken()).toBe('a')
        expect(getRefreshToken()).toBe('r')
    })

    it('throws an ApiError on bad credentials and stores nothing', async () => {
        fetchMock.mockResolvedValueOnce(
            json(400, { error: 'invalid_grant', error_description: 'Bad credentials' }),
        )
        await expect(login('ada', 'x')).rejects.toMatchObject({
            status: 400,
            code: 'invalid_grant',
            message: 'Bad credentials',
        })
        expect(getAccessToken()).toBeNull()
    })
})

describe('restoreSession', () => {
    it('uses the refresh token after a page load', async () => {
        sessionStorage.setItem(REFRESH_TOKEN_KEY, 'r1')
        fetchMock.mockResolvedValueOnce(json(200, { access_token: 'a2', refresh_token: 'r2' }))
        expect(await restoreSession()).toBe(true)
        expect(getAccessToken()).toBe('a2')
        expect(getRefreshToken()).toBe('r2')
    })

    it('returns false without a refresh token', async () => {
        expect(await restoreSession()).toBe(false)
        expect(fetchMock).not.toHaveBeenCalled()
    })

    it('clears an invalid refresh token', async () => {
        sessionStorage.setItem(REFRESH_TOKEN_KEY, 'bad')
        fetchMock.mockResolvedValueOnce(json(401, { error: 'invalid_grant' }))
        expect(await restoreSession()).toBe(false)
        expect(getRefreshToken()).toBeNull()
    })
})

describe('logout', () => {
    it('revokes both tokens, then clears them', async () => {
        setTokens({ access_token: 'a', refresh_token: 'r' })
        fetchMock.mockResolvedValue(json(200, {}))
        await logout()
        const bodies = fetchMock.mock.calls.map((c) => JSON.parse(c[1].body).token).sort()
        expect(bodies).toEqual(['a', 'r'])
        expect(fetchMock.mock.calls.every((c) => c[0] === '/management/token/revoke')).toBe(true)
        expect(getAccessToken()).toBeNull()
        expect(getRefreshToken()).toBeNull()
    })

    it('still clears local state when revoke fails', async () => {
        setTokens({ access_token: 'a', refresh_token: 'r' })
        fetchMock.mockRejectedValue(new Error('offline'))
        await logout()
        expect(getAccessToken()).toBeNull()
    })
})
