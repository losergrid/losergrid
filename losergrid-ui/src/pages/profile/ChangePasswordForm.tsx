import { useState, type FormEvent } from 'react'
import { useMutation } from '@tanstack/react-query'
import { ErrorAlert } from '@/components/ErrorAlert'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { toast } from '@/components/ui/sonner'
import { changePassword } from './api'

export function ChangePasswordForm({ username }: { username: string }) {
    const [oldPw, setOldPw] = useState('')
    const [newPw, setNewPw] = useState('')
    const [confirm, setConfirm] = useState('')
    const mismatch = confirm !== '' && newPw !== confirm
    const mutation = useMutation({
        mutationFn: () => changePassword(username, oldPw, newPw),
        onSuccess: () => {
            toast.success('Password changed')
            setOldPw('')
            setNewPw('')
            setConfirm('')
        },
    })

    function submit(e: FormEvent) {
        e.preventDefault()
        if (newPw !== confirm) return
        mutation.mutate()
    }

    return (
        <form onSubmit={submit} className="grid max-w-sm gap-3">
            <div className="flex flex-col gap-1.5">
                <Label htmlFor="pw-old">Current password</Label>
                <Input
                    id="pw-old"
                    type="password"
                    autoComplete="current-password"
                    required
                    value={oldPw}
                    onChange={(e) => setOldPw(e.target.value)}
                />
            </div>
            <div className="flex flex-col gap-1.5">
                <Label htmlFor="pw-new">New password</Label>
                <Input
                    id="pw-new"
                    type="password"
                    autoComplete="new-password"
                    required
                    value={newPw}
                    onChange={(e) => setNewPw(e.target.value)}
                />
            </div>
            <div className="flex flex-col gap-1.5">
                <Label htmlFor="pw-confirm">Confirm new password</Label>
                <Input
                    id="pw-confirm"
                    type="password"
                    autoComplete="new-password"
                    required
                    aria-invalid={mismatch}
                    value={confirm}
                    onChange={(e) => setConfirm(e.target.value)}
                />
                {mismatch && <p className="text-xs text-destructive">Passwords do not match.</p>}
            </div>
            <ErrorAlert error={mutation.error} />
            <div>
                <Button
                    type="submit"
                    disabled={mutation.isPending || mismatch || !oldPw || !newPw || !confirm}
                >
                    Change password
                </Button>
            </div>
        </form>
    )
}
