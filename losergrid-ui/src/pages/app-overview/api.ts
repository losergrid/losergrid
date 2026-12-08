import { apiFetch, join } from '@/api/client'
import type { ManagementEnvelope, UsergridEnvelope } from '@/api/types'
import type { NewCredentials } from '@/pages/org/api'

export interface CollectionInfo {
    name: string
    title?: string
    type?: string
    count: number
    countCapped?: boolean
}

export interface ReindexResult {
    appId: string
    collections: number
    indexed: number
    durationMs: number
}

/** `GET /{org}/{app}`: collections come from `entities[0].metadata.collections`. */
export async function getCollections(org: string, app: string): Promise<CollectionInfo[]> {
    const res = await apiFetch<UsergridEnvelope>(join(org, app))
    const cols = (res.entities[0]?.metadata?.collections ?? {}) as Record<string, CollectionInfo>
    return Object.values(cols)
}

/** `GET /management/orgs/{org}/apps/{app}/credentials` */
export async function getAppClientId(org: string, app: string): Promise<string | null> {
    const res = await apiFetch<ManagementEnvelope<{ credentials: { client_id: string | null } }>>(
        join('management', 'orgs', org, 'apps', app, 'credentials'),
    )
    return res.data.credentials.client_id ?? null
}

/** `POST /management/orgs/{org}/apps/{app}/credentials` */
export async function rotateAppCredentials(org: string, app: string): Promise<NewCredentials> {
    const res = await apiFetch<ManagementEnvelope<{ credentials: NewCredentials }>>(
        join('management', 'orgs', org, 'apps', app, 'credentials'),
        { method: 'POST' },
    )
    return res.data.credentials
}

/** `POST /management/apps/{uuid}/reindex`: takes the app UUID, not the name. */
export async function reindexApp(appId: string): Promise<ReindexResult> {
    const res = await apiFetch<ManagementEnvelope<{ reindex: ReindexResult }>>(
        join('management', 'apps', appId, 'reindex'),
        { method: 'POST' },
    )
    return res.data.reindex
}
