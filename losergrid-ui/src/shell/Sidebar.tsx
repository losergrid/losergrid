import { useEffect, useState } from 'react'
import { Link, useNavigate } from '@tanstack/react-router'
import {
    ActivityIcon,
    BuildingIcon,
    DatabaseIcon,
    GaugeIcon,
    PlusIcon,
    ShieldIcon,
    SquareTerminalIcon,
    UserIcon,
    UsersIcon,
} from 'lucide-react'
import { useApps, useMe } from '@/api/hooks'
import {
    Select,
    SelectContent,
    SelectItem,
    SelectTrigger,
    SelectValue,
} from '@/components/ui/select'
import { Button } from '@/components/ui/button'
import { useCurrentApp } from '@/components/useCurrentApp'
import { cn } from '@/lib/utils'
import { AddAppDialog } from './AddAppDialog'

const linkClass =
    'flex items-center gap-2 rounded-md px-3 py-2 text-sm text-sidebar-foreground/80 hover:bg-sidebar-accent hover:text-sidebar-foreground [&_svg]:size-4'
const activeClass = 'bg-sidebar-accent text-sidebar-foreground font-medium'

const LAST_APP_KEY = 'losergrid.lastApp.'

/** Short app name: the API lists apps as `org/app`. */
const shortName = (name: string) => (name.includes('/') ? name.split('/').pop()! : name)

const appMenu = [
    { to: '/$org/$app/overview', label: 'App Overview', icon: GaugeIcon },
    { to: '/$org/$app/users', label: 'Users', icon: UserIcon },
    { to: '/$org/$app/groups', label: 'Groups', icon: UsersIcon },
    { to: '/$org/$app/roles', label: 'Roles', icon: ShieldIcon },
    { to: '/$org/$app/data', label: 'Data', icon: DatabaseIcon },
    { to: '/$org/$app/activities', label: 'Activities', icon: ActivityIcon },
    { to: '/$org/$app/shell', label: 'Shell', icon: SquareTerminalIcon },
] as const

/** Left sidebar: org selector, app selector with Add New App, and the main menu. */
export function Sidebar({ open, onNavigate }: { open: boolean; onNavigate: () => void }) {
    const { org, app: routeApp } = useCurrentApp()
    const { data: me } = useMe()
    const { data: apps } = useApps(org)
    const appNames = (apps ?? []).map((a) => shortName(a.name))
    // Keep a current app on org-level pages, as Usergrid does: the app in the URL, else the
    // last one used in this org, else the org's first app.
    const remembered = org ? sessionStorage.getItem(LAST_APP_KEY + org) : null
    const app = routeApp || (remembered && appNames.includes(remembered) ? remembered : appNames[0])
    useEffect(() => {
        if (org && routeApp) sessionStorage.setItem(LAST_APP_KEY + org, routeApp)
    }, [org, routeApp])
    const navigate = useNavigate()
    const [adding, setAdding] = useState(false)

    return (
        <aside
            className={cn(
                'w-60 shrink-0 flex-col gap-4 overflow-y-auto bg-sidebar p-3 text-sidebar-foreground',
                open ? 'flex' : 'hidden md:flex',
            )}
        >
            <div className="flex flex-col gap-1.5">
                <span className="px-1 text-xs uppercase text-sidebar-foreground/60">
                    Organization
                </span>
                <Select
                    value={org}
                    onValueChange={(o) => navigate({ to: '/$org', params: { org: o } })}
                >
                    <SelectTrigger
                        aria-label="Organization"
                        className="border-sidebar-accent bg-sidebar-accent text-sidebar-foreground"
                    >
                        <SelectValue placeholder="Select organization" />
                    </SelectTrigger>
                    <SelectContent>
                        {(me?.accessibleOrganizations ?? []).map((o) => (
                            <SelectItem key={o} value={o}>
                                {o}
                            </SelectItem>
                        ))}
                    </SelectContent>
                </Select>
            </div>

            <div className="flex flex-col gap-1.5">
                <span className="px-1 text-xs uppercase text-sidebar-foreground/60">
                    Application
                </span>
                <Select
                    value={app}
                    onValueChange={(a) => {
                        onNavigate()
                        void navigate({ to: '/$org/$app/overview', params: { org, app: a } })
                    }}
                >
                    <SelectTrigger
                        aria-label="Application"
                        className="border-sidebar-accent bg-sidebar-accent text-sidebar-foreground"
                    >
                        <SelectValue placeholder={apps?.length ? 'Select app' : 'No apps yet'} />
                    </SelectTrigger>
                    <SelectContent>
                        {(apps ?? []).map((a) => (
                            <SelectItem key={a.uuid} value={shortName(a.name)}>
                                {shortName(a.name)}
                            </SelectItem>
                        ))}
                    </SelectContent>
                </Select>
                <Button
                    variant="ghost"
                    size="sm"
                    className="justify-start text-sidebar-foreground hover:bg-sidebar-accent hover:text-sidebar-foreground"
                    disabled={!org}
                    onClick={() => setAdding(true)}
                >
                    <PlusIcon />
                    Add New App
                </Button>
                {org && <AddAppDialog org={org} open={adding} onOpenChange={setAdding} />}
            </div>

            <nav className="flex flex-col gap-0.5" aria-label="Main">
                {org ? (
                    <Link
                        to="/$org"
                        params={{ org }}
                        activeOptions={{ exact: true }}
                        className={linkClass}
                        activeProps={{ className: activeClass }}
                        onClick={onNavigate}
                    >
                        <BuildingIcon />
                        Org Administration
                    </Link>
                ) : (
                    <span className={cn(linkClass, 'opacity-50')}>
                        <BuildingIcon />
                        Org Administration
                    </span>
                )}
                {appMenu.map(({ to, label, icon: Icon }) =>
                    org && app ? (
                        <Link
                            key={to}
                            to={to}
                            params={{ org, app }}
                            className={linkClass}
                            activeProps={{ className: activeClass }}
                            onClick={onNavigate}
                        >
                            <Icon />
                            {label}
                        </Link>
                    ) : (
                        <span
                            key={to}
                            className={cn(linkClass, 'cursor-not-allowed opacity-50')}
                            title="Select an app first"
                        >
                            <Icon />
                            {label}
                        </span>
                    ),
                )}
            </nav>
        </aside>
    )
}
