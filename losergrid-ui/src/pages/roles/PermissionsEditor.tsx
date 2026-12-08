import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { HelpCircleIcon, PlusIcon, Trash2Icon } from 'lucide-react'
import { toast } from 'sonner'
import { apiFetch, join } from '@/api/client'
import { entityApi } from '@/api/entities'
import { EmptyState } from '@/components/EmptyState'
import { ErrorAlert } from '@/components/ErrorAlert'
import { Button } from '@/components/ui/button'
import { Checkbox } from '@/components/ui/checkbox'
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
import { Skeleton } from '@/components/ui/skeleton'
import {
    Table,
    TableBody,
    TableCell,
    TableHead,
    TableHeader,
    TableRow,
} from '@/components/ui/table'
import { Tooltip, TooltipContent, TooltipTrigger } from '@/components/ui/tooltip'
import { toastError } from './api'
import {
    formatPermission,
    OPERATIONS,
    parseRows,
    planChange,
    planToggle,
    validatePermissionPath,
    type Operation,
    type PermissionPlan,
} from './permissions'

export interface PermissionsEditorProps {
    org: string
    app: string
    /** Permissions can be held by roles and by users. */
    collection: 'roles' | 'users'
    /** uuid or name of the role or user. */
    id: string
}

const HELP =
    '* matches one path segment (/items/* matches /items/menu, not /items/menu/x). ' +
    '** matches any number of segments (/items/** matches everything below /items). ' +
    '${user} is replaced with the signed-in user (uuid or username), so /users/${user}/** ' +
    'is the user’s own entity and everything below it.'

/** Permissions table for a role or user: one row per path, one checkbox per operation. */
export function PermissionsEditor({ org, app, collection, id }: PermissionsEditorProps) {
    const qc = useQueryClient()
    const key = ['permissions', org, app, collection, id]
    const [adding, setAdding] = useState(false)

    const perms = useQuery({
        queryKey: key,
        queryFn: async () => {
            const res = await entityApi.list(org, app, `${collection}/${id}/permissions`)
            return Array.isArray(res.data) ? (res.data as string[]) : []
        },
    })
    const current = perms.data ?? []
    const rows = parseRows(current)

    const base = join(org, app, collection, id, 'permissions')
    const apply = useMutation({
        mutationFn: async (plan: PermissionPlan) => {
            // Grant first, so a failed revoke never removes access.
            for (const permission of plan.grant) {
                await apiFetch(base, { method: 'POST', body: { permission } })
            }
            for (const permission of plan.revoke) {
                await apiFetch(base, { method: 'DELETE', query: { permission } })
            }
        },
        onSuccess: () => toast.success('Permissions updated'),
        onError: toastError,
        onSettled: () => qc.invalidateQueries({ queryKey: key }),
    })

    return (
        <section className="space-y-3">
            <div className="flex items-center justify-between gap-2">
                <div className="flex items-center gap-1.5">
                    <h2 className="text-lg font-medium">Permissions</h2>
                    <Tooltip>
                        <TooltipTrigger asChild>
                            <button
                                type="button"
                                aria-label="Permission path help"
                                className="text-muted-foreground hover:text-foreground"
                            >
                                <HelpCircleIcon className="size-4" />
                            </button>
                        </TooltipTrigger>
                        <TooltipContent>{HELP}</TooltipContent>
                    </Tooltip>
                </div>
                <Button size="sm" onClick={() => setAdding(true)}>
                    <PlusIcon /> Add Permission
                </Button>
            </div>

            <ErrorAlert error={perms.error} />

            <div className="rounded-md border bg-card">
                <Table>
                    <TableHeader>
                        <TableRow className="hover:bg-transparent">
                            <TableHead>Path</TableHead>
                            {OPERATIONS.map((op) => (
                                <TableHead key={op} className="w-20 text-center">
                                    {op.toUpperCase()}
                                </TableHead>
                            ))}
                            <TableHead className="w-12" />
                        </TableRow>
                    </TableHeader>
                    <TableBody>
                        {perms.isLoading ? (
                            <TableRow>
                                <TableCell colSpan={OPERATIONS.length + 2}>
                                    <Skeleton className="h-5 w-full" />
                                </TableCell>
                            </TableRow>
                        ) : rows.length === 0 ? (
                            <TableRow className="hover:bg-transparent">
                                <TableCell colSpan={OPERATIONS.length + 2}>
                                    <EmptyState
                                        title="No permissions"
                                        description="Nothing is allowed through this entry. Add a permission to grant access."
                                    />
                                </TableCell>
                            </TableRow>
                        ) : (
                            rows.map((row) => (
                                <TableRow key={row.path}>
                                    <TableCell className="font-mono text-xs">{row.path}</TableCell>
                                    {OPERATIONS.map((op) => (
                                        <TableCell key={op} className="text-center">
                                            <Checkbox
                                                aria-label={`${op.toUpperCase()} ${row.path}`}
                                                checked={row.operations.includes(op)}
                                                disabled={apply.isPending}
                                                onCheckedChange={(v) =>
                                                    apply.mutate(
                                                        planToggle(
                                                            current,
                                                            row.path,
                                                            op,
                                                            v === true,
                                                        ),
                                                    )
                                                }
                                            />
                                        </TableCell>
                                    ))}
                                    <TableCell>
                                        <Button
                                            variant="ghost"
                                            size="icon"
                                            className="size-8"
                                            aria-label={`Remove ${row.path}`}
                                            disabled={apply.isPending}
                                            onClick={() =>
                                                apply.mutate(planChange(current, row.path, []))
                                            }
                                        >
                                            <Trash2Icon />
                                        </Button>
                                    </TableCell>
                                </TableRow>
                            ))
                        )}
                    </TableBody>
                </Table>
            </div>

            <AddPermissionDialog
                open={adding}
                onOpenChange={setAdding}
                pending={apply.isPending}
                onAdd={(permission) =>
                    apply.mutate(
                        { grant: [permission], revoke: [] },
                        { onSuccess: () => setAdding(false) },
                    )
                }
            />
        </section>
    )
}

interface AddPermissionDialogProps {
    open: boolean
    onOpenChange: (open: boolean) => void
    pending: boolean
    onAdd: (permission: string) => void
}

function AddPermissionDialog({ open, onOpenChange, pending, onAdd }: AddPermissionDialogProps) {
    const [path, setPath] = useState('/')
    const [ops, setOps] = useState<Operation[]>(['get'])
    const [touched, setTouched] = useState(false)

    const pathError = validatePermissionPath(path)
    const opsError = ops.length === 0 ? 'Choose at least one operation' : null
    const preview = pathError || opsError ? null : formatPermission(ops, path)

    return (
        <Dialog
            open={open}
            onOpenChange={(o) => {
                onOpenChange(o)
                if (o) {
                    setPath('/')
                    setOps(['get'])
                    setTouched(false)
                }
            }}
        >
            <DialogContent>
                <form
                    className="grid gap-4"
                    onSubmit={(e) => {
                        e.preventDefault()
                        setTouched(true)
                        if (preview) onAdd(preview)
                    }}
                >
                    <DialogHeader>
                        <DialogTitle>Add Permission</DialogTitle>
                        <DialogDescription>
                            Allow operations on a path. Use * for one segment, ** for any depth and
                            {' ${user}'} for the signed-in user.
                        </DialogDescription>
                    </DialogHeader>
                    <div className="grid gap-1.5">
                        <Label htmlFor="perm-path">Path</Label>
                        <Input
                            id="perm-path"
                            value={path}
                            onChange={(e) => setPath(e.target.value)}
                            className="font-mono"
                            autoComplete="off"
                            aria-invalid={touched && !!pathError}
                        />
                        {(touched || path !== '/') && pathError && (
                            <p className="text-xs text-destructive">{pathError}</p>
                        )}
                    </div>
                    <fieldset className="grid gap-1.5">
                        <legend className="mb-1 text-sm font-medium">Operations</legend>
                        <div className="flex gap-4">
                            {OPERATIONS.map((op) => (
                                <label key={op} className="flex items-center gap-1.5 text-sm">
                                    <Checkbox
                                        checked={ops.includes(op)}
                                        onCheckedChange={(v) =>
                                            setOps((prev) =>
                                                v === true
                                                    ? [...prev, op]
                                                    : prev.filter((x) => x !== op),
                                            )
                                        }
                                    />
                                    {op.toUpperCase()}
                                </label>
                            ))}
                        </div>
                        {touched && opsError && (
                            <p className="text-xs text-destructive">{opsError}</p>
                        )}
                    </fieldset>
                    <div className="text-sm">
                        <span className="text-muted-foreground">Result: </span>
                        <code data-testid="permission-preview" className="font-mono text-xs">
                            {preview ?? '-'}
                        </code>
                    </div>
                    <DialogFooter>
                        <Button type="button" variant="outline" onClick={() => onOpenChange(false)}>
                            Cancel
                        </Button>
                        <Button type="submit" disabled={pending}>
                            Add
                        </Button>
                    </DialogFooter>
                </form>
            </DialogContent>
        </Dialog>
    )
}
