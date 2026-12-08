import { useState, type FormEvent } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { ErrorAlert } from '@/components/ErrorAlert'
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
import { toast } from '@/components/ui/sonner'
import { addOrgAdmin } from './api'

/** "Add New Administrator": creates an admin user and adds it to the org. */
export function AddAdminDialog({
    org,
    open,
    onOpenChange,
}: {
    org: string
    open: boolean
    onOpenChange: (o: boolean) => void
}) {
    const [form, setForm] = useState({ username: '', password: '', email: '', name: '' })
    const qc = useQueryClient()
    const set = (k: keyof typeof form) => (e: React.ChangeEvent<HTMLInputElement>) =>
        setForm((f) => ({ ...f, [k]: e.target.value }))
    const mutation = useMutation({
        mutationFn: () =>
            addOrgAdmin(org, {
                username: form.username.trim(),
                password: form.password,
                ...(form.email.trim() && { email: form.email.trim() }),
                ...(form.name.trim() && { name: form.name.trim() }),
            }),
        onSuccess: async () => {
            await qc.invalidateQueries({ queryKey: ['org-admins', org] })
            toast.success(`Administrator "${form.username.trim()}" added`)
            setForm({ username: '', password: '', email: '', name: '' })
            onOpenChange(false)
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
                        <DialogTitle>Add New Administrator</DialogTitle>
                        <DialogDescription>
                            Creates an admin account and gives it access to {org}.
                        </DialogDescription>
                    </DialogHeader>
                    <div className="flex flex-col gap-1.5">
                        <Label htmlFor="adm-username">Username</Label>
                        <Input
                            id="adm-username"
                            required
                            autoFocus
                            value={form.username}
                            onChange={set('username')}
                        />
                    </div>
                    <div className="flex flex-col gap-1.5">
                        <Label htmlFor="adm-password">Password</Label>
                        <Input
                            id="adm-password"
                            type="password"
                            required
                            autoComplete="new-password"
                            value={form.password}
                            onChange={set('password')}
                        />
                    </div>
                    <div className="flex flex-col gap-1.5">
                        <Label htmlFor="adm-email">Email (optional)</Label>
                        <Input
                            id="adm-email"
                            type="email"
                            value={form.email}
                            onChange={set('email')}
                        />
                    </div>
                    <div className="flex flex-col gap-1.5">
                        <Label htmlFor="adm-name">Name (optional)</Label>
                        <Input id="adm-name" value={form.name} onChange={set('name')} />
                    </div>
                    <ErrorAlert error={mutation.error} />
                    <DialogFooter>
                        <Button type="button" variant="outline" onClick={() => onOpenChange(false)}>
                            Cancel
                        </Button>
                        <Button
                            type="submit"
                            disabled={mutation.isPending || !form.username.trim() || !form.password}
                        >
                            Add
                        </Button>
                    </DialogFooter>
                </form>
            </DialogContent>
        </Dialog>
    )
}
