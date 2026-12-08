import { useEffect, useRef, useState, type KeyboardEvent } from 'react'
import { apiFetchRaw, ApiError, join } from '@/api/client'
import { PageHeader } from '@/components/PageHeader'
import { useCurrentApp } from '@/components/useCurrentApp'
import { appendHistory, loadHistory, saveHistory } from './history'
import { HELP_TEXT, parseCommand } from './parse'

type LineKind = 'prompt' | 'status' | 'body' | 'error' | 'info'

interface OutputLine {
    id: number
    kind: LineKind
    text: string
}

const LINE_CLASS: Record<LineKind, string> = {
    prompt: 'text-zinc-400',
    status: 'text-emerald-400',
    body: 'text-zinc-100',
    error: 'text-red-400',
    info: 'text-sky-300',
}

/** Pretty-print JSON; return other text unchanged. */
function formatBody(text: string): string {
    if (text === '') return '(empty response)'
    try {
        return JSON.stringify(JSON.parse(text), null, 2)
    } catch {
        return text
    }
}

export function ShellPage() {
    const { org, app } = useCurrentApp()
    const [lines, setLines] = useState<OutputLine[]>([])
    const [input, setInput] = useState('')
    const [history, setHistory] = useState<string[]>(loadHistory)
    // Index into history while walking with the arrow keys; null when not browsing.
    const [browse, setBrowse] = useState<number | null>(null)
    const [busy, setBusy] = useState(false)
    const nextId = useRef(0)
    const outputRef = useRef<HTMLDivElement>(null)

    useEffect(() => {
        const el = outputRef.current
        if (el) el.scrollTop = el.scrollHeight
    }, [lines])

    const append = (kind: LineKind, text: string) => {
        nextId.current += 1
        const line = { id: nextId.current, kind, text }
        setLines((prev) => [...prev, line])
    }

    async function runRequest(
        method: 'GET' | 'POST' | 'PUT' | 'DELETE',
        target: string,
        body?: unknown,
    ) {
        setBusy(true)
        try {
            const res = await apiFetchRaw(`${join(org, app)}${target}`, { method, body })
            const text = await res.text()
            append('status', `${res.status} ${res.statusText}`.trim())
            append('body', formatBody(text))
        } catch (e) {
            if (e instanceof ApiError) {
                const status = e.status === 0 ? 'Network error' : `${e.status}`
                append('error', `${status} ${e.code}: ${e.message}`)
            } else {
                append('error', `Error: ${e instanceof Error ? e.message : String(e)}`)
            }
        } finally {
            setBusy(false)
        }
    }

    function submit(line: string) {
        if (busy) return
        setHistory((prev) => {
            const next = appendHistory(prev, line)
            saveHistory(next)
            return next
        })
        setBrowse(null)
        setInput('')
        if (line.trim() !== '') append('prompt', `>> ${line.trim()}`)

        const result = parseCommand(line)
        if (!result.ok) {
            append('error', result.error)
            return
        }
        const cmd = result.command
        switch (cmd.type) {
            case 'noop':
                return
            case 'help':
                append('info', HELP_TEXT)
                return
            case 'clear':
                setLines([])
                return
            case 'request':
                void runRequest(cmd.method, cmd.target, cmd.body)
                return
        }
    }

    function onKeyDown(e: KeyboardEvent<HTMLInputElement>) {
        if (e.key === 'Enter') {
            e.preventDefault()
            submit(input)
        } else if (e.key === 'ArrowUp') {
            if (history.length === 0) return
            e.preventDefault()
            const next = browse === null ? history.length - 1 : Math.max(0, browse - 1)
            setBrowse(next)
            setInput(history[next])
        } else if (e.key === 'ArrowDown') {
            if (browse === null) return
            e.preventDefault()
            if (browse >= history.length - 1) {
                setBrowse(null)
                setInput('')
            } else {
                setBrowse(browse + 1)
                setInput(history[browse + 1])
            }
        }
    }

    return (
        <>
            <PageHeader
                title="Shell"
                description={`Raw REST calls against ${app || 'the app'}. Type help for commands.`}
            />
            <div className="flex flex-col gap-2">
                <div
                    ref={outputRef}
                    data-testid="shell-output"
                    className="h-[60vh] overflow-auto rounded-md bg-zinc-950 p-3 font-mono text-sm break-words whitespace-pre-wrap"
                >
                    {lines.length === 0 && (
                        <span className="text-zinc-500">Type help and press Enter.</span>
                    )}
                    {lines.map((line) => (
                        <div key={line.id} className={`mb-2 ${LINE_CLASS[line.kind]}`}>
                            {line.text}
                        </div>
                    ))}
                </div>
                <div className="flex items-center gap-2 rounded-md border bg-zinc-950 px-3 font-mono text-sm">
                    <span className="text-zinc-500" aria-hidden="true">
                        &gt;&gt;
                    </span>
                    <input
                        aria-label="Shell command"
                        className="h-9 flex-1 bg-transparent text-zinc-100 outline-none placeholder:text-zinc-600"
                        placeholder="get /users?limit=5"
                        value={input}
                        autoComplete="off"
                        spellCheck={false}
                        onChange={(e) => {
                            setInput(e.target.value)
                            setBrowse(null)
                        }}
                        onKeyDown={onKeyDown}
                    />
                </div>
            </div>
        </>
    )
}
