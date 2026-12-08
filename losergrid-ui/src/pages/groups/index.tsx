import { Link, useNavigate } from '@tanstack/react-router'
import type { Entity } from '@/api/types'
import { useCurrentApp } from '@/components/useCurrentApp'
import { OwnerActivities } from '../activities/OwnerActivities'
import { CreateEntityDialog } from '../roles/CreateEntityDialog'
import { DetailShell } from '../roles/DetailShell'
import { EntityJsonTab } from '../roles/EntityJsonTab'
import { EntityListPage, formatCreated } from '../roles/EntityListPage'
import { MembershipPanel } from '../roles/MembershipPanel'

const columns = [
    {
        header: 'Path',
        accessorKey: 'path',
        cell: ({ getValue }: { getValue: () => unknown }) => (
            <span className="font-medium">{String(getValue() ?? '')}</span>
        ),
    },
    { header: 'Title', accessorKey: 'title' },
    {
        header: 'Created',
        accessorKey: 'created',
        cell: ({ getValue }: { getValue: () => unknown }) => formatCreated(getValue()),
    },
]

/** A group path is letters, digits, and `-_.` segments separated by `/`. */
export function validateGroupPath(path: string): string | null {
    if (!path) return null
    if (!/^[A-Za-z0-9._-]+(\/[A-Za-z0-9._-]+)*$/.test(path)) {
        return 'Use letters, digits, - _ . and / between segments, with no leading or trailing /'
    }
    return null
}

export function GroupsPage() {
    const { org, app } = useCurrentApp()
    const navigate = useNavigate()
    return (
        <EntityListPage
            collection="groups"
            title="Groups"
            noun="group"
            columns={columns}
            onOpen={(e: Entity) =>
                void navigate({
                    to: '/$org/$app/groups/$group',
                    params: { org, app, group: e.uuid },
                })
            }
            createDialog={(p) => (
                <CreateEntityDialog
                    {...p}
                    collection="groups"
                    title="Create Group"
                    fields={[
                        {
                            name: 'path',
                            label: 'Path',
                            required: true,
                            hint: 'For example "staff" or "staff/europe".',
                        },
                        { name: 'title', label: 'Title' },
                    ]}
                    validate={(v): Record<string, string> => {
                        const err = validateGroupPath(v.path)
                        return err ? { path: err } : {}
                    }}
                />
            )}
        />
    )
}

export function GroupDetailPage() {
    return (
        <DetailShell
            collection="groups"
            param="group"
            title={(e) => String(e.path ?? e.uuid)}
            description={(e) => (e.title as string | undefined) ?? undefined}
            tabs={[
                { value: 'details', label: 'Details' },
                { value: 'members', label: 'Members' },
                { value: 'roles', label: 'Roles' },
                { value: 'activities', label: 'Activities' },
            ]}
            render={(tab, group, { org, app }) =>
                tab === 'members' ? (
                    <MembershipPanel
                        org={org}
                        app={app}
                        collection="groups"
                        ownerId={group.uuid}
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
                ) : tab === 'roles' ? (
                    <MembershipPanel
                        org={org}
                        app={app}
                        collection="groups"
                        ownerId={group.uuid}
                        verb="roles"
                        noun="role"
                        renderLabel={(m, label) => (
                            <Link
                                to="/$org/$app/roles/$role"
                                params={{ org, app, role: String(m.name ?? m.uuid) }}
                                className="hover:underline"
                            >
                                {label}
                            </Link>
                        )}
                    />
                ) : tab === 'activities' ? (
                    <OwnerActivities org={org} app={app} collection="groups" id={group.uuid} />
                ) : (
                    <EntityJsonTab org={org} app={app} collection="groups" entity={group} />
                )
            }
        />
    )
}
