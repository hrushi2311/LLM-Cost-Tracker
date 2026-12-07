import { expect, test, type Page } from '@playwright/test'

const password = process.env.TRACKER_ADMIN_PASSWORD ?? ''
const projectName = process.env.PROJECT_NAME ?? 'demo'
const shotDir = process.env.SCREENSHOT_DIR

async function shot(page: Page, name: string) {
  if (shotDir) {
    await page.waitForTimeout(400) // let the chart finish its first paint
    await page.screenshot({ path: `${shotDir}/${name}.png`, fullPage: true })
  }
}

test('signs in and opens each screen', async ({ page }) => {
  expect(password, 'set TRACKER_ADMIN_PASSWORD').not.toBe('')

  // Login
  await page.goto('/')
  await expect(page.getByRole('heading', { name: 'Sign in' })).toBeVisible()
  await shot(page, '1-login')
  await page.getByLabel('Password').fill('not-the-password')
  await page.getByRole('button', { name: 'Sign in' }).click()
  await expect(page.getByRole('alert')).toHaveText('Wrong password.')
  await page.getByLabel('Password').fill(password)
  await page.getByRole('button', { name: 'Sign in' }).click()

  // Overview of the seeded project
  await expect(page.getByRole('heading', { name: 'Overview' })).toBeVisible()
  await page.getByLabel('Project', { exact: true }).selectOption({ label: projectName })
  await expect(page.getByText('Total cost')).toBeVisible()
  const kpis = page.getByRole('region', { name: 'Key figures' })
  await expect(kpis.getByText('Errors', { exact: true })).toBeVisible()
  await expect(kpis.getByText('Incomplete', { exact: true })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Daily cost by agent' })).toBeVisible()
  await expect(page.locator('canvas')).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Cost by model' })).toBeVisible()
  await expect(page.getByText('Proxy healthy')).toBeVisible()
  await shot(page, '2-overview')
  const nav = page.getByRole('navigation', { name: 'Main' })

  // Prices (milestone 8 acceptance): the demo's made-up model has no price. Overview links it to Settings, where it
  // is highlighted; adding its price and recomputing fills in the cost of its old calls.
  await nav.getByRole('link', { name: 'Settings' }).click()
  await expect(page.getByRole('heading', { name: 'Settings', level: 1 })).toBeVisible()
  const unpriced = page.getByRole('region', { name: /Unpriced models/ })
  await expect(unpriced.getByRole('cell', { name: 'acme-preview-1', exact: true })).toBeVisible()
  await expect(page.getByRole('cell', { name: 'claude-sonnet-5-5', exact: true }).first()).toBeVisible() // seeded prices
  await shot(page, '8-settings-unpriced')
  await nav.getByRole('link', { name: 'Overview' }).click()
  await page.getByRole('link', { name: 'unpriced · add price' }).first().click()
  await expect(page.getByRole('heading', { name: 'Add price' })).toBeVisible()
  await expect(page.getByRole('textbox', { name: 'Model', exact: true })).toHaveValue('acme-preview-1')
  await page.getByRole('textbox', { name: 'Input', exact: true }).fill('1.50')
  await page.getByRole('textbox', { name: 'Output', exact: true }).fill('6')
  await shot(page, '8b-settings-add-price')
  await page.getByRole('button', { name: 'Save price' }).click()
  await expect(page.getByRole('heading', { name: 'Add price' })).toBeHidden()
  await expect(page.getByText(/added\. Recompute to apply it to past calls/)).toBeVisible()
  await page.getByRole('button', { name: 'Recompute unpriced calls' }).click()
  await expect(page.getByText(/Done: [\d,]+ calls priced, 0 still unpriced/)).toBeVisible({ timeout: 30_000 })
  await expect(page.getByRole('progressbar', { name: 'Recompute progress' })).toHaveAttribute('aria-valuenow', '100')
  await expect(unpriced).toHaveCount(0)
  await expect(page.getByRole('row', { name: /acme-preview-1/ })).toContainText('$1.50')
  await page.getByRole('button', { name: 'Send test alert' }).click()
  await expect(page.getByText(/No webhook is configured|Delivered|Not delivered/)).toBeVisible()
  await shot(page, '8c-settings-recomputed')

  // Agents
  await nav.getByRole('link', { name: 'Agents' }).click()
  await expect(page.getByRole('heading', { name: 'Agents', level: 1 })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'How it was identified' })).toBeVisible()
  await expect(page.getByText('Fingerprint', { exact: true }).first()).toBeVisible()
  await shot(page, '3-agents')
  await page.getByRole('button', { name: 'Rename' }).click()
  await expect(page.getByRole('heading', { name: 'Rename agent' })).toBeVisible()
  await shot(page, '3b-agents-rename')
  await page.getByRole('button', { name: 'Cancel' }).first().click()

  // Budgets: a tiny enforced monthly budget is exceeded at once, so an alert fires and shows in the banner.
  await page.getByRole('button', { name: 'Set budget' }).click()
  await page.getByLabel('Limit (USD per month)').fill('0.01')
  await page.getByLabel(/Block calls once the budget is exceeded/).check()
  await page.getByRole('button', { name: 'Save budget' }).click()
  await expect(page.getByRole('heading', { name: /^Monthly budget for/ })).toBeHidden() // saved
  const banner = page.getByRole('region', { name: 'Budget alerts' })
  await expect(banner.getByText(/exceeded its \$0\.01 monthly budget/).first()).toBeVisible()
  await expect(banner.getByText(/refused with 429/).first()).toBeVisible()
  await expect(page.getByText('Blocking calls').first()).toBeVisible()
  await expect(page.getByText('Over budget: calls are refused').first()).toBeVisible()
  await shot(page, '3c-agents-budget-alert')

  // Runs
  await nav.getByRole('link', { name: 'Runs' }).click()
  await expect(page.getByRole('heading', { name: 'Recent runs' })).toBeVisible()
  await expect(page.getByRole('heading', { name: /^Run / })).toBeVisible()
  await expect(page.getByRole('heading', { name: 'Calls' })).toBeVisible()
  await shot(page, '4-runs')

  // Connect app
  await nav.getByRole('link', { name: 'Connect app' }).click()
  await expect(page.getByRole('heading', { name: 'Connect your app' })).toBeVisible()
  // The seeded project's key was shown once, at creation, in another process: no Reveal here.
  await expect(page.getByRole('button', { name: 'Reveal' })).toHaveCount(0)
  await expect(page.getByText('Keys are shown once')).toBeVisible()
  await page.getByLabel('Agent name').fill('Billing Agent')
  await expect(page.locator('pre.code').first()).toContainText('/proxy/openai/agent/billing-agent')
  await shot(page, '5-connect')

  // Phone width: the sidebar stacks above the content
  await page.setViewportSize({ width: 390, height: 844 })
  await nav.getByRole('link', { name: 'Overview' }).click()
  await expect(page.getByText('Total cost')).toBeVisible()
  await shot(page, '6-overview-phone')

  // A new project: its key is shown once, and Overview shows the Connect steps instead of empty charts
  await page.setViewportSize({ width: 1440, height: 1000 })
  await page.getByLabel('Project', { exact: true }).selectOption({ label: '+ New project…' })
  await expect(page.getByRole('heading', { name: /project/i, level: 1 })).toBeVisible()
  await page.getByLabel('Project name').fill(`e2e-${Date.now()}`)
  await page.getByRole('button', { name: 'Create project' }).click()
  await expect(page.getByRole('heading', { name: 'Connect your app' })).toBeVisible()
  await expect(page.getByText('Copy this key now')).toBeVisible()
  await page.getByRole('button', { name: 'Reveal' }).click()
  await expect(page.getByLabel('Project key', { exact: true })).toContainText(/^trk_[0-9A-Za-z]{40,}$/)
  await nav.getByRole('link', { name: 'Overview' }).click()
  await expect(page.getByRole('heading', { name: 'No calls recorded yet' })).toBeVisible()
  await expect(page.locator('canvas')).toHaveCount(0)
  await shot(page, '7-new-project-empty')
})
