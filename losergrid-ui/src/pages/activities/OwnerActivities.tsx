import { useState } from 'react'
import { cn } from '@/lib/utils'
import { ActivityList } from './ActivityList'
import { PostActivityForm } from './PostActivityForm'

export interface OwnerActivitiesProps {
    org: string
    app: string
    /** `users` or `groups`. */
    collection: 'users' | 'groups'
    /** The user or group uuid. */
    id: string
}

/** Activities tab for a user or group: own activities, a Feed sub-view, and a post form. */
export function OwnerActivities({ org, app, collection, id }: OwnerActivitiesProps) {
    const [view, setView] = useState<'activities' | 'feed'>('activities')
    const owner = `${collection}/${id}`
    return (
        <div className="space-y-4">
            <PostActivityForm org={org} app={app} owner={owner} />
            <div role="tablist" className="flex gap-1 border-b">
                {(['activities', 'feed'] as const).map((v) => (
                    <button
                        key={v}
                        role="tab"
                        type="button"
                        aria-selected={view === v}
                        onClick={() => setView(v)}
                        className={cn(
                            '-mb-px border-b-2 px-3 py-1.5 text-sm',
                            view === v
                                ? 'border-primary font-medium'
                                : 'border-transparent text-muted-foreground hover:text-foreground',
                        )}
                    >
                        {v === 'feed' ? 'Feed' : 'Activities'}
                    </button>
                ))}
            </div>
            <ActivityList
                key={view}
                org={org}
                app={app}
                path={`${owner}/${view}`}
                emptyTitle={view === 'feed' ? 'The feed is empty' : 'No activities yet'}
                emptyDescription={
                    view === 'feed'
                        ? collection === 'users'
                            ? 'The feed shows this user’s activities and those of the users they follow and the groups they belong to.'
                            : 'The feed shows the activities posted to this group.'
                        : undefined
                }
            />
        </div>
    )
}
