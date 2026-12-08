import { describe, expect, it } from 'vitest'
import {
    formatPermission,
    parsePermission,
    parseRows,
    planChange,
    planToggle,
    validatePermissionPath,
} from './permissions'

describe('parsePermission', () => {
    it('parses operations and paths in canonical order', () => {
        expect(parsePermission('put,GET:/a/**,/b')).toEqual({
            operations: ['get', 'put'],
            paths: ['/a/**', '/b'],
        })
    })
    it('expands *', () => {
        expect(parsePermission('*:/x')?.operations).toEqual(['get', 'post', 'put', 'delete'])
    })
    it('rejects malformed text', () => {
        for (const bad of ['', 'get', 'get:', ':/x', 'fetch:/x', 'get:,']) {
            expect(parsePermission(bad)).toBeNull()
        }
    })
})

describe('formatPermission', () => {
    it('orders operations like the server', () => {
        expect(formatPermission(['delete', 'get'], '/items/*')).toBe('get,delete:/items/*')
    })
})

describe('parseRows', () => {
    it('makes one row per path and merges operations', () => {
        const rows = parseRows([
            'get:/**',
            'get,post,put,delete:/users/${user}/**',
            'put:/**',
            'get,post:/a,/b',
            'junk',
        ])
        expect(rows).toEqual([
            { path: '/**', operations: ['get', 'put'] },
            { path: '/users/${user}/**', operations: ['get', 'post', 'put', 'delete'] },
            { path: '/a', operations: ['get', 'post'] },
            { path: '/b', operations: ['get', 'post'] },
        ])
    })
})

describe('validatePermissionPath', () => {
    it.each(['/', '/items/*', '/**', '/users/${user}/**', '/a/${org_id}'])('accepts %s', (p) => {
        expect(validatePermissionPath(p)).toBeNull()
    })
    it.each(['items', '/a/../b', '/a b', '/a,/b', '/a/$user', '/a/${User}', '/a/${}'])(
        'rejects %s',
        (p) => {
            expect(validatePermissionPath(p)).not.toBeNull()
        },
    )
})

describe('planToggle', () => {
    it('replaces the old string with the new one', () => {
        expect(planToggle(['get:/items/**'], '/items/**', 'put', true)).toEqual({
            grant: ['get,put:/items/**'],
            revoke: ['get:/items/**'],
        })
    })
    it('only revokes when the last operation is cleared', () => {
        expect(planToggle(['get:/items/**'], '/items/**', 'get', false)).toEqual({
            grant: [],
            revoke: ['get:/items/**'],
        })
    })
    it('only grants when the path is new', () => {
        expect(planToggle(['get:/a'], '/b', 'post', true)).toEqual({
            grant: ['post:/b'],
            revoke: [],
        })
    })
    it('merges several strings on one path into one', () => {
        const plan = planToggle(['get:/a', 'put:/a'], '/a', 'post', true)
        expect(plan.grant).toEqual(['get,post,put:/a'])
        expect(plan.revoke.sort()).toEqual(['get:/a', 'put:/a'])
    })
    it('keeps the other paths of a multi-path string', () => {
        const plan = planToggle(['get,post:/a,/b'], '/a', 'post', false)
        expect(plan.revoke).toEqual(['get,post:/a,/b'])
        expect(plan.grant.sort()).toEqual(['get,post:/b', 'get:/a'])
    })
    it('does nothing when the state is unchanged', () => {
        expect(planChange(['get,put:/a'], '/a', ['get', 'put'])).toEqual({ grant: [], revoke: [] })
    })
})
