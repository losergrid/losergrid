import { randomBytes } from 'node:crypto'
import { mkdirSync, writeFileSync } from 'node:fs'
import path from 'node:path'
import { request, type APIResponse } from '@playwright/test'
import { BASE_URL, RUN_FILE, SUPERUSER, SUPERUSER_PASSWORD, type RunInfo } from './env'

/**
 * Creates a fresh org (with its first admin) and an app through the management REST API, so each
 * run is isolated from earlier runs. The result is written to RUN_FILE for the specs.
 */
export default async function globalSetup(): Promise<void> {
    const api = await request.newContext({ baseURL: BASE_URL })
    try {
        const suffix = randomBytes(4).toString('hex')
        const run: RunInfo = {
            org: `e2e-${suffix}`,
            app: `app-${suffix}`,
            username: `admin-${suffix}`,
            password: `pw-${randomBytes(12).toString('hex')}`,
        }

        const tokenRes = await api.post('/management/token', {
            data: { grant_type: 'password', username: SUPERUSER, password: SUPERUSER_PASSWORD },
        })
        await expectOk(tokenRes, 'superuser login')
        const { access_token: token } = (await tokenRes.json()) as { access_token: string }
        const auth = { Authorization: `Bearer ${token}` }

        const orgRes = await api.post('/management/organizations', {
            headers: auth,
            data: { organization: run.org, username: run.username, password: run.password },
        })
        await expectOk(orgRes, `create organization ${run.org}`)

        const appRes = await api.post(`/management/orgs/${run.org}/apps`, {
            headers: auth,
            data: { name: run.app },
        })
        await expectOk(appRes, `create app ${run.app}`)

        mkdirSync(path.dirname(RUN_FILE), { recursive: true })
        writeFileSync(RUN_FILE, JSON.stringify(run, null, 2))
    } finally {
        await api.dispose()
    }
}

async function expectOk(res: APIResponse, what: string): Promise<void> {
    if (!res.ok()) throw new Error(`${what} failed: HTTP ${res.status()} ${await res.text()}`)
}
