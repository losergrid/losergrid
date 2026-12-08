import { useState } from 'react'
import { useMutation } from '@tanstack/react-query'
import { toast } from 'sonner'
import { entityApi } from '@/api/entities'
import type { Entity } from '@/api/types'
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
import { useCurrentApp } from '@/components/useCurrentApp'
import { useInvalidateRbac, type RbacCollection } from './api'

export interface FieldSpec {
    name: string
    label: string
    type?: 'text' | 'email' | 'password'
    required?: boolean
    hint?: string
}

export interface CreateEntityDialogProps {
    open: boolean
    onOpenChange: (open: boolean) => void
    collection: RbacCollection
    /** Dialog title, for example "Create User". */
    title: string
    fields: FieldSpec[]
    /** Extra validation over the trimmed values. Return a map of field name to message. */
    validate?: (values: Record<string, string>) => Record<string, string>
    /** Fields that are sent to the API; defaults to all non-empty fields except `omit`. */
    omit?: string[]
    onCreated?: (e: Entity) => void
}

/** Generic "create entity" dialog: text fields, required and custom validation, POST on submit. */
export function CreateEntityDialog({
    open,
    onOpenChange,
    collection,
    title,
    fields,
    validate,
    omit = [],
    onCreated,
}: CreateEntityDialogProps) {
    const { org, app } = useCurrentApp()
    const invalidate = useInvalidateRbac(org, app)
    const [values, setValues] = useState<Record<string, string>>({})
    const [errors, setErrors] = useState<Record<string, string>>({})

    const create = useMutation({
        mutationFn: (body: Record<string, string>) => entityApi.create(org, app, collection, body),
        onSuccess: (res) => {
            toast.success(`${title.replace(/^Create /, '')} created`)
            invalidate()
            onOpenChange(false)
            if (res.entities[0]) onCreated?.(res.entities[0])
        },
    })

    const submit = () => {
        const v = Object.fromEntries(Object.entries(values).map(([k, x]) => [k, x.trim()]))
        // Passwords keep their spaces.
        for (const f of fields) if (f.type === 'password') v[f.name] = values[f.name] ?? ''
        const errs: Record<string, string> = {}
        for (const f of fields)
            if (f.required && !v[f.name]) errs[f.name] = `${f.label} is required`
        Object.assign(errs, validate?.(v) ?? {})
        setErrors(errs)
        if (Object.keys(errs).length > 0) return
        const body = Object.fromEntries(
            Object.entries(v).filter(([k, x]) => x !== '' && !omit.includes(k)),
        )
        create.mutate(body)
    }

    return (
        <Dialog
            open={open}
            onOpenChange={(o) => {
                if (o) {
                    setValues({})
                    setErrors({})
                    create.reset()
                }
                onOpenChange(o)
            }}
        >
            <DialogContent>
                <form
                    className="grid gap-4"
                    onSubmit={(e) => {
                        e.preventDefault()
                        submit()
                    }}
                >
                    <DialogHeader>
                        <DialogTitle>{title}</DialogTitle>
                        <DialogDescription className="sr-only">{title}</DialogDescription>
                    </DialogHeader>
                    {fields.map((f) => (
                        <div key={f.name} className="grid gap-1.5">
                            <Label htmlFor={`create-${f.name}`}>
                                {f.label}
                                {f.required && ' *'}
                            </Label>
                            <Input
                                id={`create-${f.name}`}
                                type={f.type ?? 'text'}
                                autoComplete="off"
                                value={values[f.name] ?? ''}
                                onChange={(e) =>
                                    setValues((p) => ({ ...p, [f.name]: e.target.value }))
                                }
                                aria-invalid={!!errors[f.name]}
                            />
                            {f.hint && !errors[f.name] && (
                                <p className="text-xs text-muted-foreground">{f.hint}</p>
                            )}
                            {errors[f.name] && (
                                <p className="text-xs text-destructive">{errors[f.name]}</p>
                            )}
                        </div>
                    ))}
                    <ErrorAlert error={create.error} />
                    <DialogFooter>
                        <Button type="button" variant="outline" onClick={() => onOpenChange(false)}>
                            Cancel
                        </Button>
                        <Button type="submit" disabled={create.isPending}>
                            Create
                        </Button>
                    </DialogFooter>
                </form>
            </DialogContent>
        </Dialog>
    )
}
