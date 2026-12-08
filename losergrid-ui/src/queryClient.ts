import { QueryClient } from '@tanstack/react-query'
import { ApiError } from '@/api/errors'

/** Shared TanStack Query client. Does not retry 4xx errors. */
export const queryClient = new QueryClient({
    defaultOptions: {
        queries: {
            staleTime: 15_000,
            retry: (count, error) =>
                !(error instanceof ApiError && error.status < 500 && error.status > 0) && count < 2,
        },
    },
})
