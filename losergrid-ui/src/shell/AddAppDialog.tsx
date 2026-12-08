import { useState, type FormEvent } from 'react'
import { useNavigate } from '@tanstack/react-router'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { createApp } from '@/api/management'
import { Button } from '@/components/ui/button'
import {
    Dialog,
    DialogContent,
    DialogDescription,
    DialogFooter,
    DialogHeader,
    DialogTitle,
} from '@/components/ui/dialog'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { ErrorAlert } from '@/components/ErrorAlert'
import { toast } from '@/components/ui/sonner'

/** "Add New App" modal: creates an app in `org`, then opens its overview. */
export function AddAppDialog({
    org,
    open,
    onOpenChange,
}: {
    org: string
    open: boolean
    onOpenChange: (o: boolean) => void
}) {
    const [name, setName] = useState('')
    const qc = useQueryClient()
    const navigate = useNavigate()
    const mutation = useMutation({
        mutationFn: () => createApp(org, name.trim()),
        onSuccess: async () => {
            await qc.invalidateQueries({ queryKey: ['apps', org] })
            toast.success(`App "${name.trim()}" created`)
            onOpenChange(false)
            const app = name.trim()
            setName('')
            await navigate({ to: '/$org/$app/overview', params: { org, app } })
        },
    })

    function submit(e: FormEvent) {
        e.preventDefault()
        mutation.mutate()
    }

    return (
        <Dialog
            open={open}
            onOpenChange={(o) => {
                if (!o) mutation.reset()
                onOpenChange(o)
            }}
        >
            <DialogContent>
                <form onSubmit={submit} className="grid gap-4">
                    <DialogHeader>
                        <DialogTitle>Add New App</DialogTitle>
                        <DialogDescription>
                            The name may use letters, numbers, dashes and underscores. It is part of
                            every API path.
                        </DialogDescription>
                    </DialogHeader>
                    <div className="flex flex-col gap-1.5">
                        <Label htmlFor="app-name">App name</Label>
                        <Input
                            id="app-name"
                            required
                            autoFocus
                            value={name}
                            onChange={(e) => setName(e.target.value)}
                        />
                    </div>
                    <ErrorAlert error={mutation.error} />
                    <DialogFooter>
                        <Button type="button" variant="outline" onClick={() => onOpenChange(false)}>
                            Cancel
                        </Button>
                        <Button type="submit" disabled={mutation.isPending || !name.trim()}>
                            Create
                        </Button>
                    </DialogFooter>
                </form>
            </DialogContent>
        </Dialog>
    )
}
