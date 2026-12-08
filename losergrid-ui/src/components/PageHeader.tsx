import type { ReactNode } from 'react'

export interface PageHeaderProps {
    /** Page title (rendered as the h1). */
    title: ReactNode
    /** Optional one-line explanation under the title. */
    description?: ReactNode
    /** Optional right-aligned slot for buttons such as "Create". */
    actions?: ReactNode
}

/** Title row at the top of every page: title, optional description, and an actions slot. */
export function PageHeader({ title, description, actions }: PageHeaderProps) {
    return (
        <div className="mb-4 flex flex-wrap items-start justify-between gap-3">
            <div className="min-w-0">
                <h1 className="truncate text-2xl font-semibold tracking-tight">{title}</h1>
                {description && <p className="mt-1 text-sm text-muted-foreground">{description}</p>}
            </div>
            {actions && <div className="flex shrink-0 items-center gap-2">{actions}</div>}
        </div>
    )
}
