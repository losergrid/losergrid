import { useState, type FormEvent } from 'react'
import { useNavigate } from '@tanstack/react-router'
import { login } from '@/api/auth'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { Card, CardContent } from '@/components/ui/card'
import { ErrorAlert } from '@/components/ErrorAlert'
import { queryClient } from '@/queryClient'

/** `/login`: admin username and password. */
export function LoginPage() {
    const navigate = useNavigate()
    const [username, setUsername] = useState('')
    const [password, setPassword] = useState('')
    const [error, setError] = useState<unknown>(null)
    const [busy, setBusy] = useState(false)

    async function submit(e: FormEvent) {
        e.preventDefault()
        setBusy(true)
        setError(null)
        try {
            await login(username, password)
            queryClient.clear()
            await navigate({ to: '/' })
        } catch (err) {
            setError(err)
        } finally {
            setBusy(false)
        }
    }

    return (
        <div className="flex min-h-screen items-center justify-center bg-background p-4">
            <Card className="w-full max-w-sm">
                <CardContent className="flex flex-col gap-5 p-6">
                    <div className="flex flex-col items-center gap-2">
                        <img
                            src={`${import.meta.env.BASE_URL}losergrid-logo.png`}
                            alt="Losergrid"
                            className="size-20"
                        />
                        <h1 className="text-xl font-semibold">Losergrid Admin Portal</h1>
                    </div>
                    <form onSubmit={submit} className="flex flex-col gap-4">
                        <div className="flex flex-col gap-1.5">
                            <Label htmlFor="username">Username</Label>
                            <Input
                                id="username"
                                autoComplete="username"
                                autoFocus
                                required
                                value={username}
                                onChange={(e) => setUsername(e.target.value)}
                            />
                        </div>
                        <div className="flex flex-col gap-1.5">
                            <Label htmlFor="password">Password</Label>
                            <Input
                                id="password"
                                type="password"
                                autoComplete="current-password"
                                required
                                value={password}
                                onChange={(e) => setPassword(e.target.value)}
                            />
                        </div>
                        <ErrorAlert error={error} />
                        <Button type="submit" disabled={busy}>
                            {busy ? 'Signing in...' : 'Log in'}
                        </Button>
                    </form>
                </CardContent>
            </Card>
        </div>
    )
}
