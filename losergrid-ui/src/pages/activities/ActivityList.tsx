import { useInfiniteQuery } from '@tanstack/react-query'
import { entityApi } from '@/api/entities'
import type { Entity } from '@/api/types'
import { EmptyState } from '@/components/EmptyState'
import { ErrorAlert } from '@/components/ErrorAlert'
import { Button } from '@/components/ui/button'
import { Skeleton } from '@/components/ui/skeleton'
import { activityObject, actorName, activityTime } from './logic'

export interface ActivityListProps {
    org: string
    app: string
    /** Path under `/{org}/{app}`, for example `activities` or `users/dave/feed`. */
    path: string
    /** Optional `ql` (for example newest-first ordering of the app stream). */
    ql?: string
    emptyTitle?: string
    emptyDescription?: string
}

/** Cursor-paged list of activities, newest first as the server returns them. */
export function ActivityList({
    org,
    app,
    path,
    ql,
    emptyTitle = 'No activities yet',
    emptyDescription,
}: ActivityListProps) {
    const list = useInfiniteQuery({
        queryKey: ['activities', org, app, path, ql ?? ''],
        initialPageParam: undefined as string | undefined,
        queryFn: ({ pageParam }) =>
            entityApi.list(org, app, path, { ql, limit: 20, cursor: pageParam }),
        getNextPageParam: (last) => last.cursor || undefined,
    })
    const rows = list.data?.pages.flatMap((p) => p.entities) ?? []

    if (list.isLoading) return <Skeleton className="h-24 w-full" />
    return (
        <div className="space-y-3">
            <ErrorAlert error={list.error} />
            {rows.length === 0 && !list.error ? (
                <EmptyState title={emptyTitle} description={emptyDescription} />
            ) : (
                <ul className="divide-y rounded-md border bg-card">
                    {rows.map((a) => (
                        <ActivityRow key={a.uuid} activity={a} />
                    ))}
                </ul>
            )}
            {list.hasNextPage && (
                <Button
                    variant="outline"
                    onClick={() => void list.fetchNextPage()}
                    disabled={list.isFetchingNextPage}
                >
                    {list.isFetchingNextPage ? 'Loading...' : 'Load more'}
                </Button>
            )}
        </div>
    )
}

function ActivityRow({ activity }: { activity: Entity }) {
    const time = activityTime(activity)
    const object = activityObject(activity)
    const content = typeof activity.content === 'string' ? activity.content : undefined
    return (
        <li className="space-y-1 px-3 py-2 text-sm">
            <div className="flex flex-wrap items-baseline justify-between gap-2">
                <p>
                    <span className="font-medium">{actorName(activity)}</span>{' '}
                    <span className="text-muted-foreground">
                        {String(activity.verb ?? '')}
                        {object ? ` ${object}` : ''}
                    </span>
                </p>
                {time && (
                    <time className="text-xs text-muted-foreground" dateTime={time.toISOString()}>
                        {time.toLocaleString()}
                    </time>
                )}
            </div>
            {content && <p className="whitespace-pre-wrap">{content}</p>}
        </li>
    )
}
