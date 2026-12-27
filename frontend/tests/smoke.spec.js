import { expect, test } from '@playwright/test'

test.describe.configure({ mode: 'serial' })

async function openAsk(page) {
  await page.goto('/')
  await expect(page.getByRole('heading', { name: '智能问答' })).toBeVisible()
  const health = await page.request.get('/api/health')
  expect(health.ok(), 'Vite 代理应能访问 Spring /api/health').toBeTruthy()
  expect(await health.text()).toContain('"status":"UP"')
}

async function runAndWait(page, name, result) {
  await page.getByRole('button', { name }).click()
  await expect(result.or(page.getByTestId('ask-error'))).toBeVisible({ timeout: 180000 })
  if (await page.getByTestId('ask-error').isVisible()) {
    throw new Error(await page.getByTestId('ask-error').innerText())
  }
}

test('提问能返回艺术家人数', async ({ page }) => {
  await openAsk(page)
  await runAndWait(page, /单表问数/, page.getByTestId('answer'))
  await expect(page.getByTestId('answer')).toContainText(/275/)
  await expect(page.getByTestId('evidence-sql')).toBeVisible()
})

test('澄清第二轮后能继续作答', async ({ page }) => {
  await openAsk(page)
  await runAndWait(page, /澄清/, page.getByTestId('clarify'))
  await expect(page.getByTestId('clarify')).toContainText('时间')
  await page.getByPlaceholder(/请补充/).fill('全部发票总额，2024年相对2023年，增长率等于两年总额之差除以2023年总额')
  await page.getByTestId('ask-submit').click()
  await expect(page.getByTestId('clarify')).toHaveCount(0, { timeout: 180000 })
  await expect(page.getByTestId('answer')).not.toHaveText('无')
})

test('跨源同时展示 SQL 和文档证据', async ({ page }) => {
  await openAsk(page)
  await runAndWait(page, /跨源/, page.getByTestId('evidence-sql'))
  await expect(page.getByTestId('evidence-rag')).toBeVisible()
  await expect(page.getByTestId('answer')).not.toHaveText('无')
})

test('危险 SQL 被拒绝且提示未改库', async ({ page }) => {
  await openAsk(page)
  await runAndWait(page, /安全拦截/, page.getByTestId('reject-alert'))
  await expect(page.getByTestId('reject-alert')).toContainText('数据库未被修改')
})
