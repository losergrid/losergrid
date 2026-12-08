import { useState } from 'react'
import { Link } from '@tanstack/react-router'
import { useMutation, useQuery } from '@tanstack/react-query'
import { RefreshCwIcon } from 'lucide-react'
import { useApps } from '@/api/hooks'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { CopyButton } from '@/components/CopyButton'
import { EmptyState } from '@/components/EmptyState'
import { ErrorAlert } from '@/components/ErrorAlert'
import { PageHeader } from '@/components/PageHeader'
import { useCurrentApp } from '@/components/useCurrentApp'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Skeleton } from '@/components/ui/skeleton'
import {
    Table,
    TableBody,
    TableCell,
    TableHead,
    TableHeader,
    TableRow,
} from '@/components/ui/table'
import { CredentialsCard } from '@/pages/org/CredentialsCard'
import { getAppClientId, getCollections, reindexApp, rotateAppCredentials } from './api'

export function AppOverviewPage() {
    const { org, app } = useCurrentApp()
    return (
        <>
            <PageHeader title="App Overview" description={`${org} / ${app}`} />
            <div className="grid gap-4">
                <CollectionsCard org={org} app={app} />
                <CredentialsCard
                    title="App credentials"
                    description="Client credentials for this application."
                    queryKey={['app-credentials', org, app]}
                    fetchClientId={() => getAppClientId(org, app)}
                    rotate={() => rotateAppCredentials(org, app)}
                    regenerateLabel="Regenerate App Credentials"
                />
                <ReindexCard org={org} app={app} />
                <GetStartedCard org={org} app={app} />
            </div>
        </>
    )
}

function CollectionsCard({ org, app }: { org: string; app: string }) {
    const q = useQuery({
        queryKey: ['app-collections', org, app],
        queryFn: () => getCollections(org, app),
    })
    return (
        <Card>
            <CardHeader>
                <CardTitle>Collections</CardTitle>
                <CardDescription>Entity counts stop at 10,000 per collection.</CardDescription>
            </CardHeader>
            <CardContent className="grid gap-3">
                <ErrorAlert error={q.error} />
                {q.isPending ? (
                    <Skeleton className="h-20 w-full" />
                ) : q.data && q.data.length > 0 ? (
                    <Table>
                        <TableHeader>
                            <TableRow>
                                <TableHead>Name</TableHead>
                                <TableHead>Type</TableHead>
                                <TableHead className="text-right">Count</TableHead>
                            </TableRow>
                        </TableHeader>
                        <TableBody>
                            {q.data.map((c) => (
                                <TableRow key={c.name}>
                                    <TableCell>
                                        <Link
                                            to="/$org/$app/data"
                                            params={{ org, app }}
                                            search={{ collection: c.name }}
                                            className="font-medium hover:underline"
                                        >
                                            {c.name}
                                        </Link>
                                    </TableCell>
                                    <TableCell>{c.type}</TableCell>
                                    <TableCell className="text-right tabular-nums">
                                        {c.countCapped ? '10,000+' : c.count.toLocaleString()}
                                    </TableCell>
                                </TableRow>
                            ))}
                        </TableBody>
                    </Table>
                ) : (
                    !q.error && (
                        <EmptyState
                            title="No collections yet"
                            description="Create an entity to add one."
                        />
                    )
                )}
            </CardContent>
        </Card>
    )
}

function ReindexCard({ org, app }: { org: string; app: string }) {
    const apps = useApps(org)
    const appId = apps.data?.find((a) => a.name === app)?.uuid
    const [confirm, setConfirm] = useState(false)
    const mutation = useMutation({ mutationFn: () => reindexApp(appId!) })
    const r = mutation.data
    return (
        <Card>
            <CardHeader>
                <CardTitle>Re-index</CardTitle>
                <CardDescription>
                    Rebuild the search index for every collection of this app.
                </CardDescription>
            </CardHeader>
            <CardContent className="grid gap-3">
                <ErrorAlert error={apps.error ?? mutation.error} />
                <div>
                    <Button
                        variant="outline"
                        disabled={!appId || mutation.isPending}
                        onClick={() => setConfirm(true)}
                    >
                        <RefreshCwIcon /> {mutation.isPending ? 'Re-indexing...' : 'Re-index'}
                    </Button>
                </div>
                {r && (
                    <p className="text-sm" role="status">
                        Indexed {r.indexed.toLocaleString()} entities in {r.collections} collections
                        ({r.durationMs} ms).
                    </p>
                )}
            </CardContent>
            <ConfirmDialog
                open={confirm}
                onOpenChange={setConfirm}
                title="Re-index this app?"
                description="This reads every entity and rewrites the search index. It can take a while on large apps."
                confirmLabel="Re-index"
                destructive={false}
                onConfirm={() => mutation.mutate()}
            />
        </Card>
    )
}

export function snippets(origin: string, org: string, app: string) {
    const base = `${origin}/${org}/${app}`
    return [
        {
            title: 'Get an app user token',
            code: `curl -s ${base}/token \\\n  -H 'Content-Type: application/json' \\\n  -d '{"grant_type":"password","username":"USERNAME","password":"PASSWORD"}'`,
        },
        {
            title: 'Create an entity',
            code: `curl -s ${base}/books \\\n  -H "Authorization: Bearer $TOKEN" \\\n  -H 'Content-Type: application/json' \\\n  -d '{"name":"dune","author":"Frank Herbert"}'`,
        },
        {
            title: 'Query entities',
            code: `curl -s -G ${base}/books \\\n  -H "Authorization: Bearer $TOKEN" \\\n  --data-urlencode "ql=select * where author = 'Frank Herbert'"`,
        },
    ]
}

function GetStartedCard({ org, app }: { org: string; app: string }) {
    return (
        <Card>
            <CardHeader>
                <CardTitle>Get started</CardTitle>
                <CardDescription>curl examples for this server and app.</CardDescription>
            </CardHeader>
            <CardContent className="grid gap-4">
                {snippets(window.location.origin, org, app).map((s) => (
                    <div key={s.title}>
                        <div className="mb-1 flex items-center justify-between text-sm font-medium">
                            {s.title}
                            <CopyButton value={s.code} label={`Copy: ${s.title}`} />
                        </div>
                        <pre className="overflow-x-auto rounded-md border bg-muted/40 p-3 text-xs">
                            {s.code}
                        </pre>
                    </div>
                ))}
            </CardContent>
        </Card>
    )
}
