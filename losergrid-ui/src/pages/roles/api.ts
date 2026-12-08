import { useQuery, useQueryClient } from '@tanstack/react-query'
import { toast } from 'sonner'
import { ApiError, apiFetch, join } from '@/api/client'
import { entityApi } from '@/api/entities'
import type { Entity } from '@/api/types'

/** Built-in roles every app has; they cannot be deleted. */
export const BUILT_IN_ROLES = ['admin', 'default', 'guest']
export const isBuiltInRole = (name: unknown) =>
    typeof name === 'string' && BUILT_IN_ROLES.includes(name.toLowerCase())

export type RbacCollection = 'users' | 'groups' | 'roles'

/** Fields that are not editable in the JSON editors. */
export const READ_ONLY_FIELDS = ['uuid', 'type', 'created', 'modified', 'metadata']

/** Message for a failed request. A 403 explains who may change RBAC data. */
export function errorMessage(e: unknown): string {
    if (e instanceof ApiError && e.status === 403) {
        return 'Not allowed (403). Only org admins, clients and app-admin users can change roles, permissions and memberships.'
    }
    return e instanceof Error ? e.message : String(e)
}

/** Toast an error from a failed mutation. */
export const toastError = (e: unknown) => toast.error(errorMessage(e))

/** Escape a value for a single-quoted `ql` string. */
export const qlString = (v: string) => `'${v.replace(/\\/g, '\\\\').replace(/'/g, "\\'")}'`

/**
 * Build a prefix-search `ql` over `fields`: `a contains 'term*' or b contains 'term*'`. Returns
 * undefined for a blank term. Whitespace is trimmed; `*` in the term is kept so users can add their
 * own wildcards. The server applies wildcards only with `contains`; with `=` a `*` is a literal.
 */
export function buildSearchQl(fields: string[], term: string): string | undefined {
    const t = term.trim()
    if (!t) return undefined
    const pattern = t.endsWith('*') ? t : `${t}*`
    return fields.map((f) => `${f} contains ${qlString(pattern)}`).join(' or ')
}

/** Search fields per RBAC collection. */
export const SEARCH_FIELDS: Record<RbacCollection, string[]> = {
    users: ['username', 'email', 'name'],
    groups: ['path', 'title'],
    roles: ['name', 'title'],
}

const str = (v: unknown) => (typeof v === 'string' && v ? v : undefined)

/** Short label for a user, group or role entity. */
export function entityLabel(collection: RbacCollection, e: Entity): string {
    const main =
        collection === 'users'
            ? str(e.username)
            : collection === 'groups'
              ? str(e.path)
              : str(e.name)
    const extra = collection === 'users' ? str(e.name) : str(e.title)
    const base = main ?? e.uuid
    return extra && extra !== base ? `${base} (${extra})` : base
}

/** Query key prefix of every membership list in the app. */
export const membersKey = (org: string, app: string) => ['members', org, app] as const

/** Load one entity by uuid or name. */
export function useEntity(org: string, app: string, collection: RbacCollection, id: string) {
    return useQuery({
        queryKey: ['entity', org, app, collection, id],
        queryFn: async () => {
            const res = await entityApi.get(org, app, collection, id)
            const e = res.entities[0]
            if (!e) throw new ApiError(404, 'entity_not_found', `No ${collection} entity "${id}"`)
            return e
        },
    })
}

/** Entities related to `ownerId` through `verb` (users/groups/roles memberships). Not paged. */
export function useMembers(
    org: string,
    app: string,
    collection: RbacCollection,
    ownerId: string,
    verb: RbacCollection,
) {
    return useQuery({
        queryKey: [...membersKey(org, app), collection, ownerId, verb],
        queryFn: async () =>
            (await entityApi.list(org, app, `${collection}/${ownerId}/${verb}`)).entities,
    })
}

/** `POST` or `DELETE /{org}/{app}/{collection}/{ownerId}/{verb}/{targetId}`. */
export function changeMember(
    org: string,
    app: string,
    collection: RbacCollection,
    ownerId: string,
    verb: RbacCollection,
    targetId: string,
    add: boolean,
) {
    return apiFetch(join(org, app, collection, ownerId, verb, targetId), {
        method: add ? 'POST' : 'DELETE',
    })
}

/** Returns a function that refetches everything that depends on membership or entity data. */
export function useInvalidateRbac(org: string, app: string) {
    const qc = useQueryClient()
    return () => {
        void qc.invalidateQueries({ queryKey: membersKey(org, app) })
        void qc.invalidateQueries({ queryKey: ['entity', org, app] })
        void qc.invalidateQueries({ queryKey: ['entities', org, app] })
        void qc.invalidateQueries({ queryKey: ['permissions', org, app] })
    }
}

/** Compute the `metadata.path` collection of an entity, for example `/items/uuid` gives `items`. */
export function collectionOf(e: Entity): string | undefined {
    const p = (e.metadata as { path?: unknown } | undefined)?.path
    return typeof p === 'string' ? p.split('/').filter(Boolean)[0] : undefined
}

/**
 * Verbs listed under `metadata.connections` (outgoing) or `metadata.connecting` (incoming).
 * Usergrid stores them as `{verb: path}`; arrays of verb names are accepted too.
 */
export function connectionVerbs(
    metadata: Entity['metadata'],
    key: 'connections' | 'connecting',
): string[] {
    const v = metadata?.[key]
    if (Array.isArray(v)) return v.filter((x): x is string => typeof x === 'string')
    if (v && typeof v === 'object') return Object.keys(v)
    return []
}
