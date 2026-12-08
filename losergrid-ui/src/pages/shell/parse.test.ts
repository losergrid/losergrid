import { describe, expect, it } from 'vitest'
import { buildTarget, HELP_TEXT, parseCommand } from './parse'

describe('parseCommand', () => {
    it('parses get with a plain path', () => {
        expect(parseCommand('get /users')).toEqual({
            ok: true,
            command: { type: 'request', method: 'GET', target: '/users' },
        })
    })

    it('parses delete', () => {
        expect(parseCommand('delete /users/bob')).toEqual({
            ok: true,
            command: { type: 'request', method: 'DELETE', target: '/users/bob' },
        })
    })

    it('treats method names case-insensitively', () => {
        const result = parseCommand('GeT /users')
        expect(result).toEqual({
            ok: true,
            command: { type: 'request', method: 'GET', target: '/users' },
        })
        expect(parseCommand('Help')).toEqual({ ok: true, command: { type: 'help' } })
    })

    it('adds a leading slash when missing', () => {
        expect(parseCommand('get users')).toEqual({
            ok: true,
            command: { type: 'request', method: 'GET', target: '/users' },
        })
    })

    it('parses post with a JSON body', () => {
        expect(parseCommand('post /books {"title": "Dune", "pages": 412}')).toEqual({
            ok: true,
            command: {
                type: 'request',
                method: 'POST',
                target: '/books',
                body: { title: 'Dune', pages: 412 },
            },
        })
    })

    it('parses put with a JSON array body', () => {
        expect(parseCommand('put /books/1 [1, 2]')).toEqual({
            ok: true,
            command: { type: 'request', method: 'PUT', target: '/books/1', body: [1, 2] },
        })
    })

    it('allows post without a body', () => {
        expect(parseCommand('post /users/bob/activities')).toEqual({
            ok: true,
            command: { type: 'request', method: 'POST', target: '/users/bob/activities' },
        })
    })

    it('requires a body for put', () => {
        const result = parseCommand('put /books/1')
        expect(result.ok).toBe(false)
    })

    it('reports bad JSON without sending', () => {
        const result = parseCommand('post /books {"title": }')
        expect(result.ok).toBe(false)
        if (!result.ok) expect(result.error).toMatch(/^Invalid JSON body:/)
    })

    it('reports an unknown command', () => {
        expect(parseCommand('fetch /users')).toEqual({
            ok: false,
            error: 'Unknown command "fetch". Type help.',
        })
    })

    it('reports a missing path', () => {
        expect(parseCommand('get')).toEqual({
            ok: false,
            error: 'get needs a path, for example get /users',
        })
    })

    it('returns noop for a blank line', () => {
        expect(parseCommand('   ')).toEqual({ ok: true, command: { type: 'noop' } })
    })

    it('parses help and clear', () => {
        expect(parseCommand('help')).toEqual({ ok: true, command: { type: 'help' } })
        expect(parseCommand('clear')).toEqual({ ok: true, command: { type: 'clear' } })
    })

    it('encodes a query string with spaces and operators', () => {
        expect(parseCommand('get /users?ql=select * where age > 3&limit=5')).toEqual({
            ok: true,
            command: {
                type: 'request',
                method: 'GET',
                target: '/users?ql=select%20*%20where%20age%20%3E%203&limit=5',
            },
        })
    })

    it('keeps a query in a post path', () => {
        const result = parseCommand('post /users?x=a+b {"name": "x"}')
        expect(result).toEqual({
            ok: true,
            command: {
                type: 'request',
                method: 'POST',
                target: '/users?x=a%2Bb',
                body: { name: 'x' },
            },
        })
    })
})

describe('buildTarget', () => {
    it('returns the path unchanged when there is no query', () => {
        expect(buildTarget('/users')).toBe('/users')
    })

    it('encodes keys and values', () => {
        expect(buildTarget('/users?a b=c&d=e f')).toBe('/users?a%20b=c&d=e%20f')
    })

    it('does not double-encode values that are already encoded', () => {
        expect(buildTarget('/users?ql=select%20*')).toBe('/users?ql=select%20*')
    })

    it('keeps keys without values', () => {
        expect(buildTarget('/users?flag')).toBe('/users?flag=')
    })

    it('drops empty query pairs', () => {
        expect(buildTarget('/users?&&limit=2&')).toBe('/users?limit=2')
    })
})

describe('HELP_TEXT', () => {
    it('lists every command', () => {
        for (const word of ['get', 'post', 'put', 'delete', 'help', 'clear']) {
            expect(HELP_TEXT).toContain(word)
        }
    })
})
