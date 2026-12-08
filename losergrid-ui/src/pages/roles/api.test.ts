import { describe, expect, it } from 'vitest'
import { buildSearchQl, collectionOf, connectionVerbs, entityLabel, isBuiltInRole } from './api'
import { buildPatch, editableJson } from './EntityJsonTab'

describe('buildSearchQl', () => {
    it('returns undefined for a blank term', () => {
        expect(buildSearchQl(['name'], '  ')).toBeUndefined()
    })
    it('builds a prefix query over every field and escapes quotes', () => {
        expect(buildSearchQl(['username', 'email'], "o'x")).toBe(
            "username contains 'o\\'x*' or email contains 'o\\'x*'",
        )
    })
    it('keeps a trailing wildcard', () => {
        expect(buildSearchQl(['name'], 'ab*')).toBe("name contains 'ab*'")
    })
})

describe('helpers', () => {
    it('knows the built-in roles', () => {
        expect(isBuiltInRole('Admin')).toBe(true)
        expect(isBuiltInRole('curator')).toBe(false)
    })
    it('labels entities', () => {
        const base = { uuid: 'u1', type: 'user' }
        expect(entityLabel('users', { ...base, username: 'dave', name: 'Dave' })).toBe(
            'dave (Dave)',
        )
        expect(entityLabel('groups', { ...base, path: 'staff' })).toBe('staff')
        expect(entityLabel('roles', { ...base, name: 'curator', title: 'Curator' })).toBe(
            'curator (Curator)',
        )
    })
    it('reads connection verbs from metadata', () => {
        expect(
            connectionVerbs({ connections: { likes: '/x', follows: '/y' } }, 'connections'),
        ).toEqual(['likes', 'follows'])
        expect(connectionVerbs({ connecting: ['likes'] }, 'connecting')).toEqual(['likes'])
        expect(connectionVerbs(undefined, 'connections')).toEqual([])
    })
    it('finds the collection from metadata.path', () => {
        expect(collectionOf({ uuid: 'a', type: 'item', metadata: { path: '/items/a' } })).toBe(
            'items',
        )
    })
})

describe('entity JSON editing', () => {
    const entity = {
        uuid: 'a',
        type: 'user',
        created: 1,
        modified: 2,
        metadata: { path: '/users/a' },
        username: 'dave',
        age: 3,
    }
    it('hides read-only fields', () => {
        expect(JSON.parse(editableJson(entity))).toEqual({ username: 'dave', age: 3 })
    })
    it('sends null for fields removed in the editor', () => {
        expect(buildPatch(entity, { username: 'dave' })).toEqual({ username: 'dave', age: null })
    })
})
