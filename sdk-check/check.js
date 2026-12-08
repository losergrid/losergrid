'use strict'
/*
 * Runs the Apache Usergrid Node.js SDK (npm "usergrid") against a LoserGrid server.
 * Only the SDK's public API talks to the server; there is no raw HTTP in this file.
 *
 * Env: LG_URL, LG_ORG, LG_APP, LG_CLIENT_ID, LG_CLIENT_SECRET (see setup.sh).
 * Exit code: 0 when every step passes, 1 otherwise.
 */
const fs = require('fs')
const path = require('path')
const assert = require('assert')

const env = (name) => {
    if (!process.env[name]) {
        console.error('Missing env var ' + name + ' (run: eval "$(./setup.sh)")')
        process.exit(2)
    }
    return process.env[name]
}
const baseUrl = env('LG_URL'), orgId = env('LG_ORG'), appId = env('LG_APP')
const clientId = env('LG_CLIENT_ID'), clientSecret = env('LG_CLIENT_SECRET')

// The SDK's connect()/getConnections() read the base URL from a config file found under the
// main script's directory (a long-standing SDK quirk), so hand it one. It is git-ignored.
fs.writeFileSync(path.join(__dirname, 'config.json'), JSON.stringify({ orgId, appId, baseUrl }))

const { UsergridClient, UsergridAsset, UsergridQuery, UsergridUser, UsergridEntity, UsergridAuth } = (() => {
    const lib = (n) => require('usergrid/lib/' + n)
    return {
        UsergridClient: lib('client'), UsergridAsset: lib('asset'), UsergridQuery: lib('query'),
        UsergridUser: lib('user'), UsergridEntity: lib('entity'), UsergridAuth: lib('auth')
    }
})()

// Promise wrapper for the SDK's (error, response, body) callbacks. Rejects when the response is
// not ok, so a step fails on any HTTP error unless it passes expectFail.
const call = (fn, expectFail) => new Promise((resolve, reject) => {
    fn((error, response, body) => {
        const status = response && response.statusCode
        if (expectFail) return resolve({ error, response, body, status })
        if (error || !response || !response.ok) {
            return reject(new Error('HTTP ' + status + ' ' + JSON.stringify(error || (response && response.body))))
        }
        resolve({ error, response, body, status })
    })
})
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

const results = []
async function step(name, fn) {
    try {
        await fn()
        results.push({ name, ok: true })
        console.log('PASS  ' + name)
    } catch (e) {
        results.push({ name, ok: false, why: e.message })
        console.log('FAIL  ' + name + '\n        ' + e.message.split('\n')[0])
    }
}

const run = Date.now().toString(36)
const client = new UsergridClient({ baseUrl, orgId, appId, clientId, clientSecret })
const s = {}                      // state shared between steps
const username = 'sdkuser-' + run, password = 'pw-' + run, email = username + '@example.com'
const coll = 'dishes' + run       // fresh collection per run
const png = Buffer.from(
    'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8BQDwAEhQGAhKmMIQAAAABJRU5ErkJggg==', 'base64')

async function main() {
    console.log('Usergrid Node.js SDK check against ' + baseUrl + '/' + orgId + '/' + appId + '\n')

    // ---- App (client credentials) auth -------------------------------------------------------
    await step('client credentials login: authenticateApp()', async () => {
        const r = await call((cb) => client.authenticateApp({ clientId, clientSecret }, cb))
        assert(r.body && r.body.length > 10, 'no access token returned')
        assert(client.appAuth.isValid, 'appAuth is not valid')
        assert(client.appAuth.expiry > Date.now(), 'expiry (expires_in) is not in the future')
    })

    // ---- App user signup and login ------------------------------------------------------------
    await step('signup (guest): UsergridUser.create()', async () => {
        const user = new UsergridUser({ username, password, email, name: 'SDK User' })
        const r = await call((cb) => user.create(client, cb))
        s.user = user
        assert(r.body && r.body.uuid, 'no user entity returned')
        assert(!('password' in r.body), 'password leaked in the response')
        s.userUuid = r.body.uuid
    })
    await step('duplicate signup is rejected (400 or 409)', async () => {
        const r = await call((cb) => new UsergridUser({ username, password, email }).create(client, cb), true)
        assert(!r.response.ok && (r.status === 400 || r.status === 409), 'expected 400 or 409, got ' + r.status)
    })
    await step('password login: authenticateUser()', async () => {
        const r = await call((cb) => client.authenticateUser({ username, password }, cb))
        assert(r.body && r.body.length > 10, 'no access token returned')
        assert(client.currentUser && client.currentUser.auth.isValid, 'currentUser has no valid auth')
        assert(client.currentUser.auth.username === username, 'token response "user" did not carry the username')
    })
    await step('wrong password is rejected (400/401)', async () => {
        const c = new UsergridClient({ baseUrl, orgId, appId })
        const r = await call((cb) => c.authenticateUser({ username, password: 'nope' }, cb), true)
        assert(!r.response.ok && (r.status === 400 || r.status === 401), 'got ' + r.status)
    })
    await step('GET users/me', async () => {
        const r = await call((cb) => client.GET('users', 'me', cb))
        assert(r.body && r.body.username === username, 'users/me did not return the caller: ' + JSON.stringify(r.body))
    })
    await step('app admin grants the "admin" role to the user (usingAuth(appAuth))', async () => {
        await call((cb) => client.usingAuth(client.appAuth).POST('users/' + username + '/roles/admin', {}, cb))
    })

    // ---- Entity CRUD --------------------------------------------------------------------------
    await step('create entity: POST', async () => {
        const r = await call((cb) => client.POST({ type: coll, name: 'pizza', price: 12, tags: ['hot', 'cheesy'] }, cb))
        s.pizza = r.body
        assert(s.pizza.uuid && s.pizza.name === 'pizza' && s.pizza.type === coll, 'bad entity ' + JSON.stringify(s.pizza))
        assert(s.pizza.price === 12, 'price lost')
    })
    await step('get by uuid', async () => {
        const r = await call((cb) => client.GET(coll, s.pizza.uuid, cb))
        assert(r.body.uuid === s.pizza.uuid && r.body.price === 12)
    })
    await step('get by name', async () => {
        const r = await call((cb) => client.GET(coll, 'pizza', cb))
        assert(r.body.uuid === s.pizza.uuid)
    })
    await step('update: entity.save() (PUT) then reload()', async () => {
        s.pizza.putProperty('price', 15)
        await call((cb) => s.pizza.save(client, cb))
        const r = await call((cb) => client.GET(coll, s.pizza.uuid, cb))
        assert(r.body.price === 15, 'price is ' + r.body.price)
        assert(r.body.name === 'pizza', 'name lost on update')
    })
    await step('delete: entity.remove() then GET is 404', async () => {
        const tmp = await call((cb) => client.POST({ type: coll, name: 'temp', price: 1 }, cb))
        await call((cb) => tmp.body.remove(client, cb))
        const r = await call((cb) => client.GET(coll, tmp.body.uuid, cb), true)
        assert(!r.response.ok && r.status === 404, 'expected 404, got ' + r.status)
        assert(r.error && r.error.name, 'error response has no "error" name')
    })

    // ---- Query and paging ---------------------------------------------------------------------
    await step('create 6 entities for the query test', async () => {
        for (let i = 1; i <= 6; i++) {
            await call((cb) => client.POST({ type: coll, name: 'item' + i, price: i * 10, kind: i % 2 ? 'odd' : 'even' }, cb))
        }
    })
    await step('ql query with where, order by and limit', async () => {
        let r
        const query = new UsergridQuery(coll).gt('price', 20).desc('price').limit(2)
        for (let i = 0; i < 30; i++) {            // Solr indexing is eventually consistent
            r = await call((cb) => client.GET(query, cb))
            if (r.response.entities.length === 2) break
            await sleep(500)
        }
        const prices = r.response.entities.map((e) => e.price)
        assert.deepStrictEqual(prices, [60, 50], 'prices ' + JSON.stringify(prices))
        s.page1 = r.response
    })
    await step('cursor paging: hasNextPage + loadNextPage()', async () => {
        assert(s.page1.hasNextPage, 'page 1 has no cursor')
        const seen = s.page1.entities.map((e) => e.price)
        let page = s.page1
        for (let i = 0; i < 5 && page.hasNextPage; i++) {
            page = await new Promise((resolve, reject) =>
                page.loadNextPage(client, (err, resp) => (err || !resp.ok ? reject(new Error(JSON.stringify(err || resp.body))) : resolve(resp))))
            page.entities.forEach((e) => seen.push(e.price))
        }
        assert.deepStrictEqual(seen, [60, 50, 40, 30], 'saw ' + JSON.stringify(seen))
    })
    await step('ql string query with eq and contains-style filter', async () => {
        const r = await call((cb) => client.GET(new UsergridQuery(coll).fromString("select * where kind = 'odd' order by price"), cb))
        assert.deepStrictEqual(r.response.entities.map((e) => e.price), [10, 30, 50])
    })

    // ---- Connections --------------------------------------------------------------------------
    await step('connect by uuid and by name: client.connect()', async () => {
        const a = (await call((cb) => client.GET(coll, 'item1', cb))).body
        const b = (await call((cb) => client.GET(coll, 'item2', cb))).body
        s.a = a; s.b = b
        await call((cb) => client.connect(coll, a.uuid, 'likes', b.uuid, cb))
        await call((cb) => client.connect(coll, 'item1', 'follows', coll, 'item3', cb))
    })
    await step('list connections OUT: getConnections()', async () => {
        const r = await call((cb) => client.getConnections(UsergridClient.Connections.DIRECTION_OUT, coll, s.a.uuid, 'likes', cb))
        assert(r.response.entities.length === 1 && r.response.entities[0].uuid === s.b.uuid)
        const r2 = await call((cb) => client.getConnections('OUT', coll, 'item1', 'follows', cb))
        assert(r2.response.entities.length === 1 && r2.response.entities[0].name === 'item3')
    })
    await step('list connections IN (connecting)', async () => {
        const r = await call((cb) => client.getConnections(UsergridClient.Connections.DIRECTION_IN, coll, s.b.uuid, 'likes', cb))
        assert(r.response.entities.length === 1 && r.response.entities[0].uuid === s.a.uuid)
    })
    await step('disconnect', async () => {
        await call((cb) => client.disconnect(coll, s.a.uuid, 'likes', s.b.uuid, cb))
        const r = await call((cb) => client.getConnections('OUT', coll, s.a.uuid, 'likes', cb))
        assert(r.response.entities.length === 0, 'connection still listed')
    })

    // ---- Assets -------------------------------------------------------------------------------
    await step('asset upload creating an entity: POST multipart', async () => {
        const asset = new UsergridAsset('logo.png', png)
        asset.name = 'logo'
        const r = await call((cb) => client.POST('assets' + run, asset, cb))
        s.assetEntity = r.body
        const fm = r.body['file-metadata']
        assert(fm && fm['content-type'] === 'image/png' && fm['content-length'] === png.length, 'file-metadata ' + JSON.stringify(fm))
    })
    await step('asset upload to an existing entity: PUT multipart', async () => {
        const created = await call((cb) => client.PUT(new UsergridEntity({ type: 'assets' + run, name: 'existing' }), cb))
        const asset = new UsergridAsset('logo.png', png)
        const r = await call((cb) => client.PUT(created.body, asset, cb))
        s.putAsset = r.body
        assert(r.body['file-metadata'] && r.body['file-metadata']['content-length'] === png.length)
    })
    await step('asset download: entity.downloadAsset()', async () => {
        const entity = s.putAsset
        entity.attachAsset(new UsergridAsset('logo.png', png))
        const r = await call((cb) => entity.downloadAsset(client, cb))
        assert(Buffer.compare(r.body.asset.data, png) === 0, 'downloaded bytes differ')
    })

    // ---- Logout -------------------------------------------------------------------------------
    await step('logout: user.logout() revokes the token', async () => {
        const token = client.currentUser.auth.token
        await call((cb) => client.currentUser.logout(client, cb))
        const r = await call((cb) => client.usingAuth(new UsergridAuth(token)).GET('users', 'me', cb), true)
        assert(!r.response.ok && r.status === 401, 'revoked token still works, got ' + r.status)
    })

    // ---- Cleanup (app auth) -------------------------------------------------------------------
    await step('cleanup: delete the test user (app auth)', async () => {
        await call((cb) => client.usingAuth(client.appAuth).DELETE('users', s.userUuid, cb))
    })
}

main().then(() => {
    const failed = results.filter((r) => !r.ok)
    console.log('\n' + (results.length - failed.length) + '/' + results.length + ' steps passed')
    try { fs.unlinkSync(path.join(__dirname, 'config.json')) } catch (e) { /* ignore */ }
    process.exit(failed.length ? 1 : 0)
})
