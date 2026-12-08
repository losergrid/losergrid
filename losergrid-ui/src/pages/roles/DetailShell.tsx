import type { ReactNode } from 'react'
import { Link, useParams, useSearch } from '@tanstack/react-router'
import { ChevronLeftIcon } from 'lucide-react'
import type { Entity } from '@/api/types'
import { ErrorAlert } from '@/components/ErrorAlert'
import { PageHeader } from '@/components/PageHeader'
import { PageTabs, useTabNavigate, type PageTab } from '@/components/PageTabs'
import { Skeleton } from '@/components/ui/skeleton'
import { useCurrentApp } from '@/components/useCurrentApp'
import { useEntity, type RbacCollection } from './api'

export interface DetailShellProps {
    collection: RbacCollection
    /** Route param holding the entity name or uuid. */
    param: 'user' | 'group' | 'role'
    tabs: PageTab[]
    title: (e: Entity) => string
    description?: (e: Entity) => ReactNode
    render: (tab: string, entity: Entity, ctx: { org: string; app: string }) => ReactNode
}

/** Loads the entity named by the route, shows the header and tab bar bound to `?tab=`. */
export function DetailShell({
    collection,
    param,
    tabs,
    title,
    description,
    render,
}: DetailShellProps) {
    const { org, app } = useCurrentApp()
    const id = (useParams({ strict: false }) as Record<string, string | undefined>)[param] ?? ''
    const search = useSearch({ strict: false }) as { tab?: string }
    const setTab = useTabNavigate()
    const entity = useEntity(org, app, collection, id)
    const active = tabs.some((t) => t.value === search.tab) ? search.tab! : tabs[0].value

    return (
        <div>
            <Link
                to={`/$org/$app/${collection}`}
                params={{ org, app }}
                className="mb-2 inline-flex items-center gap-1 text-sm text-muted-foreground hover:text-foreground"
            >
                <ChevronLeftIcon className="size-4" />{' '}
                {collection[0].toUpperCase() + collection.slice(1)}
            </Link>
            {entity.isLoading ? (
                <Skeleton className="h-9 w-64" />
            ) : entity.data ? (
                <>
                    <PageHeader
                        title={title(entity.data)}
                        description={description?.(entity.data)}
                    />
                    <PageTabs tabs={tabs} value={active} onChange={setTab} />
                    {render(active, entity.data, { org, app })}
                </>
            ) : (
                <ErrorAlert error={entity.error} />
            )}
        </div>
    )
}
