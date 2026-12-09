import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { clearTokens } from './auth'
import { getMe } from './management'

const json = (body: unknown) =>
    new Response(JSON.stringify(body), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
    })

let fetchMock: ReturnType<typeof vi.fn>

beforeEach(() => {
    clearTokens()
    fetchMock = vi.fn()
    vi.stubGlobal('fetch', fetchMock)
})
afterEach(() => vi.unstubAllGlobals())

describe('getMe', () => {
    it('offers an org admin only its own organizations', async () => {
        fetchMock.mockResolvedValueOnce(
            json({ data: { user: { username: 'ada', organizations: ['acme'] } } }),
        )
        const me = await getMe()
        expect(me.organizations).toEqual(['acme'])
        expect(me.accessibleOrganizations).toEqual(['acme'])
        expect(fetchMock).toHaveBeenCalledTimes(1)
    })

    it('offers a system admin every organization, but keeps its memberships', async () => {
        fetchMock
            .mockResolvedValueOnce(
                json({
                    data: { user: { username: 'superuser', sysadmin: true, organizations: [] } },
                }),
            )
            .mockResolvedValueOnce(
                json({ data: { organizations: [{ name: 'zeta' }, { name: 'acme' }] } }),
            )
        const me = await getMe()
        expect(me.organizations).toEqual([])
        expect(me.accessibleOrganizations).toEqual(['acme', 'zeta'])
        expect(fetchMock.mock.calls[1][0]).toBe('/management/organizations')
    })
})
