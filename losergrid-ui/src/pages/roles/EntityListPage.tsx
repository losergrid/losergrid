import { useEffect, useState, type ReactNode } from 'react'
import { useInfiniteQuery, useMutation, useQueryClient } from '@tanstack/react-query'
import type { ColumnDef } from '@tanstack/react-table'
import { PlusIcon, Trash2Icon } from 'lucide-react'
import { toast } from 'sonner'
import { entityApi } from '@/api/entities'
import type { Entity } from '@/api/types'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { DataTable } from '@/components/DataTable'
import { EmptyState } from '@/components/EmptyState'
import { ErrorAlert } from '@/components/ErrorAlert'
import { PageHeader } from '@/components/PageHeader'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { useCurrentApp } from '@/components/useCurrentApp'
import { buildSearchQl, errorMessage, SEARCH_FIELDS, type RbacCollection } from './api'

export interface EntityListPageProps {
    collection: RbacCollection
    title: string
    /** Singular noun, for example "user". */
    noun: string
    columns: ColumnDef<Entity>[]
    /** Rows that cannot be selected for deletion are filtered out of bulk deletes. */
    canDelete?: (e: Entity) => boolean
    /** Called when a row is clicked. */
    onOpen: (e: Entity) => void
    /** Renders the Create dialog. */
    createDialog: (props: { open: boolean; onOpenChange: (o: boolean) => void }) => ReactNode
}

/** Shared list page: search box, cursor paging, selection with bulk delete, and a Create dialog. */
export function EntityListPage({
    collection,
    title,
    noun,
    columns,
    canDelete = () => true,
    onOpen,
    createDialog,
}: EntityListPageProps) {
    const { org, app } = useCurrentApp()
    const qc = useQueryClient()
    const [input, setInput] = useState('')
    const [term, setTerm] = useState('')
    const [creating, setCreating] = useState(false)
    const [selected, setSelected] = useState<Entity[]>([])
    const [confirming, setConfirming] = useState(false)
    const [tableKey, setTableKey] = useState(0)

    useEffect(() => {
        const t = setTimeout(() => setTerm(input), 300)
        return () => clearTimeout(t)
    }, [input])

    const ql = buildSearchQl(SEARCH_FIELDS[collection], term)
    const list = useInfiniteQuery({
        queryKey: ['entities', org, app, collection, ql ?? ''],
        initialPageParam: undefined as string | undefined,
        queryFn: ({ pageParam }) =>
            entityApi.list(org, app, collection, { ql, limit: 25, cursor: pageParam }),
        getNextPageParam: (last) => last.cursor || undefined,
    })
    const rows = list.data?.pages.flatMap((p) => p.entities) ?? []
    const deletable = selected.filter(canDelete)

    const remove = useMutation({
        mutationFn: async (targets: Entity[]) => {
            const results = await Promise.allSettled(
                targets.map((t) => entityApi.delete(org, app, collection, t.uuid)),
            )
            const failed = results.filter(
                (r): r is PromiseRejectedResult => r.status === 'rejected',
            )
            return { ok: results.length - failed.length, failed }
        },
        onSuccess: ({ ok, failed }) => {
            if (ok > 0) toast.success(`Deleted ${ok} ${noun}${ok === 1 ? '' : 's'}`)
            if (failed.length > 0) {
                toast.error(`${failed.length} failed: ${errorMessage(failed[0].reason)}`)
            }
        },
        onSettled: () => {
            setSelected([])
            setTableKey((k) => k + 1)
            return qc.invalidateQueries({ queryKey: ['entities', org, app, collection] })
        },
    })

    return (
        <div>
            <PageHeader
                title={title}
                actions={
                    <>
                        {deletable.length > 0 && (
                            <Button variant="destructive" onClick={() => setConfirming(true)}>
                                <Trash2Icon /> Delete {deletable.length}
                            </Button>
                        )}
                        <Button onClick={() => setCreating(true)}>
                            <PlusIcon /> Create {noun[0].toUpperCase() + noun.slice(1)}
                        </Button>
                    </>
                }
            />
            <div className="mb-3 max-w-sm">
                <Input
                    type="search"
                    placeholder={`Search ${collection}...`}
                    aria-label={`Search ${collection}`}
                    value={input}
                    onChange={(e) => setInput(e.target.value)}
                />
            </div>
            <ErrorAlert error={list.error} className="mb-3" />
            <DataTable
                key={tableKey}
                columns={columns}
                data={rows}
                isLoading={list.isLoading}
                selectable
                onSelectionChange={setSelected}
                onRowClick={onOpen}
                hasMore={list.hasNextPage}
                onLoadMore={() => void list.fetchNextPage()}
                isLoadingMore={list.isFetchingNextPage}
                empty={
                    <EmptyState
                        title={term ? `No ${collection} match "${term}"` : `No ${collection} yet`}
                    />
                }
            />
            {createDialog({ open: creating, onOpenChange: setCreating })}
            <ConfirmDialog
                open={confirming}
                onOpenChange={setConfirming}
                title={`Delete ${deletable.length} ${noun}${deletable.length === 1 ? '' : 's'}?`}
                description="This cannot be undone."
                onConfirm={() => remove.mutate(deletable)}
            />
        </div>
    )
}

/** Format the `created` epoch-millis column. */
export function formatCreated(v: unknown): string {
    return typeof v === 'number' ? new Date(v).toLocaleString() : ''
}
