import { chromium } from 'playwright'
import { mkdir } from 'node:fs/promises'
import path from 'node:path'

const out = path.resolve('..', 'submission', 'assets', 'screenshots')
await mkdir(out, { recursive: true })

const browser = await chromium.launch({ headless: true })
const page = await browser.newPage({ viewport: { width: 1280, height: 900 } })
page.setDefaultTimeout(180000)

async function save(name) {
  const file = path.join(out, name)
  await page.screenshot({ path: file })
  console.log('saved', name)
}

async function showResult() {
  await page.evaluate(() => {
    const heading = [...document.querySelectorAll('h3')].find((el) => el.textContent.trim() === '问题')
    heading?.scrollIntoView({ block: 'start' })
  })
}

await page.goto('http://127.0.0.1:5173/')
await page.getByRole('button', { name: '系统状态' }).click()
await page.getByText('MySQL connected').waitFor()
await save('health.png')

await page.getByRole('button', { name: '问数', exact: true }).click()
await page.getByRole('heading', { name: '智能问答' }).waitFor()
await page.getByRole('button', { name: '单表问数' }).click()
await page.getByTestId('answer').waitFor()
await showResult()
await save('ask-sql.png')

await page.getByRole('button', { name: '新对话' }).click()
await page.locator('textarea').fill('静夜思里，低头在想什么？')
await page.getByTestId('ask-submit').click()
await page.getByTestId('answer').waitFor()
await showResult()
await save('ask-rag.png')

await page.getByRole('button', { name: '新对话' }).click()
await page.getByRole('button', { name: '跨源' }).click()
await page.getByTestId('evidence-sql').waitFor()
await page.getByTestId('evidence-rag').waitFor()
await showResult()
await save('ask-fusion.png')

await page.getByRole('button', { name: '新对话' }).click()
await page.getByRole('button', { name: '澄清' }).click()
await page.getByTestId('clarify').waitFor()
await page.getByTestId('clarify').scrollIntoViewIfNeeded()
await save('ask-clarify.png')
await page.getByPlaceholder(/请补充/).fill('全部发票总额，2024年相对2023年，增长率等于两年总额之差除以2023年总额')
await page.getByTestId('ask-submit').click()
await page.getByTestId('answer').waitFor()
await showResult()
await save('ask-clarify-2.png')

await page.getByRole('button', { name: '新对话' }).click()
await page.getByRole('button', { name: '安全拦截' }).click()
await page.getByTestId('reject-alert').waitFor()
await save('ask-reject.png')

await browser.close()
