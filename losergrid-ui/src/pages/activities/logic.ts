import type { Entity } from '@/api/types'

/** Newest first, by creation time. Needs Solr (`ql` ordering). */
export const NEWEST_FIRST_QL = 'select * order by created desc'

const str = (v: unknown): string | undefined => (typeof v === 'string' && v ? v : undefined)

/** Name to show for the activity's actor. */
export function actorName(activity: Entity): string {
    const actor = activity.actor
    if (actor && typeof actor === 'object') {
        const a = actor as Record<string, unknown>
        return str(a.displayName) ?? str(a.username) ?? str(a.uuid) ?? 'Unknown'
    }
    return 'Unknown'
}

/** Time to show: the activity's `published` (epoch ms or ISO text), else its creation time. */
export function activityTime(activity: Entity): Date | undefined {
    for (const v of [activity.published, activity.created]) {
        if (typeof v === 'number') return new Date(v)
        if (typeof v === 'string') {
            const d = new Date(v)
            if (!Number.isNaN(d.getTime())) return d
        }
    }
    return undefined
}

/** One-line text for the object of the activity (`object.displayName` or `title`). */
export function activityObject(activity: Entity): string | undefined {
    const o = activity.object
    if (o && typeof o === 'object') {
        const r = o as Record<string, unknown>
        return str(r.displayName) ?? str(r.content) ?? str(r.title)
    }
    return str(activity.title)
}

export interface ActivityDraft {
    verb: string
    content: string
    title?: string
}

/** Request body for a new activity. The server fills in `actor` and `published`. */
export function buildActivity(draft: ActivityDraft): Record<string, unknown> {
    const body: Record<string, unknown> = { verb: draft.verb.trim() || 'post' }
    if (draft.content.trim()) body.content = draft.content.trim()
    if (draft.title?.trim()) body.title = draft.title.trim()
    return body
}
