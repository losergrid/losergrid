import { AlertCircleIcon } from 'lucide-react'
import { ApiError } from '@/api/errors'
import { cn } from '@/lib/utils'

export interface ErrorAlertProps {
    /** An {@link ApiError}, any Error, or a string. Renders nothing when null or undefined. */
    error: unknown
    className?: string
}

/** Inline error box. For an ApiError it shows the message and the Usergrid error code. */
export function ErrorAlert({ error, className }: ErrorAlertProps) {
    if (!error) return null
    const message = error instanceof Error ? error.message : String(error)
    const code = error instanceof ApiError ? error.code : undefined
    return (
        <div
            role="alert"
            className={cn(
                'flex items-start gap-2 rounded-md border border-destructive/30 bg-destructive/5 p-3 text-sm text-destructive',
                className,
            )}
        >
            <AlertCircleIcon className="mt-0.5 size-4 shrink-0" />
            <div>
                <p>{message}</p>
                {code && <p className="text-xs opacity-70">{code}</p>}
            </div>
        </div>
    )
}
