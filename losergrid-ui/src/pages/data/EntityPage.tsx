import { useEffect, useRef, useState } from 'react'
import { Link, useNavigate, useParams } from '@tanstack/react-router'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { DownloadIcon, UploadIcon } from 'lucide-react'
import { entityApi } from '@/api/entities'
import { ApiError } from '@/api/errors'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { CopyButton } from '@/components/CopyButton'
import { ErrorAlert } from '@/components/ErrorAlert'
import { JsonEditor, jsonError } from '@/components/JsonEditor'
import { PageHeader } from '@/components/PageHeader'
import { useCurrentApp } from '@/components/useCurrentApp'
import { Button } from '@/components/ui/button'
import { toast } from '@/components/ui/sonner'
import { downloadAsset, fetchEntity, uploadAsset } from './api'
import { assetErrorMessage, formatBytes, stripReadOnly, type FileMetadata } from './logic'

export function EntityPage() {
    const { org, app } = useCurrentApp()
    const { collection = '', entity: id = '' } = useParams({ strict: false }) as {
        collection?: string
        entity?: string
    }
    const navigate = useNavigate()
    const qc = useQueryClient()
    const key = ['data', org, app, 'entity', collection, id]

    const query = useQuery({ queryKey: key, queryFn: () => fetchEntity(org, app, collection, id) })
    const entity = query.data

    const [text, setText] = useState('')
    const [dirty, setDirty] = useState(false)
    const [confirmDelete, setConfirmDelete] = useState(false)

    useEffect(() => {
        if (entity && !dirty) setText(JSON.stringify(stripReadOnly(entity), null, 2))
    }, [entity, dirty])

    const invalidate = () => qc.invalidateQueries({ queryKey: ['data', org, app] })

    const save = useMutation({
        mutationFn: () => entityApi.update(org, app, collection, id, JSON.parse(text)),
        onSuccess: async () => {
            setDirty(false)
            await invalidate()
            toast.success('Entity saved')
        },
    })
    const remove = useMutation({
        mutationFn: () => entityApi.delete(org, app, collection, id),
        onSuccess: async () => {
            await invalidate()
            toast.success('Entity deleted')
            await navigate({
                to: '/$org/$app/data',
                params: { org, app },
                search: { collection } as never,
            })
        },
    })

    const meta = entity?.['file-metadata'] as FileMetadata | undefined
    const path = `/${org}/${app}/${collection}/${id}`

    return (
        <div>
            <PageHeader
                title={
                    <>
                        <Link
                            to="/$org/$app/data"
                            params={{ org, app }}
                            search={{ collection } as never}
                            className="text-muted-foreground hover:underline"
                        >
                            {collection}
                        </Link>{' '}
                        / {entity ? ((entity.name as string) ?? entity.username ?? id) : id}
                    </>
                }
                actions={
                    <Button variant="destructive" onClick={() => setConfirmDelete(true)}>
                        Delete
                    </Button>
                }
            />
            <ErrorAlert error={query.error} />
            {entity && (
                <div className="space-y-6">
                    <dl className="grid gap-x-6 gap-y-2 rounded-md border bg-card p-4 text-sm sm:grid-cols-2">
                        <div className="flex items-center gap-1">
                            <dt className="text-muted-foreground">UUID</dt>
                            <dd className="font-mono">{entity.uuid}</dd>
                            <CopyButton value={entity.uuid} label="Copy UUID" />
                        </div>
                        <div className="flex items-center gap-1">
                            <dt className="text-muted-foreground">Path</dt>
                            <dd className="font-mono">{path}</dd>
                            <CopyButton value={path} label="Copy path" />
                        </div>
                        <div className="flex gap-1">
                            <dt className="text-muted-foreground">Type</dt>
                            <dd>{entity.type}</dd>
                        </div>
                        <div className="flex gap-1">
                            <dt className="text-muted-foreground">Created</dt>
                            <dd>
                                {entity.created ? new Date(entity.created).toLocaleString() : ''}
                            </dd>
                        </div>
                        <div className="flex gap-1">
                            <dt className="text-muted-foreground">Modified</dt>
                            <dd>
                                {entity.modified ? new Date(entity.modified).toLocaleString() : ''}
                            </dd>
                        </div>
                    </dl>

                    <section>
                        <h2 className="mb-2 text-sm font-medium">Properties</h2>
                        <JsonEditor
                            value={text}
                            height="360px"
                            onChange={(v) => {
                                setText(v)
                                setDirty(true)
                            }}
                        />
                        <ErrorAlert error={save.error} className="mt-2" />
                        <div className="mt-2 flex gap-2">
                            <Button
                                onClick={() => save.mutate()}
                                disabled={!dirty || jsonError(text) !== null || save.isPending}
                            >
                                Save
                            </Button>
                            {dirty && (
                                <Button
                                    variant="outline"
                                    onClick={() => {
                                        setDirty(false)
                                        save.reset()
                                    }}
                                >
                                    Revert
                                </Button>
                            )}
                        </div>
                    </section>

                    <ConnectionsSection
                        org={org}
                        app={app}
                        collection={collection}
                        id={id}
                        metadata={entity.metadata}
                    />

                    <AssetSection
                        org={org}
                        app={app}
                        collection={collection}
                        id={id}
                        meta={meta}
                        onChanged={() => qc.invalidateQueries({ queryKey: key })}
                    />
                </div>
            )}
            <ConfirmDialog
                open={confirmDelete}
                onOpenChange={setConfirmDelete}
                title="Delete this entity?"
                description="This cannot be undone."
                onConfirm={() => remove.mutate()}
            />
            {remove.error && <ErrorAlert error={remove.error} className="mt-3" />}
        </div>
    )
}

function ConnectionsSection({
    org,
    app,
    collection,
    id,
    metadata,
}: {
    org: string
    app: string
    collection: string
    id: string
    metadata?: Record<string, unknown>
}) {
    const verbs = (m: unknown) =>
        m && typeof m === 'object' ? Object.entries(m as Record<string, unknown>) : []
    const out = verbs(metadata?.connections)
    const inn = verbs(metadata?.connecting)
    if (out.length === 0 && inn.length === 0) return null
    const base = `/${org}/${app}/${collection}/${id}`
    const item = (verb: string, p: unknown, connecting: boolean) => {
        const rel = typeof p === 'string' ? p : `${base}${connecting ? '/connecting' : ''}/${verb}`
        // The API path below /{org}/{app} becomes the data page collection path.
        const target = rel.replace(`/${org}/${app}/`, '').replace(/^\//, '')
        return (
            <li key={`${connecting}-${verb}`} className="flex items-center gap-2 text-sm">
                <span className="font-medium">{verb}</span>
                <Link
                    to="/$org/$app/data"
                    params={{ org, app }}
                    search={{ collection: target } as never}
                    className="font-mono text-xs text-primary hover:underline"
                >
                    GET {rel}
                </Link>
            </li>
        )
    }
    return (
        <section>
            <h2 className="mb-2 text-sm font-medium">Connections</h2>
            <ul className="space-y-1">
                {out.map(([v, p]) => item(v, p, false))}
                {inn.map(([v, p]) => item(v, p, true))}
            </ul>
        </section>
    )
}

function AssetSection({
    org,
    app,
    collection,
    id,
    meta,
    onChanged,
}: {
    org: string
    app: string
    collection: string
    id: string
    meta?: FileMetadata
    onChanged: () => Promise<unknown>
}) {
    const input = useRef<HTMLInputElement>(null)
    const contentType = meta?.['content-type']
    const isImage = !!contentType?.startsWith('image/')

    const preview = useQuery({
        queryKey: ['data', org, app, 'asset', collection, id, meta?.etag, meta?.checksum],
        enabled: isImage,
        queryFn: async () => URL.createObjectURL(await downloadAsset(org, app, collection, id)),
        staleTime: Infinity,
        gcTime: 0,
    })

    const download = useMutation({
        mutationFn: async () => {
            const blob = await downloadAsset(org, app, collection, id)
            const url = URL.createObjectURL(blob)
            const a = document.createElement('a')
            a.href = url
            a.download = id
            a.click()
            setTimeout(() => URL.revokeObjectURL(url), 1000)
        },
    })

    const upload = useMutation({
        mutationFn: (file: File) => uploadAsset(org, app, collection, id, file),
        onSuccess: async () => {
            await onChanged()
            toast.success('File uploaded')
        },
    })
    const uploadError =
        upload.error instanceof ApiError
            ? new Error(
                  assetErrorMessage(upload.error.status, upload.error.code, upload.error.message),
              )
            : upload.error

    return (
        <section>
            <h2 className="mb-2 text-sm font-medium">Binary asset</h2>
            {meta ? (
                <div className="space-y-3 rounded-md border bg-card p-4 text-sm">
                    <dl className="grid gap-1 sm:grid-cols-2">
                        <div>Content type: {contentType}</div>
                        <div>
                            Size:{' '}
                            {meta['content-length'] !== undefined
                                ? formatBytes(meta['content-length'])
                                : ''}
                        </div>
                        <div className="break-all">Checksum: {meta.checksum}</div>
                        <div className="break-all">ETag: {meta.etag}</div>
                    </dl>
                    {isImage && preview.data && (
                        <img
                            src={preview.data}
                            alt="Asset preview"
                            className="max-h-64 rounded border"
                        />
                    )}
                    <Button
                        variant="outline"
                        size="sm"
                        onClick={() => download.mutate()}
                        disabled={download.isPending}
                    >
                        <DownloadIcon /> {download.isPending ? 'Downloading...' : 'Download'}
                    </Button>
                    <ErrorAlert error={download.error} />
                </div>
            ) : (
                <p className="mb-2 text-sm text-muted-foreground">
                    This entity has no binary asset.
                </p>
            )}
            <div className="mt-2">
                <input
                    ref={input}
                    type="file"
                    className="hidden"
                    aria-label="Choose file"
                    onChange={(e) => {
                        const f = e.target.files?.[0]
                        if (f) upload.mutate(f)
                        e.target.value = ''
                    }}
                />
                <Button
                    variant="outline"
                    size="sm"
                    disabled={upload.isPending}
                    onClick={() => input.current?.click()}
                >
                    <UploadIcon />
                    {upload.isPending ? 'Uploading...' : meta ? 'Replace file' : 'Upload file'}
                </Button>
                <ErrorAlert error={uploadError} className="mt-2" />
            </div>
        </section>
    )
}
