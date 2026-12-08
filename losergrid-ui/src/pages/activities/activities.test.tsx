import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { ActivityList } from './ActivityList'
import { activityObject, actorName, activityTime, buildActivity } from './logic'
import { PostActivityForm } from './PostActivityForm'

const json = (body: unknown, status = 200) =>
    new Response(JSON.stringify(body), { status, headers: { 'Content-Type': 'application/json' } })

describe('activity logic', () => {
    const base = { uuid: 'a1', type: 'activity' }
    it('names the actor', () => {
        expect(actorName({ ...base, actor: { displayName: 'Dave', username: 'dave' } })).toBe(
            'Dave',
        )
        expect(actorName({ ...base, actor: { username: 'dave' } })).toBe('dave')
        expect(actorName(base)).toBe('Unknown')
    })
    it('prefers published over created for the time', () => {
        expect(activityTime({ ...base, published: 5, created: 9 })?.getTime()).toBe(5)
        expect(activityTime({ ...base, created: 9 })?.getTime()).toBe(9)
        expect(activityTime(base)).toBeUndefined()
    })
    it('describes the object', () => {
        expect(activityObject({ ...base, object: { displayName: 'a photo' } })).toBe('a photo')
        expect(activityObject({ ...base, title: 'T' })).toBe('T')
    })
    it('builds a post body', () => {
        expect(buildActivity({ verb: ' ', content: ' hi ' })).toEqual({
            verb: 'post',
            content: 'hi',
        })
        expect(buildActivity({ verb: 'like', content: '', title: 'x' })).toEqual({
            verb: 'like',
            title: 'x',
        })
    })
})

describe('ActivityList and PostActivityForm', () => {
    let fetchMock: ReturnType<typeof vi.fn>
    beforeEach(() => {
        fetchMock = vi.fn()
        vi.stubGlobal('fetch', fetchMock)
    })
    afterEach(() => vi.unstubAllGlobals())

    const wrap = (ui: React.ReactNode) => {
        const qc = new QueryClient({ defaultOptions: { queries: { retry: false } } })
        return render(<QueryClientProvider client={qc}>{ui}</QueryClientProvider>)
    }

    it('lists activities and loads the next page with the cursor', async () => {
        fetchMock
            .mockResolvedValueOnce(
                json({
                    entities: [
                        {
                            uuid: 'a2',
                            type: 'activity',
                            verb: 'post',
                            content: 'second',
                            actor: { displayName: 'Dave' },
                        },
                    ],
                    cursor: 'next1',
                }),
            )
            .mockResolvedValueOnce(
                json({
                    entities: [{ uuid: 'a1', type: 'activity', verb: 'like', content: 'first' }],
                }),
            )
        wrap(<ActivityList org="acme" app="eats" path="users/dave/feed" />)

        expect(await screen.findByText('second')).toBeInTheDocument()
        expect(screen.getByText('Dave')).toBeInTheDocument()
        await userEvent.click(screen.getByRole('button', { name: 'Load more' }))
        expect(await screen.findByText('first')).toBeInTheDocument()
        expect(String(fetchMock.mock.calls[1][0])).toContain('cursor=next1')
        expect(screen.queryByRole('button', { name: 'Load more' })).not.toBeInTheDocument()
    })

    it('shows an empty state', async () => {
        fetchMock.mockResolvedValue(json({ entities: [] }))
        wrap(<ActivityList org="acme" app="eats" path="activities" />)
        expect(await screen.findByText('No activities yet')).toBeInTheDocument()
    })

    it('posts an activity to the owner', async () => {
        fetchMock.mockResolvedValue(json({ entities: [{ uuid: 'n', type: 'activity' }] }))
        wrap(<PostActivityForm org="acme" app="eats" owner="users/dave" />)
        await userEvent.type(screen.getByLabelText('Content'), 'hello')
        await userEvent.click(screen.getByRole('button', { name: 'Post' }))
        await waitFor(() => expect(fetchMock).toHaveBeenCalled())
        const [url, init] = fetchMock.mock.calls[0]
        expect(String(url)).toContain('/acme/eats/users/dave/activities')
        expect((init as RequestInit).method).toBe('POST')
        expect(JSON.parse(String((init as RequestInit).body))).toEqual({
            verb: 'post',
            content: 'hello',
        })
    })
})
