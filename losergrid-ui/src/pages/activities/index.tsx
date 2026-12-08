import { PageHeader } from '@/components/PageHeader'
import { useCurrentApp } from '@/components/useCurrentApp'
import { ActivityList } from './ActivityList'
import { NEWEST_FIRST_QL } from './logic'

export { OwnerActivities } from './OwnerActivities'

/** The app's activity stream: every activity, newest first. */
export function ActivitiesPage() {
    const { org, app } = useCurrentApp()
    return (
        <>
            <PageHeader
                title="Activities"
                description="Every activity in this app, newest first."
            />
            <ActivityList
                org={org}
                app={app}
                path="activities"
                ql={NEWEST_FIRST_QL}
                emptyDescription="Post an activity from a user's Activities tab."
            />
        </>
    )
}
