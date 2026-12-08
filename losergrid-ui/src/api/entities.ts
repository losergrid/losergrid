import { apiFetch, join } from './client'
import type { Entity, UsergridEnvelope } from './types'

export interface ListParams {
    /** Usergrid `ql` query, for example `select * where name = 'x'`. */
    ql?: string
    limit?: number
    /** Cursor from a previous response. */
    cursor?: string
}

/**
 * Data-plane helper for `/{org}/{app}/{collection}`. `collection` may contain slashes for nested
 * paths such as `users/dave/groups`. Every call returns the Usergrid envelope.
 */
export const entityApi = {
    /** `GET /{org}/{app}/{collection}?ql=&limit=&cursor=` */
    list(org: string, app: string, collection: string, params: ListParams = {}) {
        return apiFetch<UsergridEnvelope>(entityPath(org, app, collection), {
            query: { ...params },
        })
    },
    /** `GET /{org}/{app}/{collection}/{id}` (id is a uuid or name) */
    get(org: string, app: string, collection: string, id: string) {
        return apiFetch<UsergridEnvelope>(entityPath(org, app, collection, id))
    },
    /** `POST /{org}/{app}/{collection}` */
    create(
        org: string,
        app: string,
        collection: string,
        body: Partial<Entity> | Record<string, unknown>,
    ) {
        return apiFetch<UsergridEnvelope>(entityPath(org, app, collection), {
            method: 'POST',
            body,
        })
    },
    /** `PUT /{org}/{app}/{collection}/{id}` */
    update(
        org: string,
        app: string,
        collection: string,
        id: string,
        body: Record<string, unknown>,
    ) {
        return apiFetch<UsergridEnvelope>(entityPath(org, app, collection, id), {
            method: 'PUT',
            body,
        })
    },
    /** `DELETE /{org}/{app}/{collection}/{id}` */
    delete(org: string, app: string, collection: string, id: string) {
        return apiFetch<UsergridEnvelope>(entityPath(org, app, collection, id), {
            method: 'DELETE',
        })
    },
}

function entityPath(org: string, app: string, collection: string, id?: string): string {
    const parts = collection.split('/').filter(Boolean)
    return join(org, app, ...parts, ...(id ? [id] : []))
}
