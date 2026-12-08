import { expect, test } from '@playwright/test'
import { logInAsOrgAdmin, openSection, rand, run, setJson } from './helpers'

test('create a collection, query it, edit the entity, reload, delete it', async ({ page }) => {
    const id = rand()
    const collection = `widgets${id}`
    const name = `widget-${id}`
    const edited = `${name}-edited`
    const table = page.getByRole('table')

    await logInAsOrgAdmin(page)
    await openSection(page, 'Data')

    // Create the collection with its first entity.
    await page.getByRole('button', { name: 'Create', exact: true }).click()
    const createDialog = page.getByRole('dialog', { name: 'Create Collection' })
    await createDialog.getByLabel('Collection name').fill(collection)
    // The dialog has two textboxes: the name input, then the JSON editor (rendered last).
    await setJson(createDialog.getByRole('textbox').last(), JSON.stringify({ name, price: 12 }))
    await createDialog.getByRole('button', { name: 'Create', exact: true }).click()
    await expect(createDialog).toBeHidden()
    await expect(table.getByText(name)).toBeVisible()

    // Query with ql. Solr indexes new entities asynchronously, so run the query until it hits.
    await page.getByLabel('Query (ql)').fill(`select * where name = '${name}'`)
    await expect(async () => {
        await page.getByRole('button', { name: 'Run', exact: true }).click()
        await expect(table.getByText(name)).toBeVisible({ timeout: 2_000 })
    }).toPass({ timeout: 30_000 })

    // Open the entity, change its JSON, save, and check the change after a reload.
    await page
        .getByRole('row', { name: new RegExp(name) })
        .getByRole('link')
        .first()
        .click()
    await expect(page).toHaveURL(new RegExp(`/portal/${run.org}/${run.app}/data/${collection}/`))
    const properties = page
        .locator('section')
        .filter({ has: page.getByRole('heading', { name: 'Properties' }) })
    const editor = properties.getByRole('textbox')
    await setJson(editor, JSON.stringify({ name: edited, price: 13 }))
    await page.getByRole('button', { name: 'Save', exact: true }).click()
    await expect(page.getByRole('button', { name: 'Save', exact: true })).toBeDisabled()

    await page.reload()
    await expect(page.getByRole('heading', { name: new RegExp(edited) })).toBeVisible()
    await expect(editor).toContainText(edited)

    // Delete the entity from its page; the collection is then empty.
    await page.getByRole('button', { name: 'Delete', exact: true }).click()
    await page.getByRole('alertdialog').getByRole('button', { name: 'Delete', exact: true }).click()
    await expect(page).toHaveURL(new RegExp(`/portal/${run.org}/${run.app}/data`))
    await expect(page.getByText('No entities match')).toBeVisible()
})
