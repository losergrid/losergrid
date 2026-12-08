import { useState } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { toast } from 'sonner'
import { entityApi } from '@/api/entities'
import { ErrorAlert } from '@/components/ErrorAlert'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { Textarea } from '@/components/ui/textarea'
import { errorMessage } from '../roles/api'
import { buildActivity } from './logic'

export interface PostActivityFormProps {
    org: string
    app: string
    /** Where to post, for example `users/dave` or `groups/staff`. */
    owner: string
}

/** Small form that posts an activity to `/{owner}/activities`. */
export function PostActivityForm({ org, app, owner }: PostActivityFormProps) {
    const qc = useQueryClient()
    const [verb, setVerb] = useState('post')
    const [content, setContent] = useState('')
    const post = useMutation({
        mutationFn: () =>
            entityApi.create(org, app, `${owner}/activities`, buildActivity({ verb, content })),
        onSuccess: () => {
            toast.success('Activity posted')
            setContent('')
            return qc.invalidateQueries({ queryKey: ['activities', org, app] })
        },
    })
    return (
        <form
            className="max-w-xl space-y-2 rounded-md border bg-card p-3"
            onSubmit={(e) => {
                e.preventDefault()
                if (verb.trim()) post.mutate()
            }}
        >
            <h2 className="text-sm font-medium">Post activity</h2>
            <div className="grid grid-cols-[8rem_1fr] gap-2">
                <div className="space-y-1">
                    <Label htmlFor={`${owner}-verb`}>Verb</Label>
                    <Input
                        id={`${owner}-verb`}
                        value={verb}
                        onChange={(e) => setVerb(e.target.value)}
                    />
                </div>
                <div className="space-y-1">
                    <Label htmlFor={`${owner}-content`}>Content</Label>
                    <Textarea
                        id={`${owner}-content`}
                        value={content}
                        onChange={(e) => setContent(e.target.value)}
                    />
                </div>
            </div>
            <Button type="submit" disabled={!verb.trim() || post.isPending}>
                Post
            </Button>
            <ErrorAlert error={post.error && new Error(errorMessage(post.error))} />
        </form>
    )
}
