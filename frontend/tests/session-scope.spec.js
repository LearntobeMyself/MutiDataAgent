import { expect, test } from '@playwright/test'

test('提问页说明会话只在当前服务进程内有效', async ({ page }) => {
  await page.goto('/')
  await expect(page.getByTestId('session-scope')).toContainText('会话只在当前服务进程内有效')
  await expect(page.getByTestId('session-scope')).toContainText('服务重启后会清空')
  await expect(page.getByTestId('session-scope')).toContainText('空闲 30 分钟')
  await expect(page.getByTestId('session-scope')).toContainText('Redis 不保存会话')
})
