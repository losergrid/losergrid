/** Usergrid entity: system fields plus arbitrary properties. */
export interface Entity {
    uuid: string
    type: string
    created?: number
    modified?: number
    name?: string
    username?: string
    metadata?: Record<string, unknown>
    [property: string]: unknown
}

/** Data-plane response envelope (`/{org}/{app}/...`). */
export interface UsergridEnvelope<E = Entity> {
    action?: string
    application?: string
    path?: string
    uri?: string
    entities: E[]
    cursor?: string
    count?: number
    data?: unknown
    params?: Record<string, string[]>
    timestamp?: number
    duration?: number
}

/** Management response envelope (`/management/...`). */
export interface ManagementEnvelope<D = unknown> {
    action: string
    status: string
    data: D
    timestamp?: number
    duration?: number
}

export interface Organization {
    uuid?: string
    name: string
    created?: number
}

export interface AppSummary {
    uuid: string
    name: string
    orgName?: string
    created?: number
}

export interface AdminUser {
    uuid?: string
    username: string
    email?: string
    name?: string
    /** Names of the organizations this admin belongs to. */
    organizations: string[]
    /** Organizations the portal offers: all of them for a system admin, else `organizations`. */
    accessibleOrganizations: string[]
    sysadmin?: boolean
    [property: string]: unknown
}

/** OAuth 2.0 token response from `POST /management/token`. */
export interface TokenResponse {
    access_token: string
    token_type?: string
    expires_in?: number
    refresh_token?: string
}
