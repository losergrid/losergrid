import { useParams } from '@tanstack/react-router'

export interface CurrentApp {
    /** Organization name from the route (`/$org/...`). */
    org: string
    /** Application name from the route (`/$org/$app/...`); empty outside app pages. */
    app: string
    /** Build an API path: `appPath('/users')` returns `/{org}/{app}/users`. */
    appPath: (rest?: string) => string
}

/** Read the current org and app from the route params. Works on any page under `/$org`. */
export function useCurrentApp(): CurrentApp {
    const { org = '', app = '' } = useParams({ strict: false }) as { org?: string; app?: string }
    return { org, app, appPath: (rest = '') => `/${org}/${app}${rest}` }
}
