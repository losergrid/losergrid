import { expect, test } from '@playwright/test'
import { logInAsOrgAdmin, run } from './helpers'

test('loading the Data page by its URL after login works', async ({ page }) => {
    await logInAsOrgAdmin(page)

    await page.goto(`/portal/${run.org}/${run.app}/data`)

    await expect(page).toHaveURL(new RegExp(`/portal/${run.org}/${run.app}/data$`))
    await expect(page.getByRole('heading', { level: 1, name: 'Data' })).toBeVisible()
    await expect(page.getByRole('heading', { name: 'Collections' })).toBeVisible()
})
