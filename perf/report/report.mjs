#!/usr/bin/env node
// Builds <session>/report.html from a results session directory:
//   <run>/meta.json + <run>/summary.json   k6 runs (run-*, sweep-*, opcost-*)
//   baseline/{write,read}.txt               cassandra-stress output
//   cassandra/hist-<table>.txt              nodetool tablehistograms
//   environment.md                          optional free text about the test environment
// Server-side numbers come from Prometheus (PROM_URL) over each run's measure window.
// No dependencies: Node 18+.
import fs from 'node:fs'
import path from 'node:path'

const dir = path.resolve(process.argv[2] || '.')
const PROM = (process.env.PROM_URL || 'http://localhost:9090').replace(/\/$/, '')
const OPS_ORDER = ['get', 'query', 'connections', 'feed', 'create', 'update', 'connect', 'activity']

// ---------------------------------------------------------------- inputs

const readJson = (f) => JSON.parse(fs.readFileSync(f, 'utf8'))
const exists = (f) => fs.existsSync(f)

function loadRuns() {
    const runs = []
    for (const name of fs.readdirSync(dir).sort()) {
        const d = path.join(dir, name)
        if (!exists(path.join(d, 'meta.json')) || !exists(path.join(d, 'summary.json'))) continue
        const meta = readJson(path.join(d, 'meta.json'))
        const s = readJson(path.join(d, 'summary.json'))
        const m = s.metrics
        const v = (k) => (m[k] ? m[k].values : null)
        const secs = durSecs(meta.duration)
        const all = v('http_req_duration{phase:measure}')
        const iters = (v('iterations{phase:measure}') || {}).count || 0
        const ops = {}
        for (const op of Object.keys(meta.weights)) {
            const lat = v(`http_req_duration{phase:measure,op:${op}}`)
            if (lat) ops[op] = { ...lat, errors: (v(`http_req_failed{phase:measure,op:${op}}`) || {}).rate || 0 }
        }
        runs.push({
            name,
            kind: name.startsWith('sweep-') ? 'sweep' : name.startsWith('opcost-') ? 'opcost' : 'run',
            meta,
            secs,
            achieved: iters / secs,
            dropped: (v('dropped_iterations{phase:measure}') || {}).count || 0,
            errors: (v('http_req_failed{phase:measure}') || {}).rate || 0,
            all,
            ops,
            k6version: meta.k6,
        })
    }
    return runs
}

function durSecs(d) {
    const m = /^(\d+(?:\.\d+)?)(ms|s|m|h)$/.exec(d)
    return Number(m[1]) * { ms: 0.001, s: 1, m: 60, h: 3600 }[m[2]]
}

// ---------------------------------------------------------------- Prometheus

let promOk = true
async function prom(pathAndQuery) {
    if (!promOk) return null
    try {
        const res = await fetch(PROM + pathAndQuery)
        const body = await res.json()
        if (body.status !== 'success') throw new Error(body.error)
        return body.data.result
    } catch (e) {
        console.warn(`Prometheus unavailable at ${PROM} (${e.message}): server-side metrics skipped`)
        promOk = false
        return null
    }
}

const APP_HTTP = 'http_server_requests_seconds_count{uri!~"/q/.*|/portal.*"}'

async function instant(q, at) {
    const r = await prom(`/api/v1/query?query=${encodeURIComponent(q)}&time=${at}`)
    if (!r || !r.length) return null
    const x = Number(r[0].value[1])
    return Number.isFinite(x) ? x : null
}

function measureWindow(run) {
    const start = Date.parse(run.meta.measureStart) / 1000
    const end = Date.parse(run.meta.measureEnd) / 1000
    const secs =
        Number.isFinite(start) && Number.isFinite(end) && end > start
            ? Math.max(1, Math.round(end - start))
            : Math.max(1, Math.round(run.secs))
    return { end, secs, range: `${secs}s` }
}

async function serverStats(run) {
    // Evaluate over the full measure window [measureStart, measureEnd]. PromQL's range selector
    // [w] at time=end only reads samples in (end - w, end], so warm-up and neighbouring runs are
    // excluded without truncating the window.
    const { end, secs: windowSecs, range: w } = measureWindow(run)
    const inc = (m) => `sum(increase(${m}[${w}]))`
    const q99 = (m, q = 0.99) => `histogram_quantile(${q}, sum by (le) (increase(${m}_bucket[${w}])))`
    const http = await instant(inc(APP_HTTP), end)
    const per = async (m) => {
        const n = await instant(inc(m), end)
        return http && n != null ? n / http : null
    }
    const raw5xx = await instant(inc('http_server_requests_seconds_count{status=~"5.."}'), end)
    return {
        windowSecs,
        httpRequests: http,
        cqlPerReq: await per('losergrid_session_cql_requests_seconds_count'),
        solrPerReq: await per('losergrid_search_query_seconds_count'),
        natsPerReq: await per('losergrid_nats_publish_seconds_count'),
        cqlP50: ms(await instant(q99('losergrid_session_cql_requests_seconds', 0.5), end)),
        cqlP99: ms(await instant(q99('losergrid_session_cql_requests_seconds'), end)),
        solrP99: ms(await instant(q99('losergrid_search_query_seconds'), end)),
        natsP99: ms(await instant(q99('losergrid_nats_publish_seconds'), end)),
        lagP50: await instant(q99('losergrid_indexer_lag_ms', 0.5), end),
        lagP99: await instant(q99('losergrid_indexer_lag_ms'), end),
        // Leave missing samples as null instead of 0 so scrape gaps or absent series are not
        // misreported as zero indexed documents or zero failures.
        indexed: await instant(inc('losergrid_indexer_documents_indexed_total'), end),
        indexFailures: await instant(inc('losergrid_indexer_failures_total'), end),
        // 5xx series are created lazily on the first 5xx; absence means 0 only when HTTP samples exist.
        http5xx: raw5xx != null ? raw5xx : http != null ? 0 : null,
    }
}

const ms = (s) => (s == null ? null : s * 1000)

async function series(run) {
    const start = Date.parse(run.meta.measureStart) / 1000 - durSecs(run.meta.warmup)
    const end = Date.parse(run.meta.measureEnd) / 1000 + 30
    const step = Math.max(15, Math.round((end - start) / 120))
    const range = async (q) => {
        const r = await prom(
            `/api/v1/query_range?query=${encodeURIComponent(q)}&start=${start}&end=${end}&step=${step}`,
        )
        if (!r || !r.length) return []
        return r[0].values.map(([t, x]) => [Number(t) - start, Number(x)]).filter(([, x]) => Number.isFinite(x))
    }
    const p99 = (m, f = 1) =>
        `histogram_quantile(0.99, sum by (le) (rate(${m}_bucket[1m])))` + (f === 1 ? '' : ` * ${f}`)
    return {
        warmupSecs: durSecs(run.meta.warmup),
        rps: await range(`sum(rate(${APP_HTTP}[1m]))`),
        httpP99: await range(p99('http_server_requests_seconds', 1000)),
        cqlP99: await range(p99('losergrid_session_cql_requests_seconds', 1000)),
        lagP99: await range(p99('losergrid_indexer_lag_ms')),
    }
}

// ---------------------------------------------------------------- other inputs

function loadBaseline() {
    const out = []
    for (const mode of ['write', 'read']) {
        const f = path.join(dir, 'baseline', `${mode}.txt`)
        if (!exists(f)) continue
        const t = fs.readFileSync(f, 'utf8')
        const num = (re) => {
            const m = re.exec(t)
            return m ? Number(m[1].replace(/,/g, '')) : null
        }
        out.push({
            mode,
            rate: num(/Op rate\s*:\s*([\d,]+)/),
            mean: num(/Latency mean\s*:\s*([\d.,]+)/),
            p50: num(/Latency median\s*:\s*([\d.,]+)/),
            p99: num(/Latency 99th percentile\s*:\s*([\d.,]+)/),
            p999: num(/Latency 99\.9th percentile\s*:\s*([\d.,]+)/),
            max: num(/Latency max\s*:\s*([\d.,]+)/),
        })
    }
    return out
}

function loadHistograms() {
    const d = path.join(dir, 'cassandra')
    if (!exists(d)) return []
    const out = []
    for (const f of fs.readdirSync(d).filter((x) => x.startsWith('hist-')).sort()) {
        const table = f.slice(5, -4)
        const rows = {}
        for (const line of fs.readFileSync(path.join(d, f), 'utf8').split('\n')) {
            const m = /^(50%|75%|95%|98%|99%|Min|Max)\s+(.*)$/.exec(line.trim())
            if (!m) continue
            const cols = m[2].trim().split(/\s+/).map(Number)
            // Percentile, read lat, write lat, SSTables, partition size, cell count
            rows[m[1]] = { sstables: cols[2], size: cols[3], cells: cols[4] }
        }
        if (Object.keys(rows).length) out.push({ table, rows })
    }
    return out
}

// ---------------------------------------------------------------- formatting

const esc = (s) => String(s).replace(/[&<>"]/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' })[c])
function fmt(x, digits = 1) {
    if (x == null || !Number.isFinite(x)) return '—'
    if (Math.abs(x) >= 1000) return Math.round(x).toLocaleString('en-US')
    return x.toFixed(digits)
}
const pct = (x) => (x == null ? '—' : `${(x * 100).toFixed(2)} %`)
const bytes = (b) =>
    b == null || !Number.isFinite(b)
        ? '—'
        : b >= 1048576
          ? `${(b / 1048576).toFixed(1)} MiB`
          : b >= 1024
            ? `${(b / 1024).toFixed(1)} KiB`
            : `${b} B`

function table(head, rows, cls = '') {
    return `<table class="${cls}"><thead><tr>${head.map((h) => `<th>${h}</th>`).join('')}</tr></thead><tbody>${rows
        .map((r) => `<tr>${r.map((c) => `<td>${c}</td>`).join('')}</tr>`)
        .join('')}</tbody></table>`
}

// ---------------------------------------------------------------- charts (inline SVG)

/** A rounded axis: at most 5 steps of 1, 2, 2.5 or 5 × 10^k that cover v. */
function niceScale(v) {
    if (!(v > 0)) return { max: 1, step: 0.25 }
    const p = Math.pow(10, Math.floor(Math.log10(v / 5)))
    for (const m of [1, 2, 2.5, 5, 10]) {
        const step = m * p
        const n = Math.ceil(v / step - 1e-9)
        if (n <= 5) return { max: n * step, step }
    }
    return { max: 10 * p * 5, step: 10 * p }
}
const ticks = ({ max, step }) => Array.from({ length: Math.round(max / step) + 1 }, (_, i) => i * step)

/** Line chart. series: [{name, slot, points: [[x, y]]}]. One y axis. */
function lineChart({ title, series: ss, xLabel, yLabel, width = 560, height = 260, markers = false, shadeTo = 0 }) {
    const pad = { l: 56, r: 16, t: 12, b: 40 }
    const W = width - pad.l - pad.r
    const H = height - pad.t - pad.b
    const pts = ss.flatMap((s) => s.points)
    if (!pts.length) return `<figure class="chart"><figcaption>${esc(title)}</figcaption><p class="muted">No data.</p></figure>`
    const xs = niceScale(Math.max(...pts.map((p) => p[0])))
    const ys = niceScale(Math.max(...pts.map((p) => p[1])))
    const xMax = xs.max
    const yMax = ys.max
    const X = (x) => pad.l + (x / xMax) * W
    const Y = (y) => pad.t + H - (y / yMax) * H
    let g = ''
    if (shadeTo > 0) {
        g += `<rect class="shade" x="${X(0)}" y="${pad.t}" width="${X(Math.min(shadeTo, xMax)) - X(0)}" height="${H}"/>`
        g += `<text class="axis-label" x="${X(0) + 4}" y="${pad.t + 12}">warm-up</text>`
    }
    for (const t of ticks(ys)) {
        g += `<line class="grid" x1="${pad.l}" x2="${pad.l + W}" y1="${Y(t)}" y2="${Y(t)}"/>`
        g += `<text class="tick" x="${pad.l - 6}" y="${Y(t) + 4}" text-anchor="end">${fmt(t, t < 10 ? 1 : 0)}</text>`
    }
    for (const t of ticks(xs)) {
        g += `<text class="tick" x="${X(t)}" y="${pad.t + H + 16}" text-anchor="middle">${fmt(t, 0)}</text>`
    }
    g += `<line class="axis" x1="${pad.l}" x2="${pad.l + W}" y1="${pad.t + H}" y2="${pad.t + H}"/>`
    g += `<text class="axis-label" x="${pad.l + W / 2}" y="${height - 4}" text-anchor="middle">${esc(xLabel)}</text>`
    g += `<text class="axis-label" transform="translate(12 ${pad.t + H / 2}) rotate(-90)" text-anchor="middle">${esc(yLabel)}</text>`
    for (const s of ss) {
        if (!s.points.length) continue
        const d = s.points.map((p, i) => `${i ? 'L' : 'M'}${X(p[0]).toFixed(1)},${Y(p[1]).toFixed(1)}`).join('')
        g += `<path class="line s${s.slot}" d="${d}"/>`
        for (const p of s.points) {
            const tip = `<title>${esc(s.name)}: ${fmt(p[1])} ${esc(yLabel)} at ${fmt(p[0], 0)} ${esc(xLabel)}</title>`
            g += markers
                ? `<circle class="dot s${s.slot}" cx="${X(p[0])}" cy="${Y(p[1])}" r="4">${tip}</circle>`
                : `<circle class="hit" cx="${X(p[0])}" cy="${Y(p[1])}" r="6">${tip}</circle>`
        }
    }
    const legend =
        ss.length > 1
            ? `<div class="legend">${ss.map((s) => `<span><i class="sw s${s.slot}"></i>${esc(s.name)}</span>`).join('')}</div>`
            : ''
    return `<figure class="chart"><figcaption>${esc(title)}</figcaption>${legend}<svg viewBox="0 0 ${width} ${height}" role="img" aria-label="${esc(title)}">${g}</svg></figure>`
}

/** Horizontal grouped bars. rows: [{label, values: [..]}], series: [{name, slot}]. */
function barChart({ title, rows, series: ss, unit, width = 560 }) {
    const barH = 10
    const gap = 2
    const groupH = ss.length * (barH + gap) + 10
    const pad = { l: 96, r: 64, t: 8, b: 28 }
    const height = pad.t + pad.b + rows.length * groupH
    const W = width - pad.l - pad.r
    const sc = niceScale(Math.max(...rows.flatMap((r) => r.values.filter((x) => x != null))))
    const max = sc.max
    const X = (x) => (x / max) * W
    let g = ''
    for (const t of ticks(sc)) {
        const x = pad.l + X(t)
        g += `<line class="grid" x1="${x}" x2="${x}" y1="${pad.t}" y2="${height - pad.b}"/>`
        g += `<text class="tick" x="${x}" y="${height - pad.b + 16}" text-anchor="middle">${fmt(t, t < 10 ? 1 : 0)}</text>`
    }
    rows.forEach((r, i) => {
        const y0 = pad.t + i * groupH + 4
        g += `<text class="label" x="${pad.l - 8}" y="${y0 + (ss.length * (barH + gap)) / 2 + 3}" text-anchor="end">${esc(r.label)}</text>`
        ss.forEach((s, j) => {
            const v = r.values[j]
            if (v == null) return
            const y = y0 + j * (barH + gap)
            const w = Math.max(1, X(v))
            g += `<path class="bar s${s.slot}" d="M${pad.l},${y}h${w - 3}a3,3 0 0 1 3,3v${barH - 6}a3,3 0 0 1 -3,3h${-(w - 3)}z"><title>${esc(r.label)} ${esc(s.name)}: ${fmt(v)} ${esc(unit)}</title></path>`
            g += `<text class="value" x="${pad.l + w + 4}" y="${y + barH - 1}">${fmt(v)}</text>`
        })
    })
    g += `<line class="axis" x1="${pad.l}" x2="${pad.l}" y1="${pad.t}" y2="${height - pad.b}"/>`
    g += `<text class="axis-label" x="${pad.l + W / 2}" y="${height - 2}" text-anchor="middle">${esc(unit)}</text>`
    const legend =
        ss.length > 1
            ? `<div class="legend">${ss.map((s) => `<span><i class="sw s${s.slot}"></i>${esc(s.name)}</span>`).join('')}</div>`
            : ''
    return `<figure class="chart"><figcaption>${esc(title)}</figcaption>${legend}<svg viewBox="0 0 ${width} ${height}" role="img" aria-label="${esc(title)}">${g}</svg></figure>`
}

// ---------------------------------------------------------------- sections

const opsOf = (run) => OPS_ORDER.filter((o) => run.ops[o]).concat(Object.keys(run.ops).filter((o) => !OPS_ORDER.includes(o)))

function summaryTable(runs) {
    return table(
        ['Run', 'Mix', 'Target /s', 'Achieved /s', 'Dropped', 'Errors', 'p50 ms', 'p99 ms', 'p99.9 ms', 'max ms', 'CQL / req', 'Index lag p99 ms'],
        runs.map((r) => [
            esc(r.name),
            esc(r.meta.mix),
            fmt(r.meta.rate, 0),
            fmt(r.achieved),
            r.dropped ? `<b>${fmt(r.dropped, 0)}</b>` : '0',
            r.errors ? `<b>${pct(r.errors)}</b>` : pct(0),
            fmt(r.all && r.all.med),
            fmt(r.all && r.all['p(99)']),
            fmt(r.all && r.all['p(99.9)']),
            fmt(r.all && r.all.max),
            fmt(r.server && r.server.cqlPerReq),
            fmt(r.server && r.server.lagP99, 0),
        ]),
        'num',
    )
}

function runSection(r) {
    const ops = opsOf(r)
    let h = `<section><h3>${esc(r.name)}</h3>`
    h += `<p class="muted">${esc(r.meta.mix)} mix at ${fmt(r.meta.rate, 0)} requests/s for ${esc(r.meta.duration)} after ${esc(r.meta.warmup)} warm-up. Weights: ${esc(
        Object.entries(r.meta.weights).map(([k, v]) => `${k} ${v} %`).join(', '),
    )}.</p>`
    h += `<div class="grid2">`
    h += barChart({
        title: 'Latency by operation (client side)',
        unit: 'ms',
        series: [
            { name: 'p50', slot: 1 },
            { name: 'p99', slot: 2 },
        ],
        rows: ops.map((o) => ({ label: o, values: [r.ops[o].med, r.ops[o]['p(99)']] })),
    })
    h += `<div>${table(
        ['Operation', 'n', 'p50', 'p90', 'p99', 'p99.9', 'max', 'errors'],
        ops.map((o) => {
            const v = r.ops[o]
            return [o, fmt(v.count, 0), fmt(v.med), fmt(v['p(90)']), fmt(v['p(99)']), fmt(v['p(99.9)']), fmt(v.max), pct(v.errors)]
        }),
        'num',
    )}<p class="muted">Milliseconds, measured by k6 from the load generator.</p></div>`
    h += `</div>`
    if (r.series) {
        const w = r.series.warmupSecs
        h += `<div class="grid2">`
        h += lineChart({ title: 'API requests per second', series: [{ name: 'requests/s', slot: 1, points: r.series.rps }], xLabel: 's', yLabel: 'req/s', shadeTo: w })
        h += lineChart({ title: 'HTTP p99 latency (server side)', series: [{ name: 'p99', slot: 1, points: r.series.httpP99 }], xLabel: 's', yLabel: 'ms', shadeTo: w })
        h += lineChart({ title: 'Cassandra (CQL) p99 latency', series: [{ name: 'p99', slot: 1, points: r.series.cqlP99 }], xLabel: 's', yLabel: 'ms', shadeTo: w })
        h += lineChart({ title: 'Indexer lag p99 (write to searchable)', series: [{ name: 'p99', slot: 1, points: r.series.lagP99 }], xLabel: 's', yLabel: 'ms', shadeTo: w })
        h += `</div>`
    }
    if (r.server) {
        const s = r.server
        h += table(
            ['CQL / req', 'Search / req', 'NATS / req', 'CQL p50 ms', 'CQL p99 ms', 'Search p99 ms', 'NATS p99 ms', 'Index lag p50 / p99 ms', 'Indexed docs', 'Index failures', '5xx'],
            [[fmt(s.cqlPerReq, 2), fmt(s.solrPerReq, 2), fmt(s.natsPerReq, 2), fmt(s.cqlP50, 2), fmt(s.cqlP99, 2), fmt(s.solrP99), fmt(s.natsP99, 2), `${fmt(s.lagP50, 0)} / ${fmt(s.lagP99, 0)}`, fmt(s.indexed, 0), fmt(s.indexFailures, 0), fmt(s.http5xx, 0)]],
            'num',
        )
        h += `<p class="muted">Server side, from Prometheus over the measure window. Histogram percentiles are estimates from bucket boundaries.</p>`
    }
    return h + `</section>`
}

function sweepSection(runs) {
    const byMix = {}
    for (const r of runs) (byMix[r.meta.mix] ||= []).push(r)
    let h = ''
    for (const [mix, rs] of Object.entries(byMix)) {
        rs.sort((a, b) => a.meta.rate - b.meta.rate)
        const pts = (f) => rs.filter((r) => r.all).map((r) => [r.achieved, r.all[f]])
        h += `<section><h3>Saturation: ${esc(mix)}</h3>`
        h += `<p class="muted">Each point is one run at a fixed target rate. Where p99 turns upward is the safe operating limit; where achieved falls below target, or requests are dropped, the system is past saturation.</p>`
        h += `<div class="grid2">`
        h += lineChart({
            title: 'Latency vs. throughput',
            xLabel: 'achieved requests/s',
            yLabel: 'ms',
            markers: true,
            series: [
                { name: 'p50', slot: 1, points: pts('med') },
                { name: 'p99', slot: 2, points: pts('p(99)') },
                { name: 'p99.9', slot: 3, points: pts('p(99.9)') },
            ],
        })
        h += `<div>${table(
            ['Target /s', 'Achieved /s', 'Dropped', 'Errors', 'p50', 'p99', 'p99.9', 'CQL p99', 'Index lag p99'],
            rs.map((r) => [fmt(r.meta.rate, 0), fmt(r.achieved), fmt(r.dropped, 0), pct(r.errors), fmt(r.all && r.all.med), fmt(r.all && r.all['p(99)']), fmt(r.all && r.all['p(99.9)']), fmt(r.server && r.server.cqlP99, 2), fmt(r.server && r.server.lagP99, 0)]),
            'num',
        )}<p class="muted">Latencies in ms.</p></div></div></section>`
    }
    return h
}

function opcostSection(runs) {
    const rows = runs
        .map((r) => ({ op: r.meta.mix.replace(/^only:/, ''), r }))
        .sort((a, b) => OPS_ORDER.indexOf(a.op) - OPS_ORDER.indexOf(b.op))
    let h = `<section><h3>Cost of one request, by operation</h3>`
    h += `<p class="muted">Each operation run alone at ${fmt(runs[0].meta.rate, 0)} requests/s, so every backend call during the run belongs to it. Background work (the indexer, activity fan-out) counts toward the request that caused it.</p>`
    h += `<div class="grid2">`
    if (rows.some((x) => x.r.server && x.r.server.cqlPerReq != null)) {
        h += barChart({
            title: 'Cassandra statements per API request',
            unit: 'CQL statements',
            series: [{ name: 'CQL / req', slot: 1 }],
            rows: rows.map((x) => ({ label: x.op, values: [x.r.server && x.r.server.cqlPerReq] })),
        })
    }
    h += `<div>${table(
        ['Operation', 'p50 ms', 'p99 ms', 'CQL / req', 'Search / req', 'NATS / req', 'Errors'],
        rows.map(({ op, r }) => [op, fmt(r.all && r.all.med), fmt(r.all && r.all['p(99)']), fmt(r.server && r.server.cqlPerReq, 2), fmt(r.server && r.server.solrPerReq, 2), fmt(r.server && r.server.natsPerReq, 2), pct(r.errors)]),
        'num',
    )}</div></div></section>`
    return h
}

function baselineSection(base, opcost) {
    let h = `<section><h3>Raw Cassandra baseline</h3>`
    h += `<p class="muted">cassandra-stress on the same cluster, in its own keyspace, with no Losergrid in front. This is the floor: Losergrid adds HTTP, JSON, auth and several CQL statements per request on top.</p>`
    h += table(
        ['cassandra-stress', 'ops/s', 'mean ms', 'p50 ms', 'p99 ms', 'p99.9 ms', 'max ms'],
        base.map((b) => [b.mode, fmt(b.rate, 0), fmt(b.mean, 2), fmt(b.p50, 2), fmt(b.p99, 2), fmt(b.p999, 2), fmt(b.max, 1)]),
        'num',
    )
    const op = (name) => opcost.find((r) => r.meta.mix === `only:${name}`)
    const pairs = [
        ['read', 'get', 'GET entity by name'],
        ['write', 'create', 'POST new entity'],
    ]
    const rows = pairs
        .map(([mode, opName, label]) => {
            const b = base.find((x) => x.mode === mode)
            const r = op(opName)
            if (!b || !r || !r.all) return null
            return [label, `${mode}`, fmt(b.p50, 2), fmt(r.all.med, 2), fmt(r.all.med - b.p50, 2), fmt(b.p99, 2), fmt(r.all['p(99)'], 2), fmt(r.server && r.server.cqlPerReq, 2)]
        })
        .filter(Boolean)
    if (rows.length) {
        h += `<h4>Losergrid overhead</h4>`
        h += table(['Losergrid operation', 'vs. stress', 'Cassandra p50', 'Losergrid p50', 'Added p50', 'Cassandra p99', 'Losergrid p99', 'CQL / req'], rows, 'num')
        h += `<p class="muted">Milliseconds. The two tools run at different loads; compare shapes, not single digits.</p>`
    }
    return h + `</section>`
}

function partitionSection(hists) {
    let h = `<section><h3>Partition sizes</h3><p class="muted">From <code>nodetool tablehistograms</code> on one node after the runs. Cassandra works best with partitions well under 100 MiB; watch the Max column for <code>collection_members</code> (16 buckets per collection) and <code>feed_entries</code> (one partition per feed).</p>`
    h += table(
        ['Table', 'Size p50', 'p95', 'p99', 'Max', 'Cells p50', 'Cells p99', 'Cells max', 'SSTables per read p99'],
        hists.map(({ table: t, rows: r }) => [
            `<code>${esc(t)}</code>`,
            bytes(r['50%'] && r['50%'].size),
            bytes(r['95%'] && r['95%'].size),
            bytes(r['99%'] && r['99%'].size),
            bytes(r.Max && r.Max.size),
            fmt(r['50%'] && r['50%'].cells, 0),
            fmt(r['99%'] && r['99%'].cells, 0),
            fmt(r.Max && r.Max.cells, 0),
            fmt(r['99%'] && r['99%'].sstables, 0),
        ]),
        'num',
    )
    return h + `</section>`
}

// ---------------------------------------------------------------- page

const CSS = `
.viz-root{color-scheme:light;--surface-1:#fff;--surface-2:#f6f7f9;--text-primary:#191919;--text-secondary:#666;--grid:#e6e6e6;--axis:#bdbdbd;--shade:#f1f1f1;--series-1:#257de0;--series-2:#f47230;--series-3:#00b894;--accent:#0a77ab}
@media (prefers-color-scheme:dark){:root:where(:not([data-theme="light"])) .viz-root{color-scheme:dark;--surface-1:#191919;--surface-2:#222;--text-primary:#efefef;--text-secondary:#9c9c9c;--grid:#2e2e2e;--axis:#555;--shade:#242424;--series-1:#338ced;--series-2:#e76624;--series-3:#00a888;--accent:#4fb3e0}}
*{box-sizing:border-box}body{margin:0}
.viz-root{background:var(--surface-1);color:var(--text-primary);font:14px/1.5 system-ui,-apple-system,"Segoe UI",sans-serif;min-height:100vh}
main{max-width:1180px;margin:0 auto;padding:24px 24px 64px}
h1{font-size:26px;margin:0 0 4px}h2{font-size:20px;margin:40px 0 8px;padding-top:8px;border-top:1px solid var(--grid)}h3{font-size:16px;margin:28px 0 6px}h4{margin:18px 0 6px}
a{color:var(--accent)}code{font:12.5px ui-monospace,SFMono-Regular,Menlo,monospace}
.muted{color:var(--text-secondary);font-size:13px;margin:4px 0 10px}
.grid2{display:grid;grid-template-columns:repeat(auto-fit,minmax(480px,1fr));gap:18px 28px;align-items:start;margin:8px 0}
table{border-collapse:collapse;font-size:13px;margin:6px 0;width:100%}
th,td{padding:5px 8px;border-bottom:1px solid var(--grid);text-align:left;white-space:nowrap}
th{color:var(--text-secondary);font-weight:600}
table.num td:not(:first-child),table.num th:not(:first-child){text-align:right;font-variant-numeric:tabular-nums}
.overflow,.grid2>div{overflow-x:auto;min-width:0}
figure.chart{margin:0;background:var(--surface-2);border-radius:8px;padding:10px 12px}
figcaption{font-weight:600;font-size:13px;margin-bottom:4px}
svg{width:100%;height:auto;display:block}
.grid{stroke:var(--grid);stroke-width:1}.axis{stroke:var(--axis);stroke-width:1}
.tick,.value,.label,.axis-label{fill:var(--text-secondary);font-size:11px}.label{fill:var(--text-primary)}
.shade{fill:var(--shade)}
.line{fill:none;stroke-width:2;stroke-linejoin:round;stroke-linecap:round}
.line.s1{stroke:var(--series-1)}.line.s2{stroke:var(--series-2)}.line.s3{stroke:var(--series-3)}
.dot{stroke:var(--surface-2);stroke-width:2}.dot.s1,.bar.s1,.sw.s1{fill:var(--series-1);background:var(--series-1)}.dot.s2,.bar.s2,.sw.s2{fill:var(--series-2);background:var(--series-2)}.dot.s3,.bar.s3,.sw.s3{fill:var(--series-3);background:var(--series-3)}
.hit{fill:transparent}.hit:hover{fill:var(--text-secondary);fill-opacity:.25}
.legend{display:flex;gap:14px;font-size:12px;color:var(--text-secondary);margin-bottom:4px}.legend span{display:inline-flex;align-items:center;gap:5px}.sw{display:inline-block;width:10px;height:10px;border-radius:2px}
`

async function main() {
    const runs = loadRuns()
    if (!runs.length) throw new Error(`no runs (meta.json + summary.json) in ${dir}`)
    for (const r of runs) {
        r.server = await serverStats(r)
        if (r.kind === 'run') r.series = await series(r)
    }
    if (!promOk) for (const r of runs) (r.server = null), (r.series = null)
    const base = loadBaseline()
    const hists = loadHistograms()
    const env = exists(path.join(dir, 'environment.md')) ? fs.readFileSync(path.join(dir, 'environment.md'), 'utf8') : ''
    const t = runs[0].meta.tenant
    const k6v = runs.find((r) => r.k6version)?.k6version

    let body = `<h1>Losergrid performance report</h1>`
    body += `<p class="muted">Session <code>${esc(path.basename(dir))}</code> · generated ${esc(new Date().toISOString().slice(0, 16).replace('T', ' '))} UTC · data set ${fmt(t.restaurants, 0)} restaurants, ${fmt(t.users, 0)} users in <code>${esc(t.org)}/${esc(t.app)}</code> · key skew ${esc(runs[0].meta.skew)} · k6 ${esc(k6v || '?')}${promOk ? '' : ' · <b>server metrics unavailable</b>'}</p>`
    body += `<p class="muted">Load is an open model: k6 starts requests at the target rate whatever the server does, so slow responses show up as latency and dropped requests instead of being hidden (no coordinated omission). Only the measure phase counts; the warm-up does not.</p>`
    if (env) body += `<h2>Environment</h2><pre>${esc(env)}</pre>`
    body += `<h2>All runs</h2><div class="overflow">${summaryTable(runs)}</div>`

    const sweeps = runs.filter((r) => r.kind === 'sweep')
    if (sweeps.length) body += `<h2>Saturation</h2>${sweepSection(sweeps)}`
    const opcost = runs.filter((r) => r.kind === 'opcost')
    if (opcost.length) body += `<h2>Cost per operation</h2>${opcostSection(opcost)}`
    if (base.length) body += `<h2>Baseline</h2>${baselineSection(base, opcost)}`
    const plain = runs.filter((r) => r.kind === 'run')
    if (plain.length) body += `<h2>Workload runs</h2>${plain.map(runSection).join('')}`
    if (hists.length) body += `<h2>Cassandra</h2>${partitionSection(hists)}`

    const html = `<!DOCTYPE html><html lang="en"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1"><title>Losergrid performance report · ${esc(path.basename(dir))}</title><style>${CSS}</style></head><body><div class="viz-root"><main>${body}</main></div></body></html>`
    const out = path.join(dir, 'report.html')
    fs.writeFileSync(out, html)
    fs.writeFileSync(
        path.join(dir, 'report.json'),
        JSON.stringify({ runs: runs.map(({ series: _s, ...r }) => r), baseline: base, partitions: hists }, null, 1),
    )
    console.log(`wrote ${out}`)
}

main().catch((e) => {
    console.error(e.message)
    process.exit(1)
})
