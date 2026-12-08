import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { ConfirmDialog } from '@/components/ConfirmDialog'
import { CopyButton } from '@/components/CopyButton'
import { ErrorAlert } from '@/components/ErrorAlert'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Skeleton } from '@/components/ui/skeleton'
import type { NewCredentials } from './api'
import { SecretDialog } from './SecretDialog'

/**
 * Client ID of an org or app, with a "Regenerate" action. The secret is shown once in a dialog.
 */
export function CredentialsCard({
    title,
    description,
    queryKey,
    fetchClientId,
    rotate,
    regenerateLabel,
}: {
    title: string
    description: string
    queryKey: unknown[]
    fetchClientId: () => Promise<string | null>
    rotate: () => Promise<NewCredentials>
    regenerateLabel: string
}) {
    const qc = useQueryClient()
    const [confirm, setConfirm] = useState(false)
    const [fresh, setFresh] = useState<NewCredentials | null>(null)
    const idQuery = useQuery({ queryKey, queryFn: fetchClientId })
    const mutation = useMutation({
        mutationFn: rotate,
        onSuccess: async (c) => {
            setFresh(c)
            await qc.invalidateQueries({ queryKey })
        },
    })
    const clientId = idQuery.data

    return (
        <Card>
            <CardHeader>
                <CardTitle>{title}</CardTitle>
                <CardDescription>{description}</CardDescription>
            </CardHeader>
            <CardContent className="grid gap-3">
                <ErrorAlert error={idQuery.error ?? mutation.error} />
                {idQuery.isPending ? (
                    <Skeleton className="h-8 w-full" />
                ) : (
                    <div className="flex items-center gap-1 text-sm">
                        <span className="text-muted-foreground">Client ID</span>
                        {clientId ? (
                            <>
                                <code className="ml-2 break-all">{clientId}</code>
                                <CopyButton value={clientId} label="Copy Client ID" />
                            </>
                        ) : (
                            <span className="ml-2 text-muted-foreground">none yet</span>
                        )}
                    </div>
                )}
                <div>
                    <Button
                        variant="outline"
                        disabled={mutation.isPending}
                        onClick={() => setConfirm(true)}
                    >
                        {regenerateLabel}
                    </Button>
                </div>
            </CardContent>
            <ConfirmDialog
                open={confirm}
                onOpenChange={setConfirm}
                title={`${regenerateLabel}?`}
                description="The current Client ID and Secret stop working. Clients that use them must be updated."
                confirmLabel="Regenerate"
                onConfirm={() => mutation.mutate()}
            />
            <SecretDialog credentials={fresh} onClose={() => setFresh(null)} />
        </Card>
    )
}
