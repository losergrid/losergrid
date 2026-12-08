import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { clearTokens, onLogout, setTokens } from './auth'
import { apiFetch, ApiError } from './client'

const json = (status: number, body: unknown) =>
    new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })

const expired = () =>
    json(401, { error: 'expired_token', error_description: 'Access token has expired' })

let fetchMock: ReturnType<typeof vi.fn>

beforeEach(() => {
    clearTokens()
    fetchMock = vi.fn()
    vi.stubGlobal('fetch', fetchMock)
})
afterEach(() => vi.unstubAllGlobals())

const authHeader = (call: unknown[]) =>
    new Headers((call[1] as RequestInit).headers).get('Authorization')

describe('apiFetch', () => {
    it('sends the bearer token and parses JSON', async () => {
        setTokens({ access_token: 'a1' })
        fetchMock.mockResolvedValueOnce(json(200, { entities: [] }))
        const res = await apiFetch<{ entities: unknown[] }>('/acme/eats/users', {
            query: { limit: 5, ql: '' },
        })
        expect(res.entities).toEqual([])
        expect(fetchMock.mock.calls[0][0]).toBe('/acme/eats/users?limit=5')
        expect(authHeader(fetchMock.mock.calls[0])).toBe('Bearer a1')
    })

    it('sends plain-object bodies as JSON', async () => {
        fetchMock.mockResolvedValueOnce(json(200, {}))
        await apiFetch('/x', { method: 'POST', body: { a: 1 } })
        const init = fetchMock.mock.calls[0][1] as RequestInit
        expect(init.body).toBe('{"a":1}')
        expect(new Headers(init.headers).get('Content-Type')).toBe('application/json')
    })

    it('parses Usergrid errors into ApiError', async () => {
        fetchMock.mockResolvedValueOnce(
            json(404, { error: 'entity_not_found', error_description: 'No such entity' }),
        )
        const err = await apiFetch('/acme/eats/users/zed').catch((e) => e)
        expect(err).toBeInstanceOf(ApiError)
        expect(err).toMatchObject({
            status: 404,
            code: 'entity_not_found',
            message: 'No such entity',
        })
    })

    it('falls back to a generic error for non-JSON bodies', async () => {
        fetchMock.mockResolvedValueOnce(new Response('boom', { status: 500 }))
        const err = await apiFetch('/x').catch((e) => e)
        expect(err).toMatchObject({ status: 500, code: 'http_500' })
    })

    it('refreshes once on expired_token and retries with the new token', async () => {
        setTokens({ access_token: 'old', refresh_token: 'r1' })
        fetchMock
            .mockResolvedValueOnce(expired())
            .mockResolvedValueOnce(json(200, { access_token: 'new', refresh_token: 'r2' }))
            .mockResolvedValueOnce(json(200, { ok: true }))
        const res = await apiFetch('/management/users/me')
        expect(res).toEqual({ ok: true })
        expect(fetchMock).toHaveBeenCalledTimes(3)
        const refreshBody = JSON.parse((fetchMock.mock.calls[1][1] as RequestInit).body as string)
        expect(refreshBody).toEqual({ grant_type: 'refresh_token', refresh_token: 'r1' })
        expect(authHeader(fetchMock.mock.calls[2])).toBe('Bearer new')
        expect(sessionStorage.getItem('losergrid.refresh_token')).toBe('r2')
    })

    it('shares one refresh between concurrent expired requests', async () => {
        setTokens({ access_token: 'old', refresh_token: 'r1' })
        fetchMock.mockImplementation(async (url: string, init: RequestInit) => {
            if (url === '/management/token')
                return json(200, { access_token: 'new', refresh_token: 'r2' })
            return authHeader([url, init]) === 'Bearer new' ? json(200, {}) : expired()
        })
        await Promise.all([apiFetch('/a'), apiFetch('/b')])
        const refreshes = fetchMock.mock.calls.filter((c) => c[0] === '/management/token')
        expect(refreshes).toHaveLength(1)
    })

    it('logs out when the retried request is still 401', async () => {
        setTokens({ access_token: 'old', refresh_token: 'r1' })
        const loggedOut = vi.fn()
        const off = onLogout(loggedOut)
        fetchMock
            .mockResolvedValueOnce(expired())
            .mockResolvedValueOnce(json(200, { access_token: 'new', refresh_token: 'r2' }))
            .mockResolvedValueOnce(expired())
        await expect(apiFetch('/x')).rejects.toMatchObject({ status: 401 })
        expect(fetchMock).toHaveBeenCalledTimes(3)
        expect(loggedOut).toHaveBeenCalledTimes(1)
        expect(sessionStorage.getItem('losergrid.refresh_token')).toBeNull()
        off()
    })

    it('logs out without refreshing on other 401 errors', async () => {
        setTokens({ access_token: 'bad', refresh_token: 'r1' })
        const loggedOut = vi.fn()
        const off = onLogout(loggedOut)
        fetchMock.mockResolvedValueOnce(
            json(401, { error: 'invalid_token', error_description: 'Bad token' }),
        )
        await expect(apiFetch('/x')).rejects.toMatchObject({ code: 'invalid_token' })
        expect(fetchMock).toHaveBeenCalledTimes(1)
        expect(loggedOut).toHaveBeenCalledTimes(1)
        off()
    })

    it('logs out when the refresh itself fails', async () => {
        setTokens({ access_token: 'old', refresh_token: 'r1' })
        const loggedOut = vi.fn()
        const off = onLogout(loggedOut)
        fetchMock
            .mockResolvedValueOnce(expired())
            .mockResolvedValueOnce(
                json(401, { error: 'invalid_grant', error_description: 'Refresh token invalid' }),
            )
        await expect(apiFetch('/x')).rejects.toMatchObject({ status: 401 })
        expect(loggedOut).toHaveBeenCalledTimes(1)
        off()
    })
})
