import { expect, test } from '@playwright/test'

test('提问页展示三种结果图样例，并写明不是文档识图', async ({ page }) => {
  await page.goto('/')
  const samples = page.getByTestId('chart-samples')
  await expect(page.getByTestId('chart-boundary')).toContainText('不是从文档图片里识别')
  await expect(samples.getByTestId('chart-sample-bar')).toContainText('柱状图样例')
  await expect(samples.getByTestId('chart-sample-bar')).toContainText('甲')
  await expect(samples.getByTestId('chart-sample-line')).toContainText('折线图样例')
  await expect(samples.getByTestId('chart-sample-line')).toContainText('四月')
  await expect(samples.getByTestId('chart-sample-pie')).toContainText('饼图样例')
  await expect(samples.getByTestId('chart-sample-pie')).toContainText('丙')
})
