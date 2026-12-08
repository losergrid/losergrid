import { expect, test } from '@playwright/test'
import { logIn, logInAsOrgAdmin, run } from './helpers'

test.describe('login', () => {
    test('a wrong password shows an error and stays on the login page', async ({ page }) => {
        await logIn(page, run.username, 'not-the-password')
        await expect(page.getByRole('alert')).toBeVisible()
        await expect(page).toHaveURL(/\/portal\/login$/)
        await expect(page.getByRole('button', { name: 'Log in' })).toBeVisible()
    })

    test('a correct login lands on Org Administration', async ({ page }) => {
        await logInAsOrgAdmin(page)
        await expect(page.getByRole('link', { name: run.app, exact: true })).toBeVisible()
    })

    test('logout returns to the login page', async ({ page }) => {
        await logInAsOrgAdmin(page)
        await page.getByRole('button', { name: 'Log out' }).click()
        await expect(page.getByRole('heading', { name: 'Losergrid Admin Portal' })).toBeVisible()
        await expect(page.getByLabel('Username')).toBeVisible()
    })
})
