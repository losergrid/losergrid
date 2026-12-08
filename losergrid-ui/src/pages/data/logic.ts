import type { Entity } from '@/api/types'

export type Method = 'GET' | 'POST' | 'PUT' | 'DELETE'
export const METHODS: Method[] = ['GET', 'POST', 'PUT', 'DELETE']
export const DEFAULT_LIMIT = 10

export interface QueryState {
    method: Method
    /** Path under `/{org}/{app}`, for example `/users` or `/users/fred/following`. */
    path: string
    ql?: string
    limit?: number
    cursor?: string
    /** JSON text; sent for POST and PUT only. */
    body?: string
}

export interface BuiltRequest {
    method: Method
    /** Path segments below `/{org}/{app}`. */
    segments: string[]
    query: { ql?: string; limit?: number; cursor?: string }
    body?: unknown
}

/** Normalize a path typed in the query bar into segments. */
export function pathSegments(path: string): string[] {
    return path
        .split('?')[0]
        .split('/')
        .map((s) => s.trim())
        .filter(Boolean)
}

/** Build the API request for the query bar state. Throws on an empty path or invalid JSON body. */
export function buildRequest(s: QueryState): BuiltRequest {
    const segments = pathSegments(s.path)
    if (segments.length === 0) throw new Error('Enter a path such as /users')
    const query: BuiltRequest['query'] = {}
    const ql = s.ql?.trim()
    if (ql) query.ql = ql
    if (s.method === 'GET' || s.method === 'DELETE') {
        query.limit = s.limit && s.limit > 0 ? s.limit : DEFAULT_LIMIT
        if (s.cursor) query.cursor = s.cursor
    }
    const req: BuiltRequest = { method: s.method, segments, query }
    if (s.method === 'POST' || s.method === 'PUT') {
        const text = s.body?.trim() ?? ''
        if (!text) throw new Error('A JSON body is required')
        try {
            req.body = JSON.parse(text)
        } catch (e) {
            throw new Error(`Invalid JSON body: ${(e as Error).message}`, { cause: e })
        }
    }
    return req
}

/** DELETE with a ql or a multi-entity path removes data in bulk and needs confirmation. */
export function needsDeleteConfirm(s: QueryState): boolean {
    return s.method === 'DELETE'
}

/** Path for a collection: `users` becomes `/users`; empty stays empty. */
export function collectionPath(collection?: string): string {
    return collection ? '/' + pathSegments(collection).join('/') : ''
}

/** Inverse of {@link collectionPath}: the `collection` search param for a path. */
export function pathToCollection(path: string): string | undefined {
    const segs = pathSegments(path)
    return segs.length ? segs.join('/') : undefined
}

// ---- Cursor paging --------------------------------------------------------------------------

export interface Paging {
    /** Cursors of the pages already visited, oldest first. `undefined` is the first page. */
    stack: (string | undefined)[]
    cursor?: string
}

export const firstPage: Paging = { stack: [] }

export function nextPage(p: Paging, next: string): Paging {
    return { stack: [...p.stack, p.cursor], cursor: next }
}

export function prevPage(p: Paging): Paging {
    if (p.stack.length === 0) return p
    const stack = p.stack.slice(0, -1)
    return { stack, cursor: p.stack[p.stack.length - 1] }
}

// ---- Entities -------------------------------------------------------------------------------

/** System fields the server owns; they are removed from the editor text. */
export const READ_ONLY_FIELDS = ['uuid', 'type', 'created', 'modified', 'metadata', 'file-metadata']

export function stripReadOnly(entity: Record<string, unknown>): Record<string, unknown> {
    return Object.fromEntries(Object.entries(entity).filter(([k]) => !READ_ONLY_FIELDS.includes(k)))
}

/** The first of name, username, title that is a non-empty string. */
export function displayName(e: Entity): string {
    for (const k of ['name', 'username', 'title']) {
        const v = e[k]
        if (typeof v === 'string' && v) return v
    }
    return ''
}

/** Collection of an entity, from `metadata.path` (`/users/<uuid>`), else the type plus "s". */
export function entityCollection(e: Entity): string {
    const p = e.metadata?.path
    if (typeof p === 'string') {
        const segs = pathSegments(p)
        if (segs.length >= 2) return segs.slice(0, -1).join('/')
    }
    return e.type ? `${e.type}s` : ''
}

export function formatBytes(n: number): string {
    if (!Number.isFinite(n) || n < 0) return ''
    if (n < 1024) return `${n} B`
    const units = ['KB', 'MB', 'GB', 'TB']
    let v = n
    let i = -1
    do {
        v /= 1024
        i++
    } while (v >= 1024 && i < units.length - 1)
    return `${v.toFixed(v < 10 ? 1 : 0)} ${units[i]}`
}

export function formatCount(c: { count?: number; countCapped?: boolean }): string {
    const n = c.count ?? 0
    return c.countCapped ? `${n.toLocaleString('en-US')}+` : n.toLocaleString('en-US')
}

export interface CollectionInfo {
    name: string
    title?: string
    type?: string
    count?: number
    countCapped?: boolean
}

export interface FileMetadata {
    'content-type'?: string
    'content-length'?: number
    checksum?: string
    etag?: string
    'last-modified'?: number
}

/** Friendly message for known asset upload failures. */
export function assetErrorMessage(status: number, code: string, fallback: string): string {
    if (status === 413 || code === 'asset_too_large')
        return 'The file is larger than the server allows.'
    if (code === 'assets_disabled') return 'Binary assets are not enabled on this server.'
    return fallback
}
