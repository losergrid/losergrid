import { apiFetch, apiFetchRaw, join } from '@/api/client'
import type { Entity, UsergridEnvelope } from '@/api/types'
import type { BuiltRequest, CollectionInfo } from './logic'

/** `GET /{org}/{app}`: the collections with entity counts. */
export async function fetchCollections(org: string, app: string): Promise<CollectionInfo[]> {
    const env = await apiFetch<UsergridEnvelope>(join(org, app))
    const cols = (env.entities?.[0]?.metadata?.collections ?? {}) as Record<string, CollectionInfo>
    return Object.entries(cols)
        .map(([name, c]) => ({ ...c, name: c.name ?? name }))
        .sort((a, b) => a.name.localeCompare(b.name))
}

/** Run a request built by `buildRequest`. */
export function runRequest(org: string, app: string, req: BuiltRequest) {
    return apiFetch<UsergridEnvelope>(join(org, app, ...req.segments), {
        method: req.method,
        query: req.query,
        body: req.body,
    })
}

/** `GET /{org}/{app}/{collection}/{id}` */
export async function fetchEntity(org: string, app: string, collection: string, id: string) {
    const env = await apiFetch<UsergridEnvelope>(join(org, app, ...collection.split('/'), id))
    const entity = env.entities?.[0]
    if (!entity) throw new Error('Entity not found')
    return entity as Entity
}

/** Download the binary asset. */
export async function downloadAsset(
    org: string,
    app: string,
    collection: string,
    id: string,
): Promise<Blob> {
    const res = await apiFetchRaw(join(org, app, ...collection.split('/'), id), {
        query: { download: true },
        headers: { Accept: '*/*' },
    })
    return res.blob()
}

/** Replace the binary asset: PUT the raw file with its content type. */
export function uploadAsset(org: string, app: string, collection: string, id: string, file: File) {
    return apiFetchRaw(join(org, app, ...collection.split('/'), id), {
        method: 'PUT',
        headers: { 'Content-Type': file.type || 'application/octet-stream' },
        body: file,
    })
}
