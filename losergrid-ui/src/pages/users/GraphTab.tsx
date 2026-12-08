import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { Link } from '@tanstack/react-router'
import { entityApi } from '@/api/entities'
import type { Entity } from '@/api/types'
import { EmptyState } from '@/components/EmptyState'
import { ErrorAlert } from '@/components/ErrorAlert'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Skeleton } from '@/components/ui/skeleton'
import { collectionOf, connectionVerbs } from '../roles/api'

export interface GraphTabProps {
    org: string
    app: string
    user: Entity
}

/** Outgoing connections (`metadata.connections`) and incoming ones (`metadata.connecting`). */
export function GraphTab({ org, app, user }: GraphTabProps) {
    const [extra, setExtra] = useState<string[]>([])
    const [verb, setVerb] = useState('')
    const outgoing = [...new Set([...connectionVerbs(user.metadata, 'connections'), ...extra])]
    const incoming = connectionVerbs(user.metadata, 'connecting')

    return (
        <div className="space-y-6">
            <form
                className="flex max-w-md gap-2"
                onSubmit={(e) => {
                    e.preventDefault()
                    const v = verb.trim()
                    if (v && !outgoing.includes(v)) setExtra((p) => [...p, v])
                    setVerb('')
                }}
            >
                <Input
                    aria-label="Connection verb"
                    placeholder="Look up a verb, for example likes"
                    value={verb}
                    onChange={(e) => setVerb(e.target.value)}
                />
                <Button type="submit" variant="outline">
                    Look up
                </Button>
            </form>
            <Section title="Outgoing" empty="No outgoing connections">
                {outgoing.map((v) => (
                    <VerbList key={v} org={org} app={app} user={user} verb={v} incoming={false} />
                ))}
            </Section>
            <Section title="Incoming" empty="No incoming connections">
                {incoming.map((v) => (
                    <VerbList key={v} org={org} app={app} user={user} verb={v} incoming />
                ))}
            </Section>
        </div>
    )
}

function Section({
    title,
    empty,
    children,
}: {
    title: string
    empty: string
    children: React.ReactNode[]
}) {
    return (
        <section className="space-y-2">
            <h2 className="text-lg font-medium">{title}</h2>
            {children.length === 0 ? <EmptyState title={empty} /> : children}
        </section>
    )
}

function VerbList({
    org,
    app,
    user,
    verb,
    incoming,
}: {
    org: string
    app: string
    user: Entity
    verb: string
    incoming: boolean
}) {
    const path = incoming ? `users/${user.uuid}/connecting/${verb}` : `users/${user.uuid}/${verb}`
    const q = useQuery({
        queryKey: ['entities', org, app, 'graph', path],
        queryFn: () => entityApi.list(org, app, path, { limit: 50 }),
    })
    return (
        <div className="rounded-md border bg-card">
            <div className="border-b px-3 py-2 text-sm font-medium">
                {incoming ? `connecting / ${verb}` : verb}
            </div>
            {q.isLoading ? (
                <div className="p-3">
                    <Skeleton className="h-5 w-full" />
                </div>
            ) : (
                <>
                    <ErrorAlert error={q.error} className="m-3" />
                    <ul className="divide-y">
                        {(q.data?.entities ?? []).map((e) => (
                            <li key={e.uuid} className="px-3 py-2 text-sm">
                                <EntityLink org={org} app={app} entity={e} />
                            </li>
                        ))}
                        {q.data?.entities.length === 0 && (
                            <li className="px-3 py-2 text-sm text-muted-foreground">None</li>
                        )}
                    </ul>
                </>
            )}
        </div>
    )
}

function EntityLink({ org, app, entity }: { org: string; app: string; entity: Entity }) {
    const collection = collectionOf(entity) ?? `${entity.type}s`
    const label = String(entity.username ?? entity.name ?? entity.path ?? entity.uuid)
    if (collection === 'users') {
        return (
            <Link
                to="/$org/$app/users/$user"
                params={{ org, app, user: String(entity.username ?? entity.uuid) }}
                className="hover:underline"
            >
                {label}
            </Link>
        )
    }
    return (
        <Link
            to="/$org/$app/data/$collection/$entity"
            params={{ org, app, collection, entity: entity.uuid }}
            className="hover:underline"
        >
            {label} <span className="text-muted-foreground">({collection})</span>
        </Link>
    )
}
