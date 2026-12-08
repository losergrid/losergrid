import { useNavigate } from '@tanstack/react-router'
import type { ReactNode } from 'react'
import { cn } from '@/lib/utils'

export interface PageTab {
    /** Value stored in the `?tab=` search param. */
    value: string
    label: ReactNode
}

export interface PageTabsProps {
    tabs: PageTab[]
    /** The active tab value. */
    value: string
    /** Called when a tab is chosen. Use {@link useTabNavigate} to store it in `?tab=`. */
    onChange: (value: string) => void
    className?: string
}

/** Secondary tab bar for sub-pages (for example the user Profile / Groups / Roles tabs). */
export function PageTabs({ tabs, value, onChange, className }: PageTabsProps) {
    return (
        <div role="tablist" className={cn('mb-4 flex gap-1 overflow-x-auto border-b', className)}>
            {tabs.map((t) => (
                <button
                    key={t.value}
                    role="tab"
                    type="button"
                    aria-selected={t.value === value}
                    onClick={() => onChange(t.value)}
                    className={cn(
                        '-mb-px border-b-2 px-3 py-2 text-sm font-medium whitespace-nowrap outline-none focus-visible:ring-2 focus-visible:ring-ring',
                        t.value === value
                            ? 'border-primary text-primary'
                            : 'border-transparent text-muted-foreground hover:text-foreground',
                    )}
                >
                    {t.label}
                </button>
            ))}
        </div>
    )
}

/**
 * Returns a function that sets the `?tab=` search param on the current route, keeping other search
 * params. Pair it with the route's `tab` search value: `onChange={useTabNavigate()}`.
 */
export function useTabNavigate() {
    const navigate = useNavigate()
    return (tab: string) =>
        navigate({
            to: '.',
            search: ((prev: Record<string, unknown>) => ({ ...prev, tab })) as never,
        })
}
