import { apiFetch, join } from './client'
import type { AdminUser, AppSummary, ManagementEnvelope } from './types'

/** `GET /management/users/me`: the signed-in admin and its organization names. */
export async function getMe(): Promise<AdminUser> {
    const res = await apiFetch<ManagementEnvelope<{ user: AdminUser }>>('/management/users/me')
    const user = res.data.user
    return { ...user, organizations: normalizeOrgs(user.organizations) }
}

// Usergrid returns organizations as an object keyed by name; accept both shapes.
function normalizeOrgs(orgs: unknown): string[] {
    if (Array.isArray(orgs))
        return orgs.map((o) => (typeof o === 'string' ? o : String((o as { name: string }).name)))
    if (orgs && typeof orgs === 'object') return Object.keys(orgs)
    return []
}

/** `GET /management/orgs/{org}/apps` */
export async function listApps(org: string): Promise<AppSummary[]> {
    const res = await apiFetch<ManagementEnvelope<{ applications?: AppSummary[] }>>(
        join('management', 'orgs', org, 'apps'),
    )
    return res.data.applications ?? []
}

/** `POST /management/orgs/{org}/apps` with `{name}` */
export async function createApp(org: string, name: string): Promise<ManagementEnvelope> {
    return apiFetch<ManagementEnvelope>(join('management', 'orgs', org, 'apps'), {
        method: 'POST',
        body: { name },
    })
}
