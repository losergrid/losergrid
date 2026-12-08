import { useState } from 'react'
import { Outlet } from '@tanstack/react-router'
import { Sidebar } from './Sidebar'
import { TopBar } from './TopBar'

/** Authenticated layout: top bar, collapsible sidebar and the main content area. */
export function AppShell() {
    const [menuOpen, setMenuOpen] = useState(false)
    return (
        <div className="flex h-screen flex-col">
            <TopBar onMenu={() => setMenuOpen((o) => !o)} />
            <div className="flex min-h-0 flex-1">
                <Sidebar open={menuOpen} onNavigate={() => setMenuOpen(false)} />
                <main className="min-w-0 flex-1 overflow-y-auto p-6">
                    <Outlet />
                </main>
            </div>
        </div>
    )
}
