import { chromium } from 'playwright'
import path from 'node:path'

const out = path.resolve('..', 'submission', 'assets', 'screenshots', 'documents.png')
const browser = await chromium.launch({ headless: true })
const page = await browser.newPage({ viewport: { width: 1280, height: 900 } })
await page.goto('http://127.0.0.1:5173/')
await page.getByRole('button', { name: '文档入库' }).click()
await page.getByTestId('document-list').waitFor()
await page.getByText('jing-ye-si.png').waitFor()
await page.screenshot({ path: out, fullPage: true })
console.log('saved documents.png')
await browser.close()
