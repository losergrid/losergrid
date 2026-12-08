import { expect, test } from '@playwright/test'
import { logInAsOrgAdmin, openSection, rand, run } from './helpers'

test('create a user, add it to a group, and see it in the group Members tab', async ({ page }) => {
    // No hyphens in the names: the ql search tokenizes on them, so a prefix search would miss.
    const id = rand()
    const group = `grp${id}`
    const username = `user${id}`
    const password = `pw-${id}-secret`

    await logInAsOrgAdmin(page)

    // A group to add the user to.
    await openSection(page, 'Groups')
    await page.getByRole('button', { name: 'Create Group', exact: true }).click()
    const groupDialog = page.getByRole('dialog', { name: 'Create Group' })
    await groupDialog.getByLabel(/^Path/).fill(group)
    await groupDialog.getByRole('button', { name: 'Create', exact: true }).click()
    await expect(groupDialog).toBeHidden()
    await expect(page.getByRole('row', { name: new RegExp(group) })).toBeVisible()

    // The user.
    await openSection(page, 'Users')
    await page.getByRole('button', { name: 'Create User', exact: true }).click()
    const userDialog = page.getByRole('dialog', { name: 'Create User' })
    await userDialog.getByLabel(/^Username/).fill(username)
    await userDialog.getByLabel(/^Password \*$/).fill(password)
    await userDialog.getByLabel(/^Confirm password/).fill(password)
    await userDialog.getByRole('button', { name: 'Create', exact: true }).click()
    await expect(userDialog).toBeHidden()

    await page.getByRole('row', { name: new RegExp(username) }).click()
    await expect(page.getByRole('heading', { level: 1, name: username })).toBeVisible()

    // Add the user to the group from the user's Groups tab.
    await page.getByRole('tab', { name: 'Groups', exact: true }).click()
    await page.getByRole('button', { name: 'Add group', exact: true }).click()
    // The group search runs on the index, which lags the write by a few seconds: retry the search.
    const filter = page.getByLabel('Filter groups')
    const option = page
        .getByRole('listbox', { name: 'Available groups' })
        .getByRole('button', { name: group, exact: true })
    await expect(async () => {
        await filter.fill('')
        await filter.fill(group)
        await expect(option).toBeVisible({ timeout: 3_000 })
    }).toPass({ timeout: 30_000 })
    await option.click()
    await expect(page.getByRole('link', { name: group, exact: true })).toBeVisible()

    // The group's Members tab lists the user.
    await openSection(page, 'Groups')
    await page.getByRole('row', { name: new RegExp(group) }).click()
    await expect(page).toHaveURL(new RegExp(`/portal/${run.org}/${run.app}/groups/`))
    await page.getByRole('tab', { name: 'Members', exact: true }).click()
    await expect(page.getByRole('link', { name: username, exact: true })).toBeVisible()
})
