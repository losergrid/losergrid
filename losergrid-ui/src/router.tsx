import {
    createRootRoute,
    createRoute,
    createRouter,
    Outlet,
    redirect,
} from '@tanstack/react-router'
import { isAuthenticated } from '@/api/auth'
import { meQuery } from '@/api/hooks'
import { queryClient } from '@/queryClient'
import { AppShell } from '@/shell/AppShell'
import { LoginPage } from '@/shell/LoginPage'
import { ActivitiesPage } from '@/pages/activities'
import { AppOverviewPage } from '@/pages/app-overview'
import { DataPage, EntityPage } from '@/pages/data'
import { GroupDetailPage, GroupsPage } from '@/pages/groups'
import { OrgPage } from '@/pages/org'
import { ProfilePage } from '@/pages/profile'
import { RoleDetailPage, RolesPage } from '@/pages/roles'
import { ShellPage } from '@/pages/shell'
import { UserDetailPage, UsersPage } from '@/pages/users'

/** Search params of the tabbed detail pages: `?tab=`. */
export interface TabSearch {
    tab?: string
}

/** Search params of `/$org/$app/data`. */
export interface DataSearch {
    collection?: string
    ql?: string
    limit?: number
    cursor?: string
}

const str = (v: unknown) => (typeof v === 'string' && v !== '' ? v : undefined)
const tabSearch = (s: Record<string, unknown>): TabSearch => ({ tab: str(s.tab) })

const rootRoute = createRootRoute({ component: Outlet })

const loginRoute = createRoute({
    getParentRoute: () => rootRoute,
    path: '/login',
    component: LoginPage,
    beforeLoad: () => {
        if (isAuthenticated()) throw redirect({ to: '/' })
    },
})

// Pathless layout route: everything below requires a session.
const authRoute = createRoute({
    getParentRoute: () => rootRoute,
    id: '_auth',
    component: AppShell,
    beforeLoad: () => {
        if (!isAuthenticated()) throw redirect({ to: '/login' })
    },
})

const indexRoute = createRoute({
    getParentRoute: () => authRoute,
    path: '/',
    beforeLoad: async () => {
        const me = await queryClient.ensureQueryData(meQuery)
        const org = me.accessibleOrganizations[0]
        if (org) throw redirect({ to: '/$org', params: { org } })
    },
    component: () => (
        <p className="text-muted-foreground">
            No organizations yet. A system admin can create one with
            <code className="mx-1">POST /management/organizations</code>; any other admin must be
            added to one.
        </p>
    ),
})

const child = <P extends string, S extends object = object>(
    path: P,
    component: () => React.JSX.Element,
    validateSearch?: (s: Record<string, unknown>) => S,
) =>
    createRoute({
        getParentRoute: () => authRoute,
        path,
        component,
        validateSearch: validateSearch ?? ((): S => ({}) as S),
    })

const orgRoute = child('/$org', OrgPage)
const profileRoute = child('/$org/profile', ProfilePage)
const overviewRoute = child('/$org/$app/overview', AppOverviewPage)
const usersRoute = child('/$org/$app/users', UsersPage)
const userRoute = child('/$org/$app/users/$user', UserDetailPage, tabSearch)
const groupsRoute = child('/$org/$app/groups', GroupsPage)
const groupRoute = child('/$org/$app/groups/$group', GroupDetailPage, tabSearch)
const rolesRoute = child('/$org/$app/roles', RolesPage)
const roleRoute = child('/$org/$app/roles/$role', RoleDetailPage, tabSearch)
const dataRoute = child('/$org/$app/data', DataPage, (s): DataSearch => {
    const limit = Number(s.limit)
    return {
        collection: str(s.collection),
        ql: str(s.ql),
        limit: Number.isInteger(limit) && limit > 0 ? limit : undefined,
        cursor: str(s.cursor),
    }
})
const entityRoute = child('/$org/$app/data/$collection/$entity', EntityPage)
const activitiesRoute = child('/$org/$app/activities', ActivitiesPage)
const shellRoute = child('/$org/$app/shell', ShellPage)

const routeTree = rootRoute.addChildren([
    loginRoute,
    authRoute.addChildren([
        indexRoute,
        orgRoute,
        profileRoute,
        overviewRoute,
        usersRoute,
        userRoute,
        groupsRoute,
        groupRoute,
        rolesRoute,
        roleRoute,
        dataRoute,
        entityRoute,
        activitiesRoute,
        shellRoute,
    ]),
])

export const router = createRouter({
    routeTree,
    basepath: import.meta.env.BASE_URL.replace(/\/$/, ''),
    defaultPreload: 'intent',
})

declare module '@tanstack/react-router' {
    interface Register {
        router: typeof router
    }
}
