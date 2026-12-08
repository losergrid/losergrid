import { readFileSync } from 'node:fs'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

/** Shared settings for the Playwright run. Read from the environment, with local defaults. */
export const BASE_URL = process.env.E2E_BASE_URL ?? 'http://localhost:8080'
export const SUPERUSER = process.env.E2E_USER ?? 'superuser'
export const SUPERUSER_PASSWORD = process.env.E2E_PASSWORD ?? 'superuser'

/** Where global setup writes the org, app and admin it created for this run (git-ignored). */
export const RUN_FILE = path.join(path.dirname(fileURLToPath(import.meta.url)), '.run', 'run.json')

/** What global setup created: one org with its first admin, and one app. */
export interface RunInfo {
    org: string
    app: string
    username: string
    password: string
}

/** Read the run written by global setup. Call it from specs, never at config load. */
export function readRun(): RunInfo {
    return JSON.parse(readFileSync(RUN_FILE, 'utf8')) as RunInfo
}
