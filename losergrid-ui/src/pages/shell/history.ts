/** sessionStorage key for the shell command history. */
export const HISTORY_KEY = 'losergrid.shell.history'

/** Number of commands kept in history and in sessionStorage. */
export const HISTORY_LIMIT = 50

/** Load saved commands. Returns an empty list if storage is missing or corrupt. */
export function loadHistory(): string[] {
    try {
        const raw = sessionStorage.getItem(HISTORY_KEY)
        if (!raw) return []
        const parsed: unknown = JSON.parse(raw)
        if (!Array.isArray(parsed)) return []
        return parsed.filter((c): c is string => typeof c === 'string').slice(-HISTORY_LIMIT)
    } catch {
        return []
    }
}

/** Save the last {@link HISTORY_LIMIT} commands. Storage errors are ignored. */
export function saveHistory(commands: string[]): void {
    try {
        sessionStorage.setItem(HISTORY_KEY, JSON.stringify(commands.slice(-HISTORY_LIMIT)))
    } catch {
        // Storage can be full or disabled; the in-memory history still works.
    }
}

/** Append a command, skipping blanks and immediate repeats, and keep the last {@link HISTORY_LIMIT}. */
export function appendHistory(commands: string[], command: string): string[] {
    const trimmed = command.trim()
    if (trimmed === '' || commands[commands.length - 1] === trimmed) return commands
    return [...commands, trimmed].slice(-HISTORY_LIMIT)
}
