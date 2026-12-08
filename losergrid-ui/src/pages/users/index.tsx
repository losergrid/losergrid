import { useState } from 'react'
import { useMutation } from '@tanstack/react-query'
import { Link, useNavigate } from '@tanstack/react-router'
import { toast } from 'sonner'
import { entityApi } from '@/api/entities'
import type { Entity } from '@/api/types'
import { ErrorAlert } from '@/components/ErrorAlert'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { useCurrentApp } from '@/components/useCurrentApp'
import { OwnerActivities } from '../activities/OwnerActivities'
import { errorMessage } from '../roles/api'
import { CreateEntityDialog } from '../roles/CreateEntityDialog'
import { DetailShell } from '../roles/DetailShell'
import { EntityJsonTab } from '../roles/EntityJsonTab'
import { EntityListPage, formatCreated } from '../roles/EntityListPage'
import { MembershipPanel } from '../roles/MembershipPanel'
import { PermissionsEditor } from '../roles/PermissionsEditor'
import { GraphTab } from './GraphTab'

const columns = [
    {
        header: 'Username',
        accessorKey: 'username',
        cell: ({ getValue }: { getValue: () => unknown }) => (
            <span className="font-medium">{String(getValue() ?? '')}</span>
        ),
    },
    { header: 'Name', accessorKey: 'name' },
    { header: 'Email', accessorKey: 'email' },
    {
        header: 'Created',
        accessorKey: 'created',
        cell: ({ getValue }: { getValue: () => unknown }) => formatCreated(getValue()),
    },
]

export function UsersPage() {
    const { org, app } = useCurrentApp()
    const navigate = useNavigate()
    return (
        <EntityListPage
            collection="users"
            title="Users"
            noun="user"
            columns={columns}
            onOpen={(e: Entity) =>
                void navigate({
                    to: '/$org/$app/users/$user',
                    params: { org, app, user: String(e.username ?? e.uuid) },
                })
            }
            createDialog={(p) => (
                <CreateEntityDialog
                    {...p}
                    collection="users"
                    title="Create User"
                    omit={['confirm']}
                    fields={[
                        { name: 'username', label: 'Username', required: true },
                        { name: 'name', label: 'Name' },
                        { name: 'email', label: 'Email', type: 'email' },
                        { name: 'password', label: 'Password', type: 'password', required: true },
                        {
                            name: 'confirm',
                            label: 'Confirm password',
                            type: 'password',
                            required: true,
                        },
                    ]}
                    validate={(v): Record<string, string> =>
                        v.password && v.confirm && v.password !== v.confirm
                            ? { confirm: 'Passwords do not match' }
                            : {}
                    }
                />
            )}
        />
    )
}

export function UserDetailPage() {
    return (
        <DetailShell
            collection="users"
            param="user"
            title={(e) => String(e.username ?? e.uuid)}
            description={(e) => (e.name as string | undefined) ?? undefined}
            tabs={[
                { value: 'profile', label: 'Profile' },
                { value: 'groups', label: 'Groups' },
                { value: 'roles', label: 'Roles' },
                { value: 'graph', label: 'Graph' },
                { value: 'activities', label: 'Activities' },
            ]}
            render={(tab, user, { org, app }) => {
                switch (tab) {
                    case 'groups':
                        return (
                            <MembershipPanel
                                org={org}
                                app={app}
                                collection="users"
                                ownerId={user.uuid}
                                verb="groups"
                                noun="group"
                                renderLabel={(m, label) => (
                                    <Link
                                        to="/$org/$app/groups/$group"
                                        params={{ org, app, group: m.uuid }}
                                        className="hover:underline"
                                    >
                                        {label}
                                    </Link>
                                )}
                            />
                        )
                    case 'roles':
                        return (
                            <div className="space-y-8">
                                <section className="space-y-2">
                                    <h2 className="text-lg font-medium">Roles</h2>
                                    <MembershipPanel
                                        org={org}
                                        app={app}
                                        collection="users"
                                        ownerId={user.uuid}
                                        verb="roles"
                                        noun="role"
                                        renderLabel={(m, label) => (
                                            <Link
                                                to="/$org/$app/roles/$role"
                                                params={{
                                                    org,
                                                    app,
                                                    role: String(m.name ?? m.uuid),
                                                }}
                                                className="hover:underline"
                                            >
                                                {label}
                                            </Link>
                                        )}
                                    />
                                </section>
                                <PermissionsEditor
                                    org={org}
                                    app={app}
                                    collection="users"
                                    id={user.uuid}
                                />
                            </div>
                        )
                    case 'graph':
                        return <GraphTab org={org} app={app} user={user} />
                    case 'activities':
                        return (
                            <OwnerActivities
                                org={org}
                                app={app}
                                collection="users"
                                id={user.uuid}
                            />
                        )
                    default:
                        return (
                            <div className="space-y-8">
                                <EntityJsonTab
                                    org={org}
                                    app={app}
                                    collection="users"
                                    entity={user}
                                />
                                <PasswordForm org={org} app={app} user={user} />
                            </div>
                        )
                }
            }}
        />
    )
}

function PasswordForm({ org, app, user }: { org: string; app: string; user: Entity }) {
    const [password, setPassword] = useState('')
    const save = useMutation({
        mutationFn: () => entityApi.update(org, app, 'users', user.uuid, { password }),
        onSuccess: () => {
            toast.success('Password changed')
            setPassword('')
        },
    })
    return (
        <form
            className="max-w-md space-y-2"
            onSubmit={(e) => {
                e.preventDefault()
                if (password) save.mutate()
            }}
        >
            <Label htmlFor="user-password">Set password</Label>
            <div className="flex gap-2">
                <Input
                    id="user-password"
                    type="password"
                    autoComplete="new-password"
                    value={password}
                    onChange={(e) => setPassword(e.target.value)}
                />
                <Button type="submit" disabled={!password || save.isPending}>
                    Set password
                </Button>
            </div>
            <ErrorAlert error={save.error && new Error(errorMessage(save.error))} />
        </form>
    )
}
