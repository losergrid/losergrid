import { expect, test } from '@playwright/test'
import { logInAsOrgAdmin, openSection } from './helpers'

test('the shell prints a 200 response for get /users', async ({ page }) => {
    await logInAsOrgAdmin(page)
    await openSection(page, 'Shell')

    const command = page.getByRole('textbox', { name: 'Shell command' })
    await command.fill('get /users')
    await command.press('Enter')

    // The output shows the status line, for example "200 OK", under the echoed command.
    await expect(page.getByTestId('shell-output')).toContainText('200 OK')
})
