import { Link } from '@tanstack/react-router'
import { useMe } from '@/api/hooks'
import { ErrorAlert } from '@/components/ErrorAlert'
import { PageHeader } from '@/components/PageHeader'
import { Badge } from '@/components/ui/badge'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Skeleton } from '@/components/ui/skeleton'
import { ChangePasswordForm } from './ChangePasswordForm'

export function ProfilePage() {
    const me = useMe()
    const u = me.data
    return (
        <>
            <PageHeader title="Profile" description="Your admin account." />
            <div className="grid gap-4">
                <ErrorAlert error={me.error} />
                <Card>
                    <CardHeader>
                        <CardTitle>Account</CardTitle>
                    </CardHeader>
                    <CardContent>
                        {me.isPending ? (
                            <Skeleton className="h-24 w-full" />
                        ) : (
                            u && (
                                <dl className="grid grid-cols-[8rem_1fr] gap-y-2 text-sm">
                                    <dt className="text-muted-foreground">Username</dt>
                                    <dd className="flex items-center gap-2">
                                        {u.username}
                                        {u.sysadmin === true && <Badge>sysadmin</Badge>}
                                    </dd>
                                    {u.name && (
                                        <>
                                            <dt className="text-muted-foreground">Name</dt>
                                            <dd>{u.name}</dd>
                                        </>
                                    )}
                                    <dt className="text-muted-foreground">Email</dt>
                                    <dd>{u.email ?? '-'}</dd>
                                    <dt className="text-muted-foreground">Organizations</dt>
                                    <dd>
                                        {u.organizations.length === 0 ? (
                                            '-'
                                        ) : (
                                            <ul className="flex flex-wrap gap-2">
                                                {u.organizations.map((o) => (
                                                    <li key={o}>
                                                        <Link
                                                            to="/$org"
                                                            params={{ org: o }}
                                                            className="font-medium hover:underline"
                                                        >
                                                            {o}
                                                        </Link>
                                                    </li>
                                                ))}
                                            </ul>
                                        )}
                                    </dd>
                                </dl>
                            )
                        )}
                    </CardContent>
                </Card>
                {u && (
                    <Card>
                        <CardHeader>
                            <CardTitle>Change password</CardTitle>
                            <CardDescription>You need your current password.</CardDescription>
                        </CardHeader>
                        <CardContent>
                            <ChangePasswordForm username={u.username} />
                        </CardContent>
                    </Card>
                )}
            </div>
        </>
    )
}
