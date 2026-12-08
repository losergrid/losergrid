import { useSyncExternalStore } from 'react'
import { useQuery } from '@tanstack/react-query'
import { isAuthenticated, onSessionChange } from './auth'
import { getMe, listApps } from './management'

export const meQuery = { queryKey: ['me'], queryFn: getMe, staleTime: 60_000 } as const
export const appsQuery = (org: string) =>
    ({ queryKey: ['apps', org], queryFn: () => listApps(org) }) as const

/** The signed-in admin user (`GET /management/users/me`). */
export function useMe() {
    return useQuery(meQuery)
}

/** Apps of an organization. Disabled while `org` is empty. */
export function useApps(org: string) {
    return useQuery({ ...appsQuery(org), enabled: !!org })
}

/** True while the browser holds an access token. Re-renders on login and logout. */
export function useIsAuthenticated() {
    return useSyncExternalStore(onSessionChange, isAuthenticated)
}
