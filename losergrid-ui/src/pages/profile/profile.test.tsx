import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { render, screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { ChangePasswordForm } from './ChangePasswordForm'

let fetchMock: ReturnType<typeof vi.fn>
beforeEach(() => {
    fetchMock = vi.fn().mockResolvedValue(new Response('{}', { status: 200 }))
    vi.stubGlobal('fetch', fetchMock)
})
afterEach(() => vi.unstubAllGlobals())

const setup = () =>
    render(
        <QueryClientProvider client={new QueryClient()}>
            <ChangePasswordForm username="ada" />
        </QueryClientProvider>,
    )

describe('ChangePasswordForm', () => {
    it('blocks submit when the confirmation differs', async () => {
        const user = userEvent.setup()
        setup()
        await user.type(screen.getByLabelText('Current password'), 'old')
        await user.type(screen.getByLabelText('New password'), 'new1')
        await user.type(screen.getByLabelText('Confirm new password'), 'new2')
        expect(screen.getByText('Passwords do not match.')).toBeInTheDocument()
        expect(screen.getByRole('button', { name: 'Change password' })).toBeDisabled()
        expect(fetchMock).not.toHaveBeenCalled()
    })

    it('sends oldpassword and newpassword when they match', async () => {
        const user = userEvent.setup()
        setup()
        await user.type(screen.getByLabelText('Current password'), 'old')
        await user.type(screen.getByLabelText('New password'), 'new1')
        await user.type(screen.getByLabelText('Confirm new password'), 'new1')
        await user.click(screen.getByRole('button', { name: 'Change password' }))
        await vi.waitFor(() => expect(fetchMock).toHaveBeenCalled())
        const [url, init] = fetchMock.mock.calls[0]
        expect(url).toBe('/management/users/ada/password')
        expect(init.method).toBe('PUT')
        expect(JSON.parse(init.body)).toEqual({ oldpassword: 'old', newpassword: 'new1' })
    })
})
