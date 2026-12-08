import { describe, expect, it } from 'vitest'
import {
    assetErrorMessage,
    buildRequest,
    collectionPath,
    displayName,
    entityCollection,
    firstPage,
    formatBytes,
    nextPage,
    pathToCollection,
    prevPage,
    stripReadOnly,
} from './logic'

describe('buildRequest', () => {
    it('builds a GET with ql, default limit and cursor', () => {
        const r = buildRequest({
            method: 'GET',
            path: '/users',
            ql: " select * where name = 'fred' ",
            cursor: 'c1',
        })
        expect(r).toEqual({
            method: 'GET',
            segments: ['users'],
            query: { ql: "select * where name = 'fred'", limit: 10, cursor: 'c1' },
        })
    })
    it('keeps nested paths as segments', () => {
        expect(
            buildRequest({ method: 'GET', path: 'users/dave/following/', limit: 5 }).segments,
        ).toEqual(['users', 'dave', 'following'])
    })
    it('parses the JSON body for POST and PUT and omits paging', () => {
        const r = buildRequest({ method: 'POST', path: '/books', body: '{"a":1}', limit: 3 })
        expect(r.body).toEqual({ a: 1 })
        expect(r.query).toEqual({})
    })
    it('rejects an empty path, a missing body and invalid JSON', () => {
        expect(() => buildRequest({ method: 'GET', path: ' / ' })).toThrow()
        expect(() => buildRequest({ method: 'PUT', path: '/x', body: ' ' })).toThrow()
        expect(() => buildRequest({ method: 'POST', path: '/x', body: '{' })).toThrow(
            /Invalid JSON/,
        )
    })
})

describe('paths', () => {
    it('converts between collection param and path', () => {
        expect(collectionPath('users')).toBe('/users')
        expect(collectionPath(undefined)).toBe('')
        expect(pathToCollection('/users/dave/')).toBe('users/dave')
        expect(pathToCollection('/')).toBeUndefined()
    })
})

describe('cursor stack', () => {
    it('goes forward and back', () => {
        let p = firstPage
        p = nextPage(p, 'c1')
        p = nextPage(p, 'c2')
        expect(p).toEqual({ stack: [undefined, 'c1'], cursor: 'c2' })
        p = prevPage(p)
        expect(p).toEqual({ stack: [undefined], cursor: 'c1' })
        p = prevPage(p)
        expect(p).toEqual({ stack: [], cursor: undefined })
        expect(prevPage(p)).toBe(p)
    })
})

describe('entities', () => {
    it('strips read-only fields', () => {
        expect(
            stripReadOnly({
                uuid: 'u',
                type: 't',
                created: 1,
                modified: 2,
                metadata: {},
                'file-metadata': {},
                name: 'x',
                n: 1,
            }),
        ).toEqual({ name: 'x', n: 1 })
    })
    it('picks a display name', () => {
        expect(displayName({ uuid: 'u', type: 't', username: 'dave' })).toBe('dave')
        expect(displayName({ uuid: 'u', type: 't', name: '', title: 'T' })).toBe('T')
        expect(displayName({ uuid: 'u', type: 't' })).toBe('')
    })
    it('derives the collection from metadata.path', () => {
        expect(entityCollection({ uuid: 'u', type: 'user', metadata: { path: '/users/u' } })).toBe(
            'users',
        )
        expect(entityCollection({ uuid: 'u', type: 'book' })).toBe('books')
    })
})

describe('formatting', () => {
    it('formats bytes', () => {
        expect(formatBytes(512)).toBe('512 B')
        expect(formatBytes(1536)).toBe('1.5 KB')
        expect(formatBytes(5 * 1024 * 1024)).toBe('5.0 MB')
    })
    it('maps asset errors', () => {
        expect(assetErrorMessage(413, 'asset_too_large', 'x')).toMatch(/larger/)
        expect(assetErrorMessage(503, 'assets_disabled', 'x')).toMatch(/not enabled/)
        expect(assetErrorMessage(500, 'other', 'boom')).toBe('boom')
    })
})
