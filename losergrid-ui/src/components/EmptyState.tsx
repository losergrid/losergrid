import type { ReactNode } from 'react'
import { InboxIcon } from 'lucide-react'

export interface EmptyStateProps {
    title: ReactNode
    description?: ReactNode
    /** Optional call-to-action, for example a button. */
    action?: ReactNode
    icon?: ReactNode
}

/** Centered "nothing here" message with optional action. */
export function EmptyState({ title, description, action, icon }: EmptyStateProps) {
    return (
        <div className="flex flex-col items-center gap-2 px-4 py-10 text-center">
            <div className="text-muted-foreground">{icon ?? <InboxIcon className="size-8" />}</div>
            <p className="font-medium">{title}</p>
            {description && <p className="max-w-md text-sm text-muted-foreground">{description}</p>}
            {action && <div className="mt-2">{action}</div>}
        </div>
    )
}
