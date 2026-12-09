// Runs one workload mix at a fixed arrival rate (an open model: k6 starts RATE iterations per
// second whether or not earlier ones have finished, so a slow server shows up as latency and
// dropped iterations instead of being hidden — no coordinated omission).
//
// A warm-up phase runs first at the same rate; only the measure phase counts.
//
//   MIX=read-heavy RATE=200 DURATION=5m WARMUP=2m RUN_DIR=/perf/results/x perf/run.sh run
import { headers, mixWeights, chooser, OPS } from './lib.js'

const tenant = JSON.parse(open(__ENV.TENANT_FILE || '/perf/results/tenant.json'))
const MIX = __ENV.MIX || 'read-heavy'
const RATE = Number(__ENV.RATE || 100)
const DURATION = __ENV.DURATION || '2m'
const WARMUP = __ENV.WARMUP || '30s'
const RUN_DIR = __ENV.RUN_DIR || '/perf/results/run'
const weights = mixWeights(MIX)
const next = chooser(weights)

const VUS = Number(__ENV.VUS || Math.max(20, RATE))
const MAX_VUS = Number(__ENV.MAX_VUS || Math.max(100, RATE * 4))
const STATS = ['avg', 'min', 'med', 'p(90)', 'p(99)', 'p(99.9)', 'max', 'count']

function scenario(phase, duration, startTime) {
    return {
        executor: 'constant-arrival-rate',
        rate: RATE,
        timeUnit: '1s',
        duration,
        startTime,
        preAllocatedVUs: VUS,
        maxVUs: MAX_VUS,
        tags: { phase },
        exec: 'iteration',
    }
}

// A threshold on a tagged sub-metric is what makes k6 report that sub-metric in the summary.
// `max>=0` always passes; it exists only to expose per-operation numbers.
const thresholds = {
    'http_req_duration{phase:measure}': ['max>=0'],
    'http_req_failed{phase:measure}': ['rate>=0'],
    'dropped_iterations{phase:measure}': ['count>=0'],
    'iterations{phase:measure}': ['count>=0'],
}
for (const op of Object.keys(weights)) {
    thresholds[`http_req_duration{phase:measure,op:${op}}`] = ['max>=0']
    thresholds[`http_req_failed{phase:measure,op:${op}}`] = ['rate>=0']
}

export const options = {
    scenarios: {
        warmup: scenario('warmup', WARMUP, '0s'),
        measure: scenario('measure', DURATION, WARMUP),
    },
    thresholds,
    summaryTrendStats: STATS,
    discardResponseBodies: true,
}

export function setup() {
    return { startedAt: Date.now() }
}

export function iteration() {
    OPS[next()](tenant, headers(tenant))
}

function ms(d) {
    const m = /^(\d+(?:\.\d+)?)(ms|s|m|h)$/.exec(d)
    if (!m) throw new Error(`bad duration ${d}`)
    return Number(m[1]) * { ms: 1, s: 1000, m: 60000, h: 3600000 }[m[2]]
}

export function handleSummary(data) {
    // setup() runs before the scenarios start, so the measure window starts WARMUP later.
    const start = data.setup_data.startedAt + ms(WARMUP)
    const meta = {
        mix: MIX,
        weights,
        rate: RATE,
        duration: DURATION,
        warmup: WARMUP,
        urls: (__ENV.LG_URLS || '').split(',').filter(Boolean),
        tenant: { org: tenant.org, app: tenant.app, restaurants: tenant.restaurants, users: tenant.users },
        skew: Number(__ENV.SKEW || 3),
        measureStart: new Date(start).toISOString(),
        measureEnd: new Date(start + ms(DURATION)).toISOString(),
        label: __ENV.LABEL || '',
        k6: (__ENV.K6_IMAGE || '').replace(/^.*:/, ''),
    }
    const m = data.metrics
    const val = (k, f) => (m[k] ? m[k].values[f] : undefined)
    const iters = val('iterations{phase:measure}', 'count') || 0
    const dropped = val('dropped_iterations{phase:measure}', 'count') || 0
    const lat = (k) => m[k] && m[k].values
    const line = (name, v) =>
        v
            ? `  ${name.padEnd(12)} p50 ${v.med.toFixed(1).padStart(8)} ms   p99 ${v['p(99)']
                  .toFixed(1)
                  .padStart(8)} ms   p99.9 ${v['p(99.9)'].toFixed(1).padStart(8)} ms   n=${v.count}\n`
            : ''
    let text = `\n${MIX} at ${RATE}/s for ${DURATION} (after ${WARMUP} warm-up)\n`
    text += `  achieved ${(iters / (ms(DURATION) / 1000)).toFixed(1)} req/s, dropped ${dropped}, `
    text += `errors ${((val('http_req_failed{phase:measure}', 'rate') || 0) * 100).toFixed(2)} %\n`
    text += line('all', lat('http_req_duration{phase:measure}'))
    for (const op of Object.keys(weights)) text += line(op, lat(`http_req_duration{phase:measure,op:${op}}`))
    return {
        [`${RUN_DIR}/summary.json`]: JSON.stringify(data, null, 1),
        [`${RUN_DIR}/meta.json`]: JSON.stringify(meta, null, 2) + '\n',
        stdout: text,
    }
}
