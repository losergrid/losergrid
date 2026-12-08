/**
 * Pure helpers for LoserGrid permission strings: `get,put:/users/${user}/**`.
 * Grammar (see `Permission.java`): `operations:path[,path...]`, operations are get, post, put,
 * delete or `*`; paths start with `/`, may hold `*`, `**` and `${name}` variables; the server
 * lower-cases the string and lists operations in the order get, post, put, delete.
 */

export const OPERATIONS = ['get', 'post', 'put', 'delete'] as const
export type Operation = (typeof OPERATIONS)[number]

/** One table row: a path and the operations granted on it (union over all permission strings). */
export interface PermissionRow {
    path: string
    operations: Operation[]
}

/** The grants and revocations needed to move from the current permissions to a new state. */
export interface PermissionPlan {
    grant: string[]
    revoke: string[]
}

const VARIABLE = /\$\{[a-z][a-z0-9_]*\}/g

const ordered = (ops: Iterable<Operation>): Operation[] => {
    const set = new Set(ops)
    return OPERATIONS.filter((o) => set.has(o))
}

/** Parse `ops:path[,path]`. Returns null when malformed. */
export function parsePermission(text: string): { operations: Operation[]; paths: string[] } | null {
    const t = text.trim().toLowerCase()
    const colon = t.indexOf(':')
    if (colon <= 0 || colon === t.length - 1) return null
    const ops = new Set<Operation>()
    for (const raw of t.slice(0, colon).split(',')) {
        const o = raw.trim()
        if (o === '*') OPERATIONS.forEach((x) => ops.add(x))
        else if ((OPERATIONS as readonly string[]).includes(o)) ops.add(o as Operation)
        else return null
    }
    const paths = t
        .slice(colon + 1)
        .split(',')
        .map((p) => p.trim())
        .filter(Boolean)
    if (paths.length === 0) return null
    return { operations: ordered(ops), paths }
}

/** Build the permission string the server stores: operations in canonical order. */
export function formatPermission(ops: Iterable<Operation>, paths: string | string[]): string {
    const list = Array.isArray(paths) ? paths : [paths]
    return `${ordered(ops).join(',')}:${list.join(',')}`
}

/** One row per path. Malformed strings are skipped. A path in several strings gets the union. */
export function parseRows(permissions: string[]): PermissionRow[] {
    const byPath = new Map<string, Set<Operation>>()
    for (const text of permissions) {
        const p = parsePermission(text)
        if (!p) continue
        for (const path of p.paths) {
            const set = byPath.get(path) ?? new Set<Operation>()
            p.operations.forEach((o) => set.add(o))
            byPath.set(path, set)
        }
    }
    return [...byPath].map(([path, ops]) => ({ path, operations: ordered(ops) }))
}

/** Returns an error message, or null when `path` is acceptable. */
export function validatePermissionPath(path: string): string | null {
    if (!path.startsWith('/')) return 'The path must start with /'
    if (path.includes('..')) return 'The path must not contain ..'
    if (path.includes(',')) return 'Enter one path at a time (no commas)'
    if (/\s/.test(path)) return 'The path must not contain spaces'
    if (path.replace(VARIABLE, '').includes('$')) {
        return 'Variables look like ${user}: lower-case letters, digits and _'
    }
    return null
}

/**
 * Plan the change that makes `path` grant exactly `next` operations. Every stored string that
 * mentions the path is revoked; strings that also cover other paths are re-granted for those
 * paths, and the new operations are granted on the path alone. Grants run before revocations so a
 * failure never leaves a path with less access than before.
 */
export function planChange(current: string[], path: string, next: Operation[]): PermissionPlan {
    const grant = new Set<string>()
    const revoke = new Set<string>()
    for (const text of current) {
        const p = parsePermission(text)
        if (!p || !p.paths.includes(path)) continue
        revoke.add(text)
        const others = p.paths.filter((x) => x !== path)
        if (others.length > 0) grant.add(formatPermission(p.operations, others))
    }
    if (next.length > 0) grant.add(formatPermission(next, [path]))
    for (const g of [...grant]) {
        if (revoke.has(g)) {
            grant.delete(g)
            revoke.delete(g)
        }
    }
    return { grant: [...grant], revoke: [...revoke] }
}

/** Plan toggling one operation on one path. */
export function planToggle(
    current: string[],
    path: string,
    op: Operation,
    checked: boolean,
): PermissionPlan {
    const row = parseRows(current).find((r) => r.path === path)
    const ops = new Set(row?.operations ?? [])
    if (checked) ops.add(op)
    else ops.delete(op)
    return planChange(current, path, ordered(ops))
}
