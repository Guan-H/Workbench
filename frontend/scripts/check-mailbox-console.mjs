import assert from 'node:assert/strict'
import { createReadStream } from 'node:fs'
import { mkdir } from 'node:fs/promises'
import { createServer, request } from 'node:http'
import { extname, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright'

const apiPort = Number(process.env.MAILBOX_TEST_API_PORT)
const sitePort = Number(process.env.MAILBOX_TEST_SITE_PORT)
const webPassword = process.env.MAILBOX_TEST_WEB_PASSWORD
const credential = process.env.MAILBOX_TEST_IMAP_CREDENTIAL
const verificationLink = process.env.MAILBOX_TEST_LINK
assert.ok(apiPort > 0 && sitePort > 0 && webPassword && credential && verificationLink, 'Run from MailboxConsoleIT.')

const origin = `http://127.0.0.1:${sitePort}`
const dist = resolve(fileURLToPath(new URL('../dist/', import.meta.url)))
const screenshots = new URL('../test-results/', import.meta.url)
const contentTypes = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.webp': 'image/webp',
}
const site = createServer((incoming, response) => {
  const url = new URL(incoming.url ?? '/', origin)
  if (url.pathname.startsWith('/api/')) {
    const upstream = request({ host: '127.0.0.1', port: apiPort, path: url.pathname + url.search,
      method: incoming.method, headers: incoming.headers }, result => {
      response.writeHead(result.statusCode ?? 500, result.headers)
      result.pipe(response)
    })
    upstream.on('error', () => response.writeHead(502).end())
    incoming.pipe(upstream)
    return
  }
  const asset = resolve(dist, `.${url.pathname === '/' ? '/index.html' : url.pathname}`)
  if (!asset.startsWith(dist + sep)) {
    response.writeHead(404).end()
    return
  }
  const file = createReadStream(asset)
  file.on('error', () => response.writeHead(404).end())
  file.on('open', () => {
    response.setHeader('Content-Type', contentTypes[extname(asset)] ?? 'application/octet-stream')
    file.pipe(response)
  })
})
await new Promise((ready, reject) => site.once('error', reject).listen(sitePort, '127.0.0.1', ready))

let browser
try {
  browser = await chromium.launch({ channel: process.env.BROWSER_CHANNEL ?? 'chrome' })
  const context = await browser.newContext({
    permissions: ['clipboard-read', 'clipboard-write'],
    reducedMotion: 'reduce',
    viewport: { width: 1400, height: 860 },
  })
  const outgoing = []
  await context.route('**/*', async route => {
    const target = route.request().url()
    if (new URL(target).origin === origin) return route.continue()
    outgoing.push(target)
    // The generated message uses a reserved fixture token. Prevent actual third-party traffic.
    if (target === verificationLink) {
      return route.fulfill({ status: 200, contentType: 'text/html', body: '<h1>Local navigation fixture</h1>' })
    }
    return route.abort()
  })
  const page = await context.newPage()
  page.setDefaultTimeout(12_000)
  const errors = []
  page.on('pageerror', error => errors.push(error.message))
  await page.goto(origin)
  // Authenticate with the actual Workbench session and CSRF flow on the same origin.
  const loginStatus = await page.evaluate(async password => {
    const csrf = await fetch('/api/v1/auth/csrf').then(response => response.json())
    const login = await fetch('/api/v1/auth/login', {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', 'X-CSRF-TOKEN': csrf.token },
      body: JSON.stringify({ username: 'mailbox-it', password }),
    })
    return login.status
  }, webPassword)
  assert.equal(loginStatus, 200)
  await page.reload()
  await page.getByRole('button', { name: '邮箱控制台' }).click()
  await page.getByRole('heading', { name: '邮箱控制台' }).waitFor()

  await page.getByRole('button', { name: '添加账号' }).click()
  const addDialog = page.getByRole('dialog', { name: '添加邮箱账号' })
  await addDialog.getByRole('heading', { name: '添加邮箱账号' }).waitFor()
  const [desktopDialog, desktopInput] = await Promise.all([
    addDialog.boundingBox(), addDialog.locator('#mail-credential').boundingBox(),
  ])
  assert.ok(desktopDialog && desktopInput && desktopInput.x - desktopDialog.x >= 16)
  await mkdir(screenshots, { recursive: true })
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-add-account-desktop.png', screenshots)) })

  await page.setViewportSize({ width: 375, height: 475 })
  assert.ok(await addDialog.evaluate(dialog => {
    const form = dialog.querySelector('form')
    const header = form.querySelector('header')
    const footer = form.querySelector('footer')
    const fields = form.querySelector('.mail-account-fields')
    const headerTop = header.getBoundingClientRect().top
    const footerBottom = footer.getBoundingClientRect().bottom
    const { left, right } = form.getBoundingClientRect()
    if (headerTop < 0 || footerBottom > innerHeight || left < 0 || right > innerWidth) return false
    fields.scrollTop = fields.scrollHeight
    const fieldsScrolled = fields.scrollTop > 0 && fields.scrollWidth === fields.clientWidth
    const chromeStayedVisible = header.getBoundingClientRect().top === headerTop
      && footer.getBoundingClientRect().bottom === footerBottom
    fields.scrollTop = 0
    return fieldsScrolled && chromeStayedVisible
  }), 'Short mobile view should scroll the form fields while keeping the title and actions visible.')
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-add-account-mobile.png', screenshots)) })
  await page.setViewportSize({ width: 1400, height: 860 })

  assert.equal(await page.getByRole('checkbox', { name: '同时监听垃圾邮件' }).isChecked(), true)
  await page.locator('#mail-address').fill('browser@workbench.test')
  await page.locator('#mail-credential').fill('invalid-fixture-secret')
  await page.getByRole('button', { name: '测试并添加' }).click()
  await page.getByRole('dialog').getByText('邮箱拒绝登录。', { exact: false }).waitFor()
  await page.locator('#mail-credential').fill(credential)
  await page.getByRole('button', { name: '测试并添加' }).click()
  await page.getByText('browser@workbench.test', { exact: true }).waitFor()

  const history = page.getByRole('region', { name: '收件记录' })
  const accounts = page.getByRole('complementary', { name: '邮箱账号' })
  const codePanel = page.getByRole('region', { name: '最新验证码' })
  const [heroPosition, historyPosition, accountPosition] = await Promise.all([
    codePanel.boundingBox(), history.boundingBox(), accounts.boundingBox(),
  ])
  assert.ok(heroPosition && historyPosition && accountPosition)
  assert.ok(heroPosition.y < historyPosition.y && heroPosition.x === historyPosition.x)
  assert.ok(accountPosition.x > historyPosition.x)
  assert.ok(await history.locator('.mail-filter').evaluate(form => {
    const input = form.querySelector('input').getBoundingClientRect()
    const button = form.querySelector('button').getBoundingClientRect()
    return Math.abs(input.top - button.top) < 4 && input.right <= button.left
  }))
  const historyScroller = history.locator('.mail-history-scroll')
  assert.ok(await historyScroller.evaluate(list => list.scrollHeight > list.clientHeight))
  await historyScroller.evaluate(list => { list.scrollTop = list.scrollHeight })
  assert.ok(await history.getByText('第 1 / 2 页').isVisible())
  await accounts.getByRole('button', { name: 'alpha@workbench.test', exact: true }).click()
  await history.getByText('符合筛选的邮件', { exact: false }).waitFor()
  await accounts.getByRole('button', { name: '全部收件地址' }).click()
  await history.getByText('19 封已收取的邮件').waitFor()
  await accounts.getByRole('button', { name: '管理 browser@workbench.test' }).click()
  await page.getByRole('menuitem', { name: '编辑' }).click()
  await page.getByRole('dialog', { name: '编辑邮箱账号' }).getByRole('button', { name: '取消' }).click()

  const filter = page.getByLabel('收件地址', { exact: true })
  await filter.fill('alias@workbench.test')
  await page.getByRole('button', { name: '筛选收件地址' }).click()
  await page.getByText('1 封符合筛选的邮件').waitFor()
  const code = codePanel.locator('output[aria-label="最新验证码"]')
  await page.waitForFunction(() => document.querySelector('output')?.textContent?.trim() === '123456')
  assert.equal(await code.textContent(), '123456')
  await page.getByRole('button', { name: '复制验证码' }).click()
  assert.equal(await page.evaluate(() => navigator.clipboard.readText()), '123456')
  await page.getByRole('button', { name: '清除' }).click()
  await page.getByText('19 封已收取的邮件').waitFor()
  await page.waitForFunction(() => document.querySelector('.mail-code-digits')?.textContent?.trim() === '765432')
  assert.equal(await code.locator('span').count(), 6)
  assert.ok(await code.locator('span').first().evaluate(digit => parseFloat(getComputedStyle(digit).fontSize)) > 32)
  await page.locator('.mail-code').getByText('垃圾邮件', { exact: true }).waitFor()
  await page.getByRole('button', { name: '复制验证码' }).click()
  assert.equal(await page.evaluate(() => navigator.clipboard.readText()), '765432')
  await history.getByRole('button', { name: '复制「验证链接测试邮件」的验证码', exact: true }).click()
  assert.equal(await page.evaluate(() => navigator.clipboard.readText()), '654321')
  await codePanel.getByRole('button', { name: '查看邮件' }).click()
  await page.getByRole('heading', { name: '垃圾邮件里的验证码' }).waitFor()
  await page.getByRole('button', { name: '关闭邮件详情' }).click()
  await mkdir(screenshots, { recursive: true })
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-console-desktop.png', screenshots)) })

  await page.getByRole('button', { name: '下一页' }).click()
  await page.getByText('第 2 / 2 页').waitFor()
  await page.getByRole('button', { name: '上一页' }).click()
  await page.getByRole('button', { name: /^验证链接测试邮件/ }).click()
  await page.getByText('核对验证码 654321。', { exact: false }).waitFor()
  await page.getByRole('button', { name: '复制链接' }).click()
  assert.equal(await page.evaluate(() => navigator.clipboard.readText()), verificationLink)
  assert.deepEqual(outgoing, [])

  await page.getByRole('button', { name: '打开验证链接' }).click()
  await page.getByText('services.sheerid.com', { exact: true }).waitFor()
  await page.getByRole('button', { name: '取消' }).click()
  await page.getByRole('button', { name: '打开验证链接' }).waitFor()
  assert.equal(context.pages().length, 1)
  assert.deepEqual(outgoing, [])

  await page.getByRole('button', { name: '打开验证链接' }).click()
  const [popup] = await Promise.all([
    page.waitForEvent('popup'),
    page.getByRole('button', { name: '确认打开' }).click(),
  ])
  await popup.getByRole('heading', { name: 'Local navigation fixture' }).waitFor()
  assert.equal(popup.url(), verificationLink)
  assert.deepEqual(outgoing, [verificationLink])
  await popup.close()
  await page.getByRole('button', { name: '原文', exact: true }).click()
  await page.getByText('Content-Type: text/html', { exact: false }).waitFor()
  await page.getByRole('button', { name: '关闭邮件详情' }).click()

  await page.setViewportSize({ width: 375, height: 812 })
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth), false)
  assert.ok(await code.locator('span').first().evaluate(digit => parseFloat(getComputedStyle(digit).fontSize)) > 32)
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-console-mobile.png', screenshots)) })
  await page.getByRole('button', { name: '邮箱账号', exact: true }).click()
  assert.ok(await accounts.evaluate(element => document.activeElement === element))
  assert.deepEqual(errors, [])
  console.log('PASS: responsive mailbox layout, account filtering and actions, fixed paging, direct code copy, and verification link confirmation.')
} finally {
  await browser?.close()
  site.close()
}
