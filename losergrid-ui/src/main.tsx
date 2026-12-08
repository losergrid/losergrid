import { StrictMode } from 'react'
import { createRoot } from 'react-dom/client'
import { QueryClientProvider } from '@tanstack/react-query'
import { RouterProvider } from '@tanstack/react-router'
import { onLogout, restoreSession } from '@/api/auth'
import { TooltipProvider } from '@/components/ui/tooltip'
import { Toaster } from '@/components/ui/sonner'
import { queryClient } from '@/queryClient'
import { router } from '@/router'
import './index.css'

// A refresh failure or a rejected token sends the user back to the login page.
onLogout(() => {
    queryClient.clear()
    void router.navigate({ to: '/login' })
})

// Restore the session from the refresh token before the first route guard runs.
await restoreSession()

createRoot(document.getElementById('root')!).render(
    <StrictMode>
        <QueryClientProvider client={queryClient}>
            <TooltipProvider>
                <RouterProvider router={router} />
                <Toaster />
            </TooltipProvider>
        </QueryClientProvider>
    </StrictMode>,
)
