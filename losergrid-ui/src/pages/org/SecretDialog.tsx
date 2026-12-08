import { CopyButton } from '@/components/CopyButton'
import { Button } from '@/components/ui/button'
import {
    Dialog,
    DialogContent,
    DialogDescription,
    DialogFooter,
    DialogHeader,
    DialogTitle,
} from '@/components/ui/dialog'
import type { NewCredentials } from './api'

/** Shows freshly generated credentials once, with copy buttons and a warning. */
export function SecretDialog({
    credentials,
    onClose,
}: {
    credentials: NewCredentials | null
    onClose: () => void
}) {
    return (
        <Dialog open={credentials !== null} onOpenChange={(o) => !o && onClose()}>
            <DialogContent>
                <DialogHeader>
                    <DialogTitle>New credentials</DialogTitle>
                    <DialogDescription>
                        The client secret will not be shown again. Copy it now and store it safely.
                    </DialogDescription>
                </DialogHeader>
                {credentials && (
                    <dl className="grid gap-3 text-sm">
                        <Field label="Client ID" value={credentials.client_id} />
                        <Field label="Client Secret" value={credentials.client_secret} />
                    </dl>
                )}
                <DialogFooter>
                    <Button onClick={onClose}>Done</Button>
                </DialogFooter>
            </DialogContent>
        </Dialog>
    )
}

function Field({ label, value }: { label: string; value: string }) {
    return (
        <div>
            <dt className="mb-1 text-muted-foreground">{label}</dt>
            <dd className="flex items-center gap-1 rounded-md border bg-muted/40 px-2 py-1">
                <code className="min-w-0 flex-1 break-all">{value}</code>
                <CopyButton value={value} label={`Copy ${label}`} />
            </dd>
        </div>
    )
}
