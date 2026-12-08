import { useEffect, useState } from 'react'
import { useMutation } from '@tanstack/react-query'
import { Link, useNavigate } from '@tanstack/react-router'
import { toast } from 'sonner'
import { entityApi } from '@/api/entities'
import type { Entity } from '@/api/types'
import { ErrorAlert } from '@/components/ErrorAlert'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { useCurrentApp } from '@/components/useCurrentApp'
import { isBuiltInRole, useInvalidateRbac } from './api'
import { CreateEntityDialog } from './CreateEntityDialog'
import { DetailShell } from './DetailShell'
import { EntityListPage, formatCreated } from './EntityListPage'
import { MembershipPanel } from './MembershipPanel'
import { PermissionsEditor } from './PermissionsEditor'

const columns = [
    {
        header: 'Name',
        accessorKey: 'name',
        cell: ({ row }: { row: { original: Entity } }) => (
            <span className="flex items-center gap-2 font-medium">
                {row.original.name}
                {isBuiltInRole(row.original.name) && <Badge variant="secondary">built-in</Badge>}
            </span>
        ),
    },
    { header: 'Title', accessorKey: 'title' },
    {
        header: 'Created',
        accessorKey: 'created',
        cell: ({ getValue }: { getValue: () => unknown }) => formatCreated(getValue()),
    },
]

export function RolesPage() {
    const { org, app } = useCurrentApp()
    const navigate = useNavigate()
    return (
        <EntityListPage
            collection="roles"
            title="Roles"
            noun="role"
            columns={columns}
            canDelete={(e) => !isBuiltInRole(e.name)}
            onOpen={(e) =>
                void navigate({
                    to: '/$org/$app/roles/$role',
                    params: { org, app, role: String(e.name ?? e.uuid) },
                })
            }
            createDialog={(p) => (
                <CreateEntityDialog
                    {...p}
                    collection="roles"
                    title="Create Role"
                    fields={[
                        {
                            name: 'name',
                            label: 'Name',
                            required: true,
                            hint: 'Role names are case-insensitive and cannot be renamed.',
                        },
                        { name: 'title', label: 'Title' },
                    ]}
                />
            )}
        />
    )
}

export function RoleDetailPage() {
    return (
        <DetailShell
            collection="roles"
            param="role"
            title={(e) => String(e.name ?? e.uuid)}
            description={(e) =>
                isBuiltInRole(e.name) ? (
                    <Badge variant="secondary">built-in</Badge>
                ) : (
                    (e.title as string | undefined)
                )
            }
            tabs={[
                { value: 'settings', label: 'Settings' },
                { value: 'users', label: 'Users' },
                { value: 'groups', label: 'Groups' },
            ]}
            render={(tab, role, { org, app }) =>
                tab === 'users' ? (
                    <MembershipPanel
                        org={org}
                        app={app}
                        collection="roles"
                        ownerId={role.uuid}
                        verb="users"
                        noun="user"
                        renderLabel={(m, label) => (
                            <Link
                                to="/$org/$app/users/$user"
                                params={{ org, app, user: String(m.username ?? m.uuid) }}
                                className="hover:underline"
                            >
                                {label}
                            </Link>
                        )}
                    />
                ) : tab === 'groups' ? (
                    <MembershipPanel
                        org={org}
                        app={app}
                        collection="roles"
                        ownerId={role.uuid}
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
                ) : (
                    <div className="space-y-8">
                        <TitleForm org={org} app={app} role={role} />
                        <PermissionsEditor org={org} app={app} collection="roles" id={role.uuid} />
                    </div>
                )
            }
        />
    )
}

function TitleForm({ org, app, role }: { org: string; app: string; role: Entity }) {
    const invalidate = useInvalidateRbac(org, app)
    const saved = typeof role.title === 'string' ? role.title : ''
    const [title, setTitle] = useState(saved)
    useEffect(() => setTitle(saved), [saved])
    const save = useMutation({
        mutationFn: () => entityApi.update(org, app, 'roles', role.uuid, { title }),
        onSuccess: () => {
            toast.success('Title saved')
            invalidate()
        },
    })
    return (
        <form
            className="max-w-md space-y-2"
            onSubmit={(e) => {
                e.preventDefault()
                save.mutate()
            }}
        >
            <Label htmlFor="role-title">Title</Label>
            <div className="flex gap-2">
                <Input id="role-title" value={title} onChange={(e) => setTitle(e.target.value)} />
                <Button type="submit" disabled={save.isPending || title === saved}>
                    Save
                </Button>
            </div>
            <ErrorAlert error={save.error} />
        </form>
    )
}
