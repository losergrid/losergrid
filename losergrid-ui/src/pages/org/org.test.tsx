import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { CredentialsCard } from './CredentialsCard'

const json = (body: unknown) =>
    new Response(JSON.stringify(body), {
        status: 200,
        headers: { 'Content-Type': 'application/json' },
    })

let fetchMock: ReturnType<typeof vi.fn>
beforeEach(() => {
    fetchMock = vi.fn()
    vi.stubGlobal('fetch', fetchMock)
})
afterEach(() => vi.unstubAllGlobals())

describe('CredentialsCard', () => {
    it('confirms, then shows the secret once', async () => {
        fetchMock.mockImplementation(async (_url: string, init?: RequestInit) =>
            init?.method === 'POST'
                ? json({ data: { credentials: { client_id: 'id2', client_secret: 'sek-ret' } } })
                : json({ data: { credentials: { client_id: 'id1' } } }),
        )
        const { getOrgClientId, rotateOrgCredentials } = await import('./api')
        render(
            <QueryClientProvider
                client={new QueryClient({ defaultOptions: { queries: { retry: false } } })}
            >
                <CredentialsCard
                    title="Org credentials"
                    description="d"
                    queryKey={['c']}
                    fetchClientId={() => getOrgClientId('acme')}
                    rotate={() => rotateOrgCredentials('acme')}
                    regenerateLabel="Regenerate Org Credentials"
                />
            </QueryClientProvider>,
        )
        expect(await screen.findByText('id1')).toBeInTheDocument()
        const user = userEvent.setup()
        await user.click(screen.getByRole('button', { name: 'Regenerate Org Credentials' }))
        // Nothing is sent until the user confirms.
        expect(fetchMock.mock.calls.filter((c) => c[1]?.method === 'POST')).toHaveLength(0)
        await user.click(screen.getByRole('button', { name: 'Regenerate' }))
        expect(await screen.findByText('sek-ret')).toBeInTheDocument()
        expect(screen.getByText(/will not be shown again/)).toBeInTheDocument()
        await user.click(screen.getByRole('button', { name: 'Done' }))
        await waitFor(() => expect(screen.queryByText('sek-ret')).not.toBeInTheDocument())
    })
})
