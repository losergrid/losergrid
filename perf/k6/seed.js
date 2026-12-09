// Loads a data set for the workloads: a fresh org and app, USERS users, RESTAURANTS restaurants
// and FOLLOWS "following" edges per user (so activities fan out to feeds). Writes the tenant
// (org, app, client credentials, sizes) to results/tenant.json for workload.js.
//
//   RESTAURANTS=100000 USERS=10000 FOLLOWS=20 SEED_VUS=64 perf/run.sh seed
import http from 'k6/http'
import exec from 'k6/execution'
import { base, createTenant, headers, restaurant, restaurantName, userName } from './lib.js'

const RESTAURANTS = Number(__ENV.RESTAURANTS || 10000)
const USERS = Number(__ENV.USERS || 1000)
const FOLLOWS = Number(__ENV.FOLLOWS || 10)
const OUT = __ENV.TENANT_FILE || '/perf/results/tenant.json'

export const options = {
    scenarios: {
        seed: {
            executor: 'shared-iterations',
            vus: Number(__ENV.SEED_VUS || 32),
            iterations: USERS + RESTAURANTS + USERS * FOLLOWS,
            maxDuration: __ENV.SEED_MAX_DURATION || '6h',
        },
    },
    // Seeding is not a measurement: keep the summary short.
    summaryTrendStats: ['avg', 'p(99)', 'max'],
}

export function setup() {
    const stamp = new Date().toISOString().replace(/[-:T]/g, '').slice(0, 12)
    const t = createTenant(__ENV.ORG || `perf-${stamp}`, __ENV.APP || 'bench')
    return { ...t, restaurants: RESTAURANTS, users: USERS, follows: FOLLOWS }
}

export default function (t) {
    const i = exec.scenario.iterationInTest
    const h = headers(t)
    const lg = `${base()}/${t.org}/${t.app}`
    // Users first, then restaurants, then follow edges. Iterations are handed out in order,
    // so by the time follows start, the users exist.
    if (i < USERS) {
        const u = userName(i)
        http.post(`${lg}/users`, JSON.stringify({ username: u, name: `User ${i}`, email: `${u}@perf.example` }), {
            headers: h,
            tags: { op: 'seed-user' },
        })
    } else if (i < USERS + RESTAURANTS) {
        const r = i - USERS
        http.post(`${lg}/restaurants`, JSON.stringify(restaurant(restaurantName(r), r)), {
            headers: h,
            tags: { op: 'seed-restaurant' },
        })
    } else {
        const k = i - USERS - RESTAURANTS
        const follower = Math.floor(k / FOLLOWS)
        // Follow a pseudo-random other user, deterministic so re-runs make the same graph.
        let followed = (follower * 7919 + (k % FOLLOWS) * 104729) % USERS
        if (followed === follower) followed = (followed + 1) % USERS
        http.post(`${lg}/users/${userName(follower)}/following/users/${userName(followed)}`, null, {
            headers: h,
            tags: { op: 'seed-follow' },
        })
    }
}

export function handleSummary(data) {
    const t = data.setup_data
    const failed = data.metrics.http_req_failed ? data.metrics.http_req_failed.values.passes : 0
    const tenant = { ...t, seededAt: new Date().toISOString(), failedRequests: failed }
    return {
        [OUT]: JSON.stringify(tenant, null, 2) + '\n',
        stdout:
            `\nSeeded ${t.org}/${t.app}: ${USERS} users, ${RESTAURANTS} restaurants, ` +
            `${USERS * FOLLOWS} follows; ${failed} failed requests.\nTenant written to ${OUT}\n`,
    }
}
