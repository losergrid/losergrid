/** HTTP methods the shell can send. */
export type ShellMethod = 'GET' | 'POST' | 'PUT' | 'DELETE'

/** A parsed shell line. `request.target` is relative to the app, with a percent-encoded query. */
export type ShellCommand =
    | { type: 'noop' }
    | { type: 'help' }
    | { type: 'clear' }
    | { type: 'request'; method: ShellMethod; target: string; body?: unknown }

export type ParseResult = { ok: true; command: ShellCommand } | { ok: false; error: string }

export const HELP_TEXT = [
    'Commands (paths are relative to the app, for example /users):',
    '  get <path>             GET a path, for example get /users?ql=select * where age > 3&limit=5',
    '  post <path> [json]     POST a path with an optional JSON body',
    '  put <path> <json>      PUT a path with a JSON body',
    '  delete <path>          DELETE a path',
    '  help                   Show this text',
    '  clear                  Clear the output',
    '',
    'Query values are URL-encoded for you. Up and Down walk the command history.',
].join('\n')

const METHODS: Record<string, ShellMethod> = {
    get: 'GET',
    post: 'POST',
    put: 'PUT',
    delete: 'DELETE',
}

function safeDecode(s: string): string {
    try {
        return decodeURIComponent(s)
    } catch {
        return s
    }
}

/**
 * Split a raw target such as `/users?ql=select * where age > 3&limit=5` into a path and an encoded
 * query. Values that are already percent-encoded are decoded first, so they are not encoded twice.
 */
export function buildTarget(raw: string): string {
    const q = raw.indexOf('?')
    let path = q < 0 ? raw : raw.slice(0, q)
    const queryPart = q < 0 ? '' : raw.slice(q + 1)
    if (!path.startsWith('/')) path = `/${path}`

    const pairs = queryPart
        .split('&')
        .filter((p) => p !== '')
        .map((pair) => {
            const eq = pair.indexOf('=')
            const key = eq < 0 ? pair : pair.slice(0, eq)
            const value = eq < 0 ? '' : pair.slice(eq + 1)
            return `${encodeURIComponent(safeDecode(key))}=${encodeURIComponent(safeDecode(value))}`
        })

    return pairs.length > 0 ? `${path}?${pairs.join('&')}` : path
}

/**
 * Parse one shell line. Pure: no network and no DOM.
 *
 * - `get` and `delete` take the rest of the line as the path, so it may contain spaces in a query.
 * - `post` and `put` take the path up to the first whitespace that is followed by `{` or `[`;
 *   the rest is the JSON body. Invalid JSON is an error, and nothing is sent.
 */
export function parseCommand(line: string): ParseResult {
    const input = line.trim()
    if (input === '') return { ok: true, command: { type: 'noop' } }

    const space = input.search(/\s/)
    const word = (space < 0 ? input : input.slice(0, space)).toLowerCase()
    const rest = space < 0 ? '' : input.slice(space).trim()

    if (word === 'help') return { ok: true, command: { type: 'help' } }
    if (word === 'clear') return { ok: true, command: { type: 'clear' } }

    const method = METHODS[word]
    if (!method) {
        return { ok: false, error: `Unknown command "${word}". Type help.` }
    }
    if (rest === '') {
        return { ok: false, error: `${word} needs a path, for example ${word} /users` }
    }

    if (method === 'GET' || method === 'DELETE') {
        return { ok: true, command: { type: 'request', method, target: buildTarget(rest) } }
    }

    // POST and PUT: split the path from the JSON body.
    const bodyStart = rest.search(/\s+[{[]/)
    const rawTarget = bodyStart < 0 ? rest : rest.slice(0, bodyStart)
    const bodyText = bodyStart < 0 ? undefined : rest.slice(bodyStart).trim()

    if (method === 'PUT' && bodyText === undefined) {
        return { ok: false, error: 'put needs a JSON body after the path' }
    }

    let body: unknown
    if (bodyText !== undefined) {
        try {
            body = JSON.parse(bodyText)
        } catch (e) {
            const reason = e instanceof Error ? e.message : String(e)
            return { ok: false, error: `Invalid JSON body: ${reason}` }
        }
    }

    return {
        ok: true,
        command: { type: 'request', method, target: buildTarget(rawTarget), body },
    }
}
