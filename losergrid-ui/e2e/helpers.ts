import { expect, type Locator, type Page } from '@playwright/test'
import { readRun, type RunInfo } from './env'

/**
 * The org, app and admin that global setup created for this run. Read on first use, not at import,
 * because Playwright loads the spec files (to list tests) before global setup has run.
 */
let cachedRun: RunInfo | undefined
export const run: RunInfo = new Proxy({} as RunInfo, {
    get: (_target, key: keyof RunInfo) => (cachedRun ??= readRun())[key],
})

/** A short random suffix so each test creates names no other test uses. */
export function rand(): string {
    return Math.random().toString(36).slice(2, 8)
}

/** Log in on the login page with the given admin credentials. */
export async function logIn(
    page: Page,
    username: string = run.username,
    password: string = run.password,
): Promise<void> {
    await page.goto('/portal/login')
    await page.getByLabel('Username').fill(username)
    await page.getByLabel('Password').fill(password)
    await page.getByRole('button', { name: 'Log in' }).click()
}

/** Log in as the org admin and wait for Org Administration. */
export async function logInAsOrgAdmin(page: Page): Promise<void> {
    await logIn(page)
    await expect(page).toHaveURL(new RegExp(`/portal/${run.org}$`))
    await expect(page.getByRole('heading', { name: 'Org Administration' })).toBeVisible()
}

/** Click an item of the main sidebar menu (Users, Groups, Roles, Data, ...). */
export async function openSection(page: Page, name: string): Promise<void> {
    await page
        .getByRole('navigation', { name: 'Main' })
        .getByRole('link', { name, exact: true })
        .click()
}

/**
 * Replace the text of a CodeMirror JSON editor. The editor auto-closes brackets and quotes, so the
 * text is typed after clearing it; a typed closing bracket or quote steps over the auto-inserted one.
 */
export async function setJson(editor: Locator, json: string): Promise<void> {
    await editor.click()
    await editor.press('ControlOrMeta+a')
    await editor.press('Backspace')
    await editor.pressSequentially(json)
}
