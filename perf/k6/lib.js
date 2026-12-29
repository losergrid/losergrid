// Shared helpers for the Losergrid k6 scripts: configuration, tokens, the operations and the
// key distribution. Every request is tagged with `op` so the summary has per-operation numbers.
import http from 'k6/http'
import { check } from 'k6'

/** Base URLs of the API nodes. Requests go round-robin over them. */
export const URLS = (__ENV.LG_URLS || 'http://host.docker.internal:8080')
    .split(',')
    .map((u) => u.trim().replace(/\/$/, ''))
    .filter(Boolean)

export const SUPERUSER = __ENV.LG_SUPERUSER || 'superuser'
export const SUPERUSER_PASSWORD = __ENV.LG_SUPERUSER_PASSWORD || 'superuser'

const JSON_HEADERS = { 'Content-Type': 'application/json' }
let rr = Math.floor(Math.random() * URLS.length)

/** The next API base URL (per-VU round-robin, random start so VUs spread over nodes). */
export function base() {
    rr = (rr + 1) % URLS.length
    return URLS[rr]
}

/** Fails the setup step with a readable message instead of a JSON parse error. */
export function must(res, what) {
    if (res.status < 200 || res.status >= 300) {
        throw new Error(`${what}: HTTP ${res.status} ${String(res.body).slice(0, 300)}`)
    }
    return res.json()
}

/** Creates an org, an app and app client credentials as the superuser. */
export function createTenant(org, app) {
    const lg = URLS[0]
    const su = must(
        http.post(
            `${lg}/management/token`,
            JSON.stringify({
                grant_type: 'password',
                username: SUPERUSER,
                password: SUPERUSER_PASSWORD,
            }),
            { headers: JSON_HEADERS, tags: { op: 'setup' }, responseType: 'text' },
        ),
        'superuser login',
    ).access_token
    const auth = { ...JSON_HEADERS, Authorization: `Bearer ${su}` }
    must(
        http.post(
            `${lg}/management/organizations`,
            JSON.stringify({
                organization: org,
                username: `${org}-admin`,
                email: `admin@${org}.example`,
                password: `${org}-admin-password`,
            }),
            { headers: auth, tags: { op: 'setup' }, responseType: 'text' },
        ),
        'create organization',
    )
    must(
        http.post(`${lg}/management/orgs/${org}/apps`, JSON.stringify({ name: app }), {
            headers: auth,
            tags: { op: 'setup' }, responseType: 'text',
        }),
        'create application',
    )
    const creds = must(
        http.post(`${lg}/management/orgs/${org}/apps/${app}/credentials`, null, {
            headers: auth,
            tags: { op: 'setup' }, responseType: 'text',
        }),
        'create app credentials',
    ).data.credentials
    return { org, app, clientId: creds.client_id, clientSecret: creds.client_secret }
}

// One app token per VU, renewed before the 1 h default lifetime runs out.
let token = null
let tokenAt = 0
const TOKEN_MAX_AGE_MS = 45 * 60 * 1000

/** Headers with a valid app client token for the tenant. */
export function headers(t) {
    if (!token || Date.now() - tokenAt > TOKEN_MAX_AGE_MS) {
        token = must(
            http.post(
                `${base()}/${t.org}/${t.app}/token`,
                JSON.stringify({
                    grant_type: 'client_credentials',
                    client_id: t.clientId,
                    client_secret: t.clientSecret,
                }),
                { headers: JSON_HEADERS, tags: { op: 'token' }, responseType: 'text' },
            ),
            'app token',
        ).access_token
        tokenAt = Date.now()
    }
    return { ...JSON_HEADERS, Authorization: `Bearer ${token}` }
}

/**
 * A skewed random index in [0, n): with skew s > 1 low indexes are hot, like real traffic
 * where a few entities get most of the reads. s = 1 is uniform.
 */
export function pick(n, s = Number(__ENV.SKEW || 3)) {
    return Math.min(n - 1, Math.floor(n * Math.pow(Math.random(), s)))
}

const CUISINES = ['thai', 'italian', 'mexican', 'indian', 'japanese', 'french', 'greek', 'korean']
export const restaurantName = (i) => `r-${i}`
export const userName = (i) => `u-${i}`

/** A restaurant document of about 300 bytes, with nested and geo fields for ql. */
export function restaurant(name, i) {
    return {
        name,
        cuisine: CUISINES[i % CUISINES.length],
        stars: (i % 5) + 1,
        price: (i % 4) + 1,
        open: i % 3 !== 0,
        tags: ['perf', CUISINES[(i + 3) % CUISINES.length]],
        address: { street: `${i} Main St`, city: `City ${i % 50}`, zip: String(10000 + (i % 9000)) },
        location: { latitude: 37 + (i % 1000) / 1000, longitude: -122 + (i % 1000) / 1000 },
        description: 'A restaurant created by the Losergrid performance harness.',
    }
}

function ok(res, op, expected = [200]) {
    return check(res, { [`${op} ok`]: (r) => expected.includes(r.status) }, { op })
}

const enc = encodeURIComponent

/** The operations a workload mix can use. Each takes the tenant and the seeded sizes. */
export const OPS = {
    // Read one entity by its unique name: a unique-key lookup plus an entity read.
    get(t, h) {
        const name = restaurantName(pick(t.restaurants))
        const res = http.get(`${base()}/${t.org}/${t.app}/restaurants/${name}`, {
            headers: h,
            tags: { op: 'get', name: 'GET /restaurants/{name}' },
        })
        ok(res, 'get')
    },
    // A ql query answered by the search backend, then hydrated from Cassandra.
    query(t, h) {
        const cuisine = CUISINES[pick(CUISINES.length, 1)]
        const stars = 1 + pick(5, 1)
        const ql = `select * where cuisine = '${cuisine}' and stars >= ${stars} order by created desc`
        const res = http.get(
            `${base()}/${t.org}/${t.app}/restaurants?limit=10&ql=${enc(ql)}`,
            { headers: h, tags: { op: 'query', name: 'GET /restaurants?ql' } },
        )
        ok(res, 'query')
    },
    // Create a new entity with a unique name: an LWT claim, entity row, membership, NATS event.
    create(t, h) {
        const n = `w-${__VU}-${__ITER}-${Math.floor(Math.random() * 1e9)}`
        const res = http.post(
            `${base()}/${t.org}/${t.app}/restaurants`,
            JSON.stringify(restaurant(n, __ITER)),
            { headers: h, tags: { op: 'create', name: 'POST /restaurants' } },
        )
        ok(res, 'create')
    },
    // Merge-update a field of an existing entity.
    update(t, h) {
        const name = restaurantName(pick(t.restaurants))
        const res = http.put(
            `${base()}/${t.org}/${t.app}/restaurants/${name}`,
            JSON.stringify({ stars: 1 + Math.floor(Math.random() * 5), visits: __ITER }),
            { headers: h, tags: { op: 'update', name: 'PUT /restaurants/{name}' } },
        )
        ok(res, 'update')
    },
    // Create a graph edge user -likes-> restaurant (4-row edge write).
    connect(t, h) {
        const u = userName(pick(t.users))
        const r = restaurantName(pick(t.restaurants, 1))
        const res = http.post(
            `${base()}/${t.org}/${t.app}/users/${u}/likes/restaurants/${r}`,
            null,
            { headers: h, tags: { op: 'connect', name: 'POST /users/{u}/likes/restaurants/{r}' } },
        )
        ok(res, 'connect')
    },
    // List a user's outgoing connections.
    connections(t, h) {
        const u = userName(pick(t.users))
        const res = http.get(`${base()}/${t.org}/${t.app}/users/${u}/likes?limit=10`, {
            headers: h,
            tags: { op: 'connections', name: 'GET /users/{u}/likes' },
        })
        ok(res, 'connections')
    },
    // Post an activity; the server fans it out to followers' feeds.
    activity(t, h) {
        const u = userName(pick(t.users))
        const res = http.post(
            `${base()}/${t.org}/${t.app}/users/${u}/activities`,
            JSON.stringify({
                verb: 'post',
                content: `perf activity ${__VU}-${__ITER}`,
                actor: { username: u, displayName: u },
            }),
            { headers: h, tags: { op: 'activity', name: 'POST /users/{u}/activities' } },
        )
        ok(res, 'activity')
    },
    // Read a user's feed.
    feed(t, h) {
        const u = userName(pick(t.users))
        const res = http.get(`${base()}/${t.org}/${t.app}/users/${u}/feed?limit=10`, {
            headers: h,
            tags: { op: 'feed', name: 'GET /users/{u}/feed' },
        })
        ok(res, 'feed')
    },
}

/** Workload mixes: operation weights in percent. `only:<op>` runs one operation alone. */
export const MIXES = {
    'read-heavy': { get: 40, query: 15, connections: 10, feed: 20, create: 5, update: 5, connect: 3, activity: 2 },
    balanced: { get: 25, query: 10, connections: 5, feed: 10, create: 20, update: 15, connect: 10, activity: 5 },
    'write-heavy': { create: 70, update: 15, connect: 5, activity: 5, get: 5 },
}

export function mixWeights(name) {
    if (name.startsWith('only:')) {
        const op = name.slice(5)
        if (!OPS[op]) throw new Error(`unknown operation ${op}`)
        return { [op]: 100 }
    }
    const m = MIXES[name]
    if (!m) throw new Error(`unknown mix ${name}; use ${Object.keys(MIXES).join(', ')} or only:<op>`)
    return m
}

/** Returns a function that picks an operation name by weight. */
export function chooser(weights) {
    const entries = Object.entries(weights)
    const total = entries.reduce((s, [, w]) => s + w, 0)
    return () => {
        let x = Math.random() * total
        for (const [op, w] of entries) {
            if ((x -= w) < 0) return op
        }
        return entries[entries.length - 1][0]
    }
}
