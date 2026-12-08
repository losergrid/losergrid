import { apiFetch, join } from '@/api/client'
import type { ManagementEnvelope } from '@/api/types'

/** `PUT /management/users/{username}/password` with `{oldpassword, newpassword}` */
export function changePassword(username: string, oldpassword: string, newpassword: string) {
    return apiFetch<ManagementEnvelope>(join('management', 'users', username, 'password'), {
        method: 'PUT',
        body: { oldpassword, newpassword },
    })
}
