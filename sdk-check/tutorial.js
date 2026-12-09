'use strict'
/*
 * Chapter 12 of docs/tutorial.md: the restaurant guide with the Apache Usergrid Node.js SDK
 * (npm "usergrid"), unchanged, against Losergrid.
 *
 *   eval "$(./setup.sh)" && npm run tutorial
 *
 * Env: LG_URL, LG_ORG, LG_APP, LG_CLIENT_ID, LG_CLIENT_SECRET (printed by setup.sh).
 */
const fs = require('fs')
const path = require('path')

const env = (name) => {
    if (!process.env[name]) {
        console.error('Missing env var ' + name + ' (run: eval "$(./setup.sh)")')
        process.exit(2)
    }
    return process.env[name]
}
const baseUrl = env('LG_URL'), orgId = env('LG_ORG'), appId = env('LG_APP')
const clientId = env('LG_CLIENT_ID'), clientSecret = env('LG_CLIENT_SECRET')

// SDK quirk: connect() reads the base URL from a config.json next to the main script.
fs.writeFileSync(path.join(__dirname, 'config.json'), JSON.stringify({ orgId, appId, baseUrl }))

const UsergridClient = require('usergrid/lib/client')
const UsergridQuery = require('usergrid/lib/query')
const UsergridUser = require('usergrid/lib/user')
const UsergridAuth = require('usergrid/lib/auth')

// The SDK uses (error, response, body) callbacks; this turns one call into a promise.
const call = (fn) => new Promise((resolve, reject) => fn((error, response, body) => {
    if (error || !response || !response.ok) {
        return reject(new Error('HTTP ' + (response && response.statusCode) + ' ' + JSON.stringify(error || response.body)))
    }
    resolve({ response, body })
}))
const sleep = (ms) => new Promise((r) => setTimeout(r, ms))

async function main() {
    const run = Date.now().toString(36)          // fresh names, so the script can run again
    const username = 'dave-' + run, password = 'dave-password'
    const restaurant = 'pho-king-' + run

    // An app client: client credentials give an app token with full access to the app.
    // authMode APP makes the SDK send that token (its default is the logged-in user's token).
    const client = new UsergridClient({ baseUrl, orgId, appId, clientId, clientSecret,
        authMode: UsergridAuth.AUTH_MODE_APP })
    await call((cb) => client.authenticateApp({ clientId, clientSecret }, cb))
    console.log('app token: ok')

    // Store restaurants.
    for (const r of [
        { name: restaurant, cuisine: 'vietnamese', rating: 4.5 },
        { name: 'thai-' + run, cuisine: 'thai', rating: 4.8 },
        { name: 'thai-express-' + run, cuisine: 'thai', rating: 4.2 }
    ]) {
        await call((cb) => client.POST({ type: 'restaurants', run, ...r }, cb))
    }

    // Query with ql. The search index is updated in the background, so retry briefly.
    const query = new UsergridQuery('restaurants')
        .fromString(`select * where cuisine = 'thai' and run = '${run}' order by rating desc`)
    let thai = []
    for (let i = 0; i < 30 && thai.length < 2; i++) {
        thai = (await call((cb) => client.GET(query, cb))).response.entities
        if (thai.length < 2) await sleep(500)
    }
    console.log('thai restaurants, best first:', thai.map((e) => e.name))

    // An app user signs up, logs in, and likes a restaurant.
    await call((cb) => new UsergridUser({ username, password, name: 'Dave' }).create(client, cb))
    await call((cb) => client.authenticateUser({ username, password }, cb))
    client.authMode = UsergridAuth.AUTH_MODE_USER     // from now on, act as Dave
    console.log('logged in as', client.currentUser.username)
    await call((cb) => client.connect('users', username, 'likes', 'restaurants', restaurant, cb))
    const likes = await call((cb) => client.getConnections('OUT', 'users', username, 'likes', cb))
    console.log(username, 'likes', likes.response.entities.map((e) => e.name))

    // Log out: the user's token is revoked on the server.
    await call((cb) => client.currentUser.logout(client, cb))
    console.log('logged out')
}

main()
    .catch((e) => {
        console.error('FAILED:', e.message)
        process.exitCode = 1
    })
    .finally(() => {
        try { fs.unlinkSync(path.join(__dirname, 'config.json')) } catch (e) { /* ignore */ }
    })
