import { useEffect, useState } from 'react'
import { useMutation } from '@tanstack/react-query'
import { toast } from 'sonner'
import { entityApi } from '@/api/entities'
import type { Entity } from '@/api/types'
import { ErrorAlert } from '@/components/ErrorAlert'
import { JsonEditor, jsonError } from '@/components/JsonEditor'
import { Button } from '@/components/ui/button'
import { useInvalidateRbac, READ_ONLY_FIELDS, type RbacCollection } from './api'

/** The editable part of an entity as pretty JSON. */
export function editableJson(entity: Entity): string {
    const body = Object.fromEntries(
        Object.entries(entity).filter(([k]) => !READ_ONLY_FIELDS.includes(k)),
    )
    return JSON.stringify(body, null, 2)
}

/**
 * Build the PUT body. The API merges, so a field that was removed from the editor is sent as
 * `null` to delete it.
 */
export function buildPatch(original: Entity, edited: Record<string, unknown>) {
    const patch: Record<string, unknown> = { ...edited }
    for (const k of Object.keys(original)) {
        if (!READ_ONLY_FIELDS.includes(k) && !(k in edited)) patch[k] = null
    }
    return patch
}

export interface EntityJsonTabProps {
    org: string
    app: string
    collection: RbacCollection
    entity: Entity
}

/** JSON editor for an entity with Save (PUT). */
export function EntityJsonTab({ org, app, collection, entity }: EntityJsonTabProps) {
    const invalidate = useInvalidateRbac(org, app)
    const source = editableJson(entity)
    const [text, setText] = useState(source)
    useEffect(() => setText(source), [source])

    const error = jsonError(text)
    const parsed = error ? null : JSON.parse(text)
    const isObject = parsed !== null && typeof parsed === 'object' && !Array.isArray(parsed)

    const save = useMutation({
        mutationFn: () =>
            entityApi.update(org, app, collection, entity.uuid, buildPatch(entity, parsed)),
        onSuccess: () => {
            toast.success('Saved')
            invalidate()
        },
    })

    return (
        <div className="space-y-3">
            <JsonEditor value={text} onChange={setText} height="360px" />
            {!error && !isObject && (
                <p className="text-xs text-destructive">Must be a JSON object</p>
            )}
            <ErrorAlert error={save.error} />
            <div className="flex gap-2">
                <Button
                    disabled={!isObject || save.isPending || text === source}
                    onClick={() => save.mutate()}
                >
                    Save
                </Button>
                <Button
                    variant="outline"
                    disabled={text === source}
                    onClick={() => setText(source)}
                >
                    Reset
                </Button>
            </div>
        </div>
    )
}
