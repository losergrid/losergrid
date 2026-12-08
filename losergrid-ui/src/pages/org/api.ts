import { apiFetch, join } from '@/api/client'
import type { AdminUser, ManagementEnvelope } from '@/api/types'

export interface NewCredentials {
    client_id: string
    client_secret: string
}

export interface NewAdmin {
    username: string
    password: string
    email?: string
    name?: string
}

/** `GET /management/orgs/{org}/users` */
export async function listOrgAdmins(org: string): Promise<AdminUser[]> {
    const res = await apiFetch<ManagementEnvelope<{ users?: AdminUser[] }>>(
        join('management', 'orgs', org, 'users'),
    )
    return res.data.users ?? []
}

/** `POST /management/orgs/{org}/users` with `{username, password, email?, name?}` */
export function addOrgAdmin(org: string, admin: NewAdmin) {
    return apiFetch<ManagementEnvelope>(join('management', 'orgs', org, 'users'), {
        method: 'POST',
        body: admin,
    })
}

/** `DELETE /management/orgs/{org}/users/{username}` */
export function removeOrgAdmin(org: string, username: string) {
    return apiFetch<ManagementEnvelope>(join('management', 'orgs', org, 'users', username), {
        method: 'DELETE',
    })
}

/** `GET /management/orgs/{org}/credentials`: the client id only; the secret is never stored in clear. */
export async function getOrgClientId(org: string): Promise<string | null> {
    const res = await apiFetch<ManagementEnvelope<{ credentials: { client_id: string | null } }>>(
        join('management', 'orgs', org, 'credentials'),
    )
    return res.data.credentials.client_id ?? null
}

/** `POST /management/orgs/{org}/credentials`: new id and secret; the secret is returned once. */
export async function rotateOrgCredentials(org: string): Promise<NewCredentials> {
    const res = await apiFetch<ManagementEnvelope<{ credentials: NewCredentials }>>(
        join('management', 'orgs', org, 'credentials'),
        { method: 'POST' },
    )
    return res.data.credentials
}
