import { useState } from 'react'
import { Link } from '@tanstack/react-router'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { PlusIcon, Trash2Icon } from 'lucide-react'
import { useApps, useMe } from '@/api/hooks'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { EmptyState } from '@/components/EmptyState'
import { ErrorAlert } from '@/components/ErrorAlert'
import { PageHeader } from '@/components/PageHeader'
import { useCurrentApp } from '@/components/useCurrentApp'
import { Badge } from '@/components/ui/badge'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Skeleton } from '@/components/ui/skeleton'
import { toast } from '@/components/ui/sonner'
import { AddAppDialog } from '@/shell/AddAppDialog'
import { AddAdminDialog } from './AddAdminDialog'
import { getOrgClientId, listOrgAdmins, removeOrgAdmin, rotateOrgCredentials } from './api'
import { CredentialsCard } from './CredentialsCard'

export function OrgPage() {
    const { org } = useCurrentApp()
    return (
        <>
            <PageHeader title="Org Administration" description={`Organization ${org}`} />
            <div className="grid gap-4">
                <AppsCard org={org} />
                <AdminsCard org={org} />
                <CredentialsCard
                    title="Org credentials"
                    description="Client credentials for the organization."
                    queryKey={['org-credentials', org]}
                    fetchClientId={() => getOrgClientId(org)}
                    rotate={() => rotateOrgCredentials(org)}
                    regenerateLabel="Regenerate Org Credentials"
                />
            </div>
        </>
    )
}

function AppsCard({ org }: { org: string }) {
    const apps = useApps(org)
    const [adding, setAdding] = useState(false)
    return (
        <Card>
            <CardHeader>
                <CardTitle>Applications</CardTitle>
                <CardDescription>Apps in this organization.</CardDescription>
            </CardHeader>
            <CardContent className="grid gap-3">
                <ErrorAlert error={apps.error} />
                {apps.isPending ? (
                    <Skeleton className="h-16 w-full" />
                ) : apps.data && apps.data.length > 0 ? (
                    <ul className="divide-y rounded-md border">
                        {apps.data.map((a) => (
                            <li key={a.uuid} className="px-3 py-2 text-sm">
                                <Link
                                    to="/$org/$app/overview"
                                    params={{ org, app: a.name }}
                                    className="font-medium hover:underline"
                                >
                                    {a.name}
                                </Link>
                            </li>
                        ))}
                    </ul>
                ) : (
                    !apps.error && <EmptyState title="No applications yet" />
                )}
                <div>
                    <Button variant="outline" onClick={() => setAdding(true)}>
                        <PlusIcon /> Add New App
                    </Button>
                </div>
            </CardContent>
            <AddAppDialog org={org} open={adding} onOpenChange={setAdding} />
        </Card>
    )
}

function AdminsCard({ org }: { org: string }) {
    const qc = useQueryClient()
    const me = useMe()
    const admins = useQuery({ queryKey: ['org-admins', org], queryFn: () => listOrgAdmins(org) })
    const [adding, setAdding] = useState(false)
    const [removing, setRemoving] = useState<string | null>(null)
    const remove = useMutation({
        mutationFn: (username: string) => removeOrgAdmin(org, username),
        onSuccess: async (_d, username) => {
            await qc.invalidateQueries({ queryKey: ['org-admins', org] })
            if (username === me.data?.username) await qc.invalidateQueries({ queryKey: ['me'] })
            toast.success(`Administrator "${username}" removed`)
        },
    })
    const self = removing !== null && removing === me.data?.username

    return (
        <Card>
            <CardHeader>
                <CardTitle>Org administrators</CardTitle>
                <CardDescription>Admins who can manage this organization.</CardDescription>
            </CardHeader>
            <CardContent className="grid gap-3">
                <ErrorAlert error={admins.error ?? remove.error} />
                {admins.isPending ? (
                    <Skeleton className="h-16 w-full" />
                ) : admins.data && admins.data.length > 0 ? (
                    <ul className="divide-y rounded-md border">
                        {admins.data.map((u) => (
                            <li
                                key={u.username}
                                className="flex items-center gap-2 px-3 py-2 text-sm"
                            >
                                <span className="font-medium">{u.username}</span>
                                {u.username === me.data?.username && (
                                    <Badge variant="secondary">you</Badge>
                                )}
                                <span className="text-muted-foreground">{u.email}</span>
                                <Button
                                    variant="ghost"
                                    size="icon"
                                    className="ml-auto size-7"
                                    aria-label={`Remove ${u.username}`}
                                    onClick={() => setRemoving(u.username)}
                                >
                                    <Trash2Icon />
                                </Button>
                            </li>
                        ))}
                    </ul>
                ) : (
                    !admins.error && <EmptyState title="No administrators" />
                )}
                <div>
                    <Button variant="outline" onClick={() => setAdding(true)}>
                        <PlusIcon /> Add New Administrator
                    </Button>
                </div>
            </CardContent>
            <AddAdminDialog org={org} open={adding} onOpenChange={setAdding} />
            <ConfirmDialog
                open={removing !== null}
                onOpenChange={(o) => !o && setRemoving(null)}
                title={self ? 'Remove yourself?' : `Remove ${removing}?`}
                description={
                    self
                        ? `You are removing your own access to ${org}. You will lose access to this organization immediately.`
                        : `${removing} will lose access to ${org}.`
                }
                confirmLabel="Remove"
                onConfirm={() => {
                    if (removing) remove.mutate(removing)
                }}
            />
        </Card>
    )
}
