import { Link, useNavigate } from '@tanstack/react-router'
import { LogOutIcon, MenuIcon, UserIcon } from 'lucide-react'
import { logout } from '@/api/auth'
import { useMe } from '@/api/hooks'
import { Button } from '@/components/ui/button'
import { useCurrentApp } from '@/components/useCurrentApp'
import { queryClient } from '@/queryClient'

/** Top bar: logo, signed-in admin, profile link and logout. */
export function TopBar({ onMenu }: { onMenu: () => void }) {
    const { data: me } = useMe()
    const { org } = useCurrentApp()
    const navigate = useNavigate()
    const profileOrg = org || me?.accessibleOrganizations[0]

    async function doLogout() {
        await logout()
        queryClient.clear()
        await navigate({ to: '/login' })
    }

    return (
        <header className="flex h-14 shrink-0 items-center gap-3 border-b bg-card px-4">
            <Button
                variant="ghost"
                size="icon"
                className="md:hidden"
                aria-label="Toggle menu"
                onClick={onMenu}
            >
                <MenuIcon />
            </Button>
            <Link to="/" className="flex items-center gap-2 font-semibold">
                <img
                    src={`${import.meta.env.BASE_URL}losergrid-logo.png`}
                    alt=""
                    className="size-8"
                />
                <span>Losergrid</span>
            </Link>
            <div className="ml-auto flex items-center gap-1">
                {profileOrg && (
                    <Button asChild variant="ghost" size="sm">
                        <Link to="/$org/profile" params={{ org: profileOrg }}>
                            <UserIcon />
                            <span data-testid="admin-username">{me?.username ?? '...'}</span>
                        </Link>
                    </Button>
                )}
                <Button variant="ghost" size="sm" onClick={doLogout}>
                    <LogOutIcon />
                    Log out
                </Button>
            </div>
        </header>
    )
}
