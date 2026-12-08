import { expect, test } from '@playwright/test'
import { logInAsOrgAdmin, openSection, rand, run } from './helpers'

test('the app is listed on Org Administration', async ({ page }) => {
    await logInAsOrgAdmin(page)
    await expect(page.getByRole('heading', { name: 'Applications' })).toBeVisible()
    await expect(page.getByRole('link', { name: run.app, exact: true })).toBeVisible()
})

test('Add New App creates an app that appears in the sidebar selector', async ({ page }) => {
    await logInAsOrgAdmin(page)
    const app = `app-new-${rand()}`

    await page.getByRole('complementary').getByRole('button', { name: 'Add New App' }).click()
    const dialog = page.getByRole('dialog', { name: 'Add New App' })
    await dialog.getByLabel('App name').fill(app)
    await dialog.getByRole('button', { name: 'Create', exact: true }).click()

    await expect(page.getByRole('heading', { name: 'App Overview' })).toBeVisible()
    await expect(page.getByRole('combobox', { name: 'Application' })).toContainText(app)

    await page.getByRole('combobox', { name: 'Application' }).click()
    await expect(page.getByRole('option', { name: app, exact: true })).toBeVisible()
    await page.keyboard.press('Escape')
})

const sidebarLinks = [
    { label: 'Users', path: 'users' },
    { label: 'Groups', path: 'groups' },
    { label: 'Roles', path: 'roles' },
    { label: 'Data', path: 'data' },
    { label: 'Activities', path: 'activities' },
    { label: 'Shell', path: 'shell' },
    { label: 'App Overview', path: 'overview' },
]

for (const { label, path } of sidebarLinks) {
    test(`the sidebar link "${label}" navigates to its page`, async ({ page }) => {
        await logInAsOrgAdmin(page)
        await page
            .getByRole('navigation', { name: 'Main' })
            .getByRole('link', { name: label, exact: true })
            .click()
        await expect(page).toHaveURL(new RegExp(`/portal/${run.org}/${run.app}/${path}`))
        await expect(page.getByRole('heading', { level: 1, name: label })).toBeVisible()
    })
}

test('the sidebar link "Org Administration" returns to the org page', async ({ page }) => {
    await logInAsOrgAdmin(page)
    await openSection(page, 'Data')
    await page
        .getByRole('navigation', { name: 'Main' })
        .getByRole('link', { name: 'Org Administration', exact: true })
        .click()
    await expect(page.getByRole('heading', { name: 'Org Administration' })).toBeVisible()
})
