import { useState } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import { PlusIcon, XIcon } from 'lucide-react'
import { toast } from 'sonner'
import { entityApi } from '@/api/entities'
import type { Entity } from '@/api/types'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { EmptyState } from '@/components/EmptyState'
import { ErrorAlert } from '@/components/ErrorAlert'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Skeleton } from '@/components/ui/skeleton'
import {
    buildSearchQl,
    changeMember,
    entityLabel,
    SEARCH_FIELDS,
    toastError,
    useInvalidateRbac,
    useMembers,
    type RbacCollection,
} from './api'

export interface MembershipPanelProps {
    org: string
    app: string
    /** The entity that owns the list. */
    collection: RbacCollection
    ownerId: string
    /** What is listed: `users`, `groups` or `roles`. */
    verb: RbacCollection
    /** Singular noun for button labels, for example "role". */
    noun: string
    /** Optional link to a member, rendered around its label. */
    renderLabel?: (member: Entity, label: string) => React.ReactNode
}

/** Members list with an add picker and remove buttons, for one RBAC relation. */
export function MembershipPanel({
    org,
    app,
    collection,
    ownerId,
    verb,
    noun,
    renderLabel,
}: MembershipPanelProps) {
    const members = useMembers(org, app, collection, ownerId, verb)
    const invalidate = useInvalidateRbac(org, app)
    const [removing, setRemoving] = useState<Entity | null>(null)

    const change = useMutation({
        mutationFn: ({ target, add }: { target: Entity; add: boolean }) =>
            changeMember(org, app, collection, ownerId, verb, target.uuid, add),
        onSuccess: (_d, { target, add }) =>
            toast.success(`${add ? 'Added' : 'Removed'} ${entityLabel(verb, target)}`),
        onError: toastError,
        onSettled: invalidate,
    })

    const list = members.data ?? []
    return (
        <section className="space-y-3">
            <EntityPicker
                org={org}
                app={app}
                collection={verb}
                noun={noun}
                exclude={list.map((m) => m.uuid)}
                pending={change.isPending}
                onPick={(target) => change.mutate({ target, add: true })}
            />
            <ErrorAlert error={members.error} />
            <div className="rounded-md border bg-card">
                {members.isLoading ? (
                    <div className="p-3">
                        <Skeleton className="h-5 w-full" />
                    </div>
                ) : list.length === 0 ? (
                    <EmptyState title={`No ${verb}`} />
                ) : (
                    <ul className="divide-y">
                        {list.map((m) => {
                            const label = entityLabel(verb, m)
                            return (
                                <li
                                    key={m.uuid}
                                    className="flex items-center justify-between gap-2 px-3 py-2 text-sm"
                                >
                                    <span className="min-w-0 truncate">
                                        {renderLabel ? renderLabel(m, label) : label}
                                    </span>
                                    <Button
                                        variant="ghost"
                                        size="icon"
                                        className="size-8"
                                        aria-label={`Remove ${label}`}
                                        disabled={change.isPending}
                                        onClick={() => setRemoving(m)}
                                    >
                                        <XIcon />
                                    </Button>
                                </li>
                            )
                        })}
                    </ul>
                )}
            </div>
            <ConfirmDialog
                open={removing !== null}
                onOpenChange={(o) => !o && setRemoving(null)}
                title={`Remove ${noun}?`}
                description={removing ? `Remove ${entityLabel(verb, removing)}.` : undefined}
                confirmLabel="Remove"
                onConfirm={() => {
                    if (removing) change.mutate({ target: removing, add: false })
                    setRemoving(null)
                }}
            />
        </section>
    )
}

interface EntityPickerProps {
    org: string
    app: string
    collection: RbacCollection
    noun: string
    /** uuids to hide (already members). */
    exclude: string[]
    pending?: boolean
    onPick: (e: Entity) => void
}

/** Text filter plus a short list (limit 50) of entities from a collection. */
export function EntityPicker({
    org,
    app,
    collection,
    noun,
    exclude,
    pending,
    onPick,
}: EntityPickerProps) {
    const [term, setTerm] = useState('')
    const [open, setOpen] = useState(false)
    const ql = buildSearchQl(SEARCH_FIELDS[collection], term)
    const results = useQuery({
        queryKey: ['entities', org, app, 'picker', collection, ql ?? ''],
        enabled: open,
        queryFn: () => entityApi.list(org, app, collection, { ql, limit: 50 }),
    })
    const options = (results.data?.entities ?? []).filter((e) => !exclude.includes(e.uuid))

    if (!open) {
        return (
            <Button size="sm" onClick={() => setOpen(true)}>
                <PlusIcon /> Add {noun}
            </Button>
        )
    }
    return (
        <div className="space-y-2 rounded-md border bg-card p-3">
            <div className="flex items-center gap-2">
                <Input
                    autoFocus
                    placeholder={`Filter ${collection}...`}
                    aria-label={`Filter ${collection}`}
                    value={term}
                    onChange={(e) => setTerm(e.target.value)}
                />
                <Button
                    variant="ghost"
                    size="sm"
                    onClick={() => {
                        setOpen(false)
                        setTerm('')
                    }}
                >
                    Done
                </Button>
            </div>
            <ErrorAlert error={results.error} />
            <ul
                role="listbox"
                aria-label={`Available ${collection}`}
                className="max-h-56 overflow-auto"
            >
                {results.isLoading && (
                    <li className="p-2 text-sm text-muted-foreground">Loading...</li>
                )}
                {!results.isLoading && options.length === 0 && (
                    <li className="p-2 text-sm text-muted-foreground">Nothing to add</li>
                )}
                {options.map((e) => (
                    <li key={e.uuid} role="option" aria-selected={false}>
                        <button
                            type="button"
                            disabled={pending}
                            onClick={() => onPick(e)}
                            className="w-full rounded px-2 py-1.5 text-left text-sm hover:bg-accent disabled:opacity-50"
                        >
                            {entityLabel(collection, e)}
                        </button>
                    </li>
                ))}
            </ul>
        </div>
    )
}
