import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { TooltipProvider } from '@/components/ui/tooltip'
import { PermissionsEditor } from './PermissionsEditor'

const json = (body: unknown, status = 200) =>
    new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })

let fetchMock: ReturnType<typeof vi.fn>
let perms: string[]

beforeEach(() => {
    // jsdom lacks ResizeObserver, which Radix checkboxes use.
    vi.stubGlobal(
        'ResizeObserver',
        class {
            observe() {}
            unobserve() {}
            disconnect() {}
        },
    )
    perms = ['get:/items/**', 'get,post,put,delete:/users/${user}/**']
    fetchMock = vi.fn(async () => json({ entities: [], data: perms }))
    vi.stubGlobal('fetch', fetchMock)
})
afterEach(() => vi.unstubAllGlobals())

function renderEditor() {
    const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } })
    return render(
        <QueryClientProvider client={qc}>
            <TooltipProvider>
                <PermissionsEditor org="acme" app="eats" collection="roles" id="curator" />
            </TooltipProvider>
        </QueryClientProvider>,
    )
}

const writes = () =>
    fetchMock.mock.calls
        .filter((c) => (c[1] as RequestInit | undefined)?.method)
        .map((c) => {
            const init = c[1] as RequestInit
            return {
                method: init.method,
                url: c[0] as string,
                body: init.body as string | undefined,
            }
        })

describe('PermissionsEditor', () => {
    it('shows one row per path with the granted operations checked', async () => {
        renderEditor()
        expect(await screen.findByText('/items/**')).toBeInTheDocument()
        expect(screen.getByRole('checkbox', { name: 'GET /items/**' })).toBeChecked()
        expect(screen.getByRole('checkbox', { name: 'PUT /items/**' })).not.toBeChecked()
        expect(screen.getByRole('checkbox', { name: 'DELETE /users/${user}/**' })).toBeChecked()
        expect(fetchMock.mock.calls[0][0]).toBe('/acme/eats/roles/curator/permissions')
    })

    it('grants the new permission and then revokes the old one when a box is ticked', async () => {
        renderEditor()
        await userEvent.click(await screen.findByRole('checkbox', { name: 'PUT /items/**' }))
        await waitFor(() => expect(writes()).toHaveLength(2))
        const [grant, revoke] = writes()
        expect(grant.method).toBe('POST')
        expect(JSON.parse(grant.body!)).toEqual({ permission: 'get,put:/items/**' })
        expect(revoke.method).toBe('DELETE')
        expect(decodeURIComponent(revoke.url)).toBe(
            '/acme/eats/roles/curator/permissions?permission=get:/items/**',
        )
    })

    it('previews and validates in the Add Permission dialog', async () => {
        renderEditor()
        await userEvent.click(await screen.findByRole('button', { name: /Add Permission/ }))
        const path = await screen.findByLabelText('Path')
        await userEvent.clear(path)
        await userEvent.type(path, 'items')
        expect(screen.getByText('The path must start with /')).toBeInTheDocument()
        expect(screen.getByTestId('permission-preview')).toHaveTextContent('-')

        await userEvent.clear(path)
        await userEvent.type(path, '/books/*')
        await userEvent.click(screen.getByRole('checkbox', { name: 'POST' }))
        expect(screen.getByTestId('permission-preview')).toHaveTextContent('get,post:/books/*')

        await userEvent.click(screen.getByRole('button', { name: 'Add' }))
        await waitFor(() => expect(writes()).toHaveLength(1))
        expect(JSON.parse(writes()[0].body!)).toEqual({ permission: 'get,post:/books/*' })
    })
})
