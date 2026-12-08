import { expect, test } from '@playwright/test'
import { logInAsOrgAdmin, openSection, rand, run } from './helpers'

test('create a role, add a permission, toggle DELETE, and it persists after reload', async ({
    page,
}) => {
    const role = `role-${rand()}`
    const path = '/things/**'

    await logInAsOrgAdmin(page)
    await openSection(page, 'Roles')
    await page.getByRole('button', { name: 'Create Role', exact: true }).click()
    const createDialog = page.getByRole('dialog', { name: 'Create Role' })
    await createDialog.getByLabel('Name').fill(role)
    await createDialog.getByRole('button', { name: 'Create', exact: true }).click()
    await expect(createDialog).toBeHidden()

    await page.getByRole('row', { name: new RegExp(role) }).click()
    await expect(page).toHaveURL(new RegExp(`/portal/${run.org}/${run.app}/roles/${role}`))
    await expect(page.getByRole('heading', { level: 1, name: role })).toBeVisible()

    // Settings is the default tab. Add get,post on the path.
    await page.getByRole('button', { name: 'Add Permission', exact: true }).click()
    const addDialog = page.getByRole('dialog', { name: 'Add Permission' })
    await addDialog.getByLabel('Path').fill(path)
    await addDialog.getByLabel('POST', { exact: true }).check()
    await expect(addDialog.getByTestId('permission-preview')).toHaveText('get,post:/things/**')
    await addDialog.getByRole('button', { name: 'Add', exact: true }).click()
    await expect(addDialog).toBeHidden()

    // The table reflects the server state after the save, so click and then wait for the new state
    // (Playwright's check() expects the state to change at once, which it does not here).
    const deleteBox = page.getByRole('checkbox', { name: `DELETE ${path}` })
    await expect(page.getByRole('cell', { name: path, exact: true })).toBeVisible()
    await deleteBox.click()
    await expect(deleteBox).toBeChecked()

    await page.reload()
    await expect(page.getByRole('checkbox', { name: `GET ${path}` })).toBeChecked()
    await expect(page.getByRole('checkbox', { name: `POST ${path}` })).toBeChecked()
    await expect(page.getByRole('checkbox', { name: `DELETE ${path}` })).toBeChecked()
    await expect(page.getByRole('checkbox', { name: `PUT ${path}` })).not.toBeChecked()
})

test('built-in roles cannot be deleted', async ({ page }) => {
    await logInAsOrgAdmin(page)
    await openSection(page, 'Roles')

    const builtIn = page
        .getByRole('row')
        .filter({ has: page.getByText('built-in', { exact: true }) })
    await expect(builtIn).toHaveCount(3)
    for (const row of await builtIn.all()) {
        await row.getByRole('checkbox', { name: 'Select row' }).check()
    }
    await expect(page.getByRole('checkbox', { name: 'Select row', checked: true })).toHaveCount(3)
    await expect(page.getByRole('button', { name: /^Delete \d+$/ })).toHaveCount(0)
})
