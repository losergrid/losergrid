import { EmptyState } from '@/components/EmptyState'
import { PageHeader } from '@/components/PageHeader'

/** Placeholder body used by pages that are not built yet. */
export function ComingSoon({ title, description }: { title: string; description?: string }) {
    return (
        <>
            <PageHeader title={title} description={description} />
            <EmptyState title="Coming soon" />
        </>
    )
}
