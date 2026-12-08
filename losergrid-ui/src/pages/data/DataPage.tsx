import { useEffect, useMemo, useState } from 'react'
import { Link, useNavigate, useSearch } from '@tanstack/react-router'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import type { ColumnDef } from '@tanstack/react-table'
import { PlusIcon, PlayIcon, Trash2Icon } from 'lucide-react'
import { entityApi } from '@/api/entities'
import type { Entity, UsergridEnvelope } from '@/api/types'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { DataTable } from '@/components/DataTable'
import { EmptyState } from '@/components/EmptyState'
import { ErrorAlert } from '@/components/ErrorAlert'
import { JsonEditor, jsonError } from '@/components/JsonEditor'
import { PageHeader } from '@/components/PageHeader'
import { useCurrentApp } from '@/components/useCurrentApp'
import { Button } from '@/components/ui/button'
import {
    Dialog,
    DialogContent,
    DialogDescription,
    DialogFooter,
    DialogHeader,
    DialogTitle,
} from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import {
    Select,
    SelectContent,
    SelectItem,
    SelectTrigger,
    SelectValue,
} from '@/components/ui/select'
import { toast } from '@/components/ui/sonner'
import { fetchCollections, runRequest } from './api'
import {
    buildRequest,
    collectionPath,
    DEFAULT_LIMIT,
    displayName,
    entityCollection,
    firstPage,
    formatCount,
    METHODS,
    nextPage,
    pathToCollection,
    prevPage,
    type Method,
    type Paging,
} from './logic'

interface DataSearchParams {
    collection?: string
    ql?: string
    limit?: number
    cursor?: string
}

export function DataPage() {
    const { org, app } = useCurrentApp()
    const search = useSearch({ strict: false }) as DataSearchParams
    const navigate = useNavigate()
    const qc = useQueryClient()

    const go = (next: DataSearchParams) => void navigate({ to: '.', search: next as never })

    // Query bar draft state; the URL holds the committed query.
    const [method, setMethod] = useState<Method>('GET')
    const [path, setPath] = useState(collectionPath(search.collection))
    const [ql, setQl] = useState(search.ql ?? '')
    const [limit, setLimit] = useState(String(search.limit ?? DEFAULT_LIMIT))
    const [body, setBody] = useState('{\n  \n}')
    const [paging, setPaging] = useState<Paging>({ ...firstPage, cursor: search.cursor })
    const [view, setView] = useState<'table' | 'json'>('table')
    const [selected, setSelected] = useState<Entity[]>([])
    const [tableKey, setTableKey] = useState(0)
    const [createOpen, setCreateOpen] = useState(false)
    const [confirm, setConfirm] = useState<'bulk' | 'request' | null>(null)
    const [formError, setFormError] = useState<string | null>(null)

    // Keep the form in step with the URL (back button, links from the entity page).
    useEffect(() => {
        setPath(collectionPath(search.collection))
        setQl(search.ql ?? '')
        setLimit(String(search.limit ?? DEFAULT_LIMIT))
        setPaging((p) => (p.cursor === search.cursor ? p : { stack: [], cursor: search.cursor }))
    }, [search.collection, search.ql, search.limit, search.cursor])

    const collections = useQuery({
        queryKey: ['data', org, app, 'collections'],
        queryFn: () => fetchCollections(org, app),
    })

    const listKey = [
        'data',
        org,
        app,
        'list',
        search.collection,
        search.ql,
        search.limit,
        search.cursor,
    ]
    const list = useQuery({
        queryKey: listKey,
        enabled: !!search.collection,
        queryFn: () =>
            runRequest(
                org,
                app,
                buildRequest({
                    method: 'GET',
                    path: collectionPath(search.collection),
                    ql: search.ql,
                    limit: search.limit,
                    cursor: search.cursor,
                }),
            ),
    })

    // POST, PUT and DELETE results.
    const write = useMutation({
        mutationFn: () =>
            runRequest(
                org,
                app,
                buildRequest({ method, path, ql, limit: Number(limit) || undefined, body }),
            ),
        onSuccess: () => {
            void qc.invalidateQueries({ queryKey: ['data', org, app] })
        },
    })

    const bulkDelete = useMutation({
        mutationFn: async (rows: Entity[]) => {
            const results = await Promise.allSettled(
                rows.map((r) => entityApi.delete(org, app, entityCollection(r), r.uuid)),
            )
            return results.filter((r) => r.status === 'rejected').length
        },
        onSuccess: (failed, rows) => {
            if (failed) toast.error(`${failed} of ${rows.length} deletes failed`)
            else
                toast.success(`Deleted ${rows.length} ${rows.length === 1 ? 'entity' : 'entities'}`)
            setSelected([])
            setTableKey((k) => k + 1)
            void qc.invalidateQueries({ queryKey: ['data', org, app] })
        },
    })

    const showingWrite = method !== 'GET' && (write.data || write.error)
    const envelope: UsergridEnvelope | undefined = showingWrite ? write.data : list.data
    const error = showingWrite ? write.error : list.error
    const loading = !showingWrite && !!search.collection && list.isLoading

    function run() {
        setFormError(null)
        const segs = pathToCollection(path)
        try {
            buildRequest({ method, path, ql, limit: Number(limit) || undefined, body })
        } catch (e) {
            setFormError((e as Error).message)
            return
        }
        if (method === 'GET') {
            write.reset()
            // Running the same query again must hit the API again, not reuse the cached result.
            void qc.invalidateQueries({ queryKey: ['data', org, app, 'list'] })
            setPaging(firstPage)
            go({
                collection: segs,
                ql: ql.trim() || undefined,
                limit: Number(limit) > 0 ? Number(limit) : undefined,
            })
        } else if (method === 'DELETE') {
            setConfirm('request')
        } else {
            write.mutate()
        }
    }

    function selectCollection(name: string) {
        write.reset()
        setMethod('GET')
        setPaging(firstPage)
        go({ collection: name })
    }

    function page(p: Paging) {
        setPaging(p)
        go({ ...search, cursor: p.cursor })
    }

    const columns = useMemo<ColumnDef<Entity>[]>(
        () => [
            {
                accessorKey: 'uuid',
                header: 'UUID',
                cell: ({ row }) => (
                    <Link
                        to="/$org/$app/data/$collection/$entity"
                        params={{
                            org,
                            app,
                            collection: entityCollection(row.original),
                            entity: row.original.uuid,
                        }}
                        className="font-mono text-xs text-primary hover:underline"
                    >
                        {row.original.uuid}
                    </Link>
                ),
            },
            { accessorKey: 'type', header: 'Type' },
            { id: 'name', header: 'Name', cell: ({ row }) => displayName(row.original) },
            {
                accessorKey: 'modified',
                header: 'Modified',
                cell: ({ row }) =>
                    row.original.modified ? new Date(row.original.modified).toLocaleString() : '',
            },
        ],
        [org, app],
    )

    return (
        <div>
            <PageHeader title="Data" description="Browse collections and run ql queries." />
            <div className="grid gap-4 lg:grid-cols-[16rem_1fr]">
                <aside className="rounded-md border bg-card p-3">
                    <div className="mb-2 flex items-center justify-between">
                        <h2 className="text-sm font-medium">Collections</h2>
                        <Button size="sm" variant="outline" onClick={() => setCreateOpen(true)}>
                            <PlusIcon /> Create
                        </Button>
                    </div>
                    <ErrorAlert error={collections.error} />
                    {collections.data?.length === 0 && (
                        <p className="text-sm text-muted-foreground">
                            No collections yet. A collection exists once it has an entity.
                        </p>
                    )}
                    <ul className="flex flex-col gap-0.5">
                        {collections.data?.map((c) => (
                            <li key={c.name}>
                                <button
                                    type="button"
                                    onClick={() => selectCollection(c.name)}
                                    className={`flex w-full items-center justify-between rounded px-2 py-1.5 text-left text-sm hover:bg-accent ${
                                        search.collection === c.name ? 'bg-accent font-medium' : ''
                                    }`}
                                >
                                    <span className="truncate">/{c.name}</span>
                                    <span className="ml-2 text-xs text-muted-foreground">
                                        {c.countCapped ? '10,000+' : formatCount(c)}
                                    </span>
                                </button>
                            </li>
                        ))}
                    </ul>
                </aside>

                <section className="min-w-0 space-y-3">
                    <form
                        className="flex flex-wrap items-end gap-2 rounded-md border bg-card p-3"
                        onSubmit={(e) => {
                            e.preventDefault()
                            run()
                        }}
                    >
                        <div className="w-28">
                            <Label className="mb-1 block text-xs">Method</Label>
                            <Select value={method} onValueChange={(v) => setMethod(v as Method)}>
                                <SelectTrigger aria-label="Method">
                                    <SelectValue />
                                </SelectTrigger>
                                <SelectContent>
                                    {METHODS.map((m) => (
                                        <SelectItem key={m} value={m}>
                                            {m}
                                        </SelectItem>
                                    ))}
                                </SelectContent>
                            </Select>
                        </div>
                        <div className="min-w-40 flex-1">
                            <Label htmlFor="data-path" className="mb-1 block text-xs">
                                Path
                            </Label>
                            <Input
                                id="data-path"
                                value={path}
                                placeholder="/users"
                                onChange={(e) => setPath(e.target.value)}
                            />
                        </div>
                        <div className="min-w-56 flex-[2]">
                            <Label htmlFor="data-ql" className="mb-1 block text-xs">
                                Query (ql)
                            </Label>
                            <Input
                                id="data-ql"
                                value={ql}
                                placeholder="select * where name = 'fred'"
                                onChange={(e) => setQl(e.target.value)}
                            />
                        </div>
                        <div className="w-20">
                            <Label htmlFor="data-limit" className="mb-1 block text-xs">
                                Limit
                            </Label>
                            <Input
                                id="data-limit"
                                type="number"
                                min={1}
                                value={limit}
                                onChange={(e) => setLimit(e.target.value)}
                            />
                        </div>
                        <Button type="submit" disabled={write.isPending}>
                            <PlayIcon /> Run
                        </Button>
                    </form>

                    {(method === 'POST' || method === 'PUT') && (
                        <div>
                            <Label className="mb-1 block text-xs">Request body (JSON)</Label>
                            <JsonEditor value={body} onChange={setBody} height="160px" />
                        </div>
                    )}

                    <ErrorAlert error={formError ?? error} />

                    {!search.collection && !showingWrite ? (
                        <EmptyState
                            title="Pick a collection"
                            description="Select a collection on the left, or enter a path and press Run."
                        />
                    ) : (
                        <>
                            <div className="flex flex-wrap items-center justify-between gap-2">
                                <p className="text-sm text-muted-foreground">
                                    {envelope &&
                                        `${envelope.count ?? envelope.entities?.length ?? 0} results` +
                                            (envelope.duration !== undefined
                                                ? ` in ${envelope.duration} ms`
                                                : '')}
                                </p>
                                <div className="flex items-center gap-2">
                                    {selected.length > 0 && (
                                        <Button
                                            size="sm"
                                            variant="destructive"
                                            onClick={() => setConfirm('bulk')}
                                        >
                                            <Trash2Icon /> Delete {selected.length}
                                        </Button>
                                    )}
                                    <div className="inline-flex rounded-md border" role="group">
                                        {(['table', 'json'] as const).map((v) => (
                                            <Button
                                                key={v}
                                                size="sm"
                                                variant={view === v ? 'secondary' : 'ghost'}
                                                aria-pressed={view === v}
                                                onClick={() => setView(v)}
                                            >
                                                {v === 'table' ? 'Table' : 'JSON'}
                                            </Button>
                                        ))}
                                    </div>
                                </div>
                            </div>

                            {view === 'table' ? (
                                <DataTable
                                    key={tableKey + (search.cursor ?? '') + search.collection}
                                    columns={columns}
                                    data={envelope?.entities ?? []}
                                    isLoading={loading}
                                    selectable
                                    onSelectionChange={setSelected}
                                    empty={<EmptyState title="No entities match" />}
                                />
                            ) : (
                                <JsonEditor
                                    readOnly
                                    height="420px"
                                    value={JSON.stringify(envelope ?? {}, null, 2)}
                                />
                            )}

                            {!showingWrite && (
                                <div className="flex justify-between">
                                    <Button
                                        size="sm"
                                        variant="outline"
                                        disabled={paging.stack.length === 0}
                                        onClick={() => page(prevPage(paging))}
                                    >
                                        Previous
                                    </Button>
                                    <Button
                                        size="sm"
                                        variant="outline"
                                        disabled={!envelope?.cursor}
                                        onClick={() =>
                                            envelope?.cursor &&
                                            page(nextPage(paging, envelope.cursor))
                                        }
                                    >
                                        Next page
                                    </Button>
                                </div>
                            )}
                        </>
                    )}
                </section>
            </div>

            <CreateCollectionDialog
                open={createOpen}
                onOpenChange={setCreateOpen}
                onCreated={(name) => {
                    void qc.invalidateQueries({ queryKey: ['data', org, app] })
                    selectCollection(name)
                }}
            />

            <ConfirmDialog
                open={confirm === 'bulk'}
                onOpenChange={(o) => !o && setConfirm(null)}
                title={`Delete ${selected.length} selected ${selected.length === 1 ? 'entity' : 'entities'}?`}
                description="This cannot be undone."
                onConfirm={() => bulkDelete.mutateAsync(selected).then(() => undefined)}
            />
            <ConfirmDialog
                open={confirm === 'request'}
                onOpenChange={(o) => !o && setConfirm(null)}
                title="Run this DELETE?"
                description={`DELETE ${path}${ql.trim() ? ` where ${ql.trim()}` : ''} removes the matching entities. This cannot be undone.`}
                onConfirm={() => write.mutate()}
            />
        </div>
    )
}

function CreateCollectionDialog({
    open,
    onOpenChange,
    onCreated,
}: {
    open: boolean
    onOpenChange: (o: boolean) => void
    onCreated: (name: string) => void
}) {
    const { org, app } = useCurrentApp()
    const [name, setName] = useState('')
    const [body, setBody] = useState('{\n  "name": "first"\n}')
    const create = useMutation({
        mutationFn: () => entityApi.create(org, app, name.trim(), JSON.parse(body)),
        onSuccess: () => {
            toast.success(`Collection "${name.trim()}" created`)
            onOpenChange(false)
            onCreated(name.trim())
            setName('')
        },
    })
    const invalid = !name.trim() || jsonError(body) !== null
    return (
        <Dialog
            open={open}
            onOpenChange={(o) => {
                if (!o) create.reset()
                onOpenChange(o)
            }}
        >
            <DialogContent>
                <form
                    className="grid gap-4"
                    onSubmit={(e) => {
                        e.preventDefault()
                        if (!invalid) create.mutate()
                    }}
                >
                    <DialogHeader>
                        <DialogTitle>Create Collection</DialogTitle>
                        <DialogDescription>
                            A collection exists once it has an entity. This posts the first one.
                        </DialogDescription>
                    </DialogHeader>
                    <div className="flex flex-col gap-1.5">
                        <Label htmlFor="collection-name">Collection name</Label>
                        <Input
                            id="collection-name"
                            autoFocus
                            value={name}
                            onChange={(e) => setName(e.target.value)}
                        />
                    </div>
                    <div className="flex flex-col gap-1.5">
                        <Label>First entity (JSON)</Label>
                        <JsonEditor value={body} onChange={setBody} height="160px" />
                    </div>
                    <ErrorAlert error={create.error} />
                    <DialogFooter>
                        <Button type="button" variant="outline" onClick={() => onOpenChange(false)}>
                            Cancel
                        </Button>
                        <Button type="submit" disabled={invalid || create.isPending}>
                            Create
                        </Button>
                    </DialogFooter>
                </form>
            </DialogContent>
        </Dialog>
    )
}
