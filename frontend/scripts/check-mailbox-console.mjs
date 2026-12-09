import assert from 'node:assert/strict'
import { createReadStream } from 'node:fs'
import { mkdir, readFile, writeFile } from 'node:fs/promises'
import { createServer, request } from 'node:http'
import { extname, resolve, sep } from 'node:path'
import { fileURLToPath } from 'node:url'
import { chromium } from 'playwright'

const apiPort = Number(process.env.MAILBOX_TEST_API_PORT)
const sitePort = Number(process.env.MAILBOX_TEST_SITE_PORT)
const webPassword = process.env.MAILBOX_TEST_WEB_PASSWORD
const credential = process.env.MAILBOX_TEST_IMAP_CREDENTIAL
const verificationLink = process.env.MAILBOX_TEST_LINK
const arrivalTrigger = process.env.MAILBOX_TEST_ARRIVAL_TRIGGER
assert.ok(apiPort > 0 && sitePort > 0 && webPassword && credential && verificationLink && arrivalTrigger, 'Run from MailboxConsoleIT.')

const origin = `http://127.0.0.1:${sitePort}`
const dist = resolve(fileURLToPath(new URL('../dist/', import.meta.url)))
const screenshots = new URL('../test-results/', import.meta.url)
const contentTypes = {
  '.html': 'text/html; charset=utf-8',
  '.js': 'text/javascript; charset=utf-8',
  '.mjs': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8',
  '.svg': 'image/svg+xml',
  '.png': 'image/png',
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

  async function checkProviderPicker(dialog) {
    const picker = dialog.locator('.mail-provider-select')
    await picker.locator('img[data-provider="alibaba"]').waitFor()
    await picker.click()
    const choices = page.locator('.ant-select-dropdown:visible .mail-provider-option')
    for (const provider of ['alibaba', 'gmail', 'qq', 'icloud']) {
      const icon = choices.locator(`img[data-provider="${provider}"]`)
      assert.equal(await icon.evaluate(async image => { await image.decode(); return image.naturalWidth }), 100)
    }
    await choices.getByText('Gmail', { exact: true }).click()
    await picker.locator('img[data-provider="gmail"]').waitFor()
    await picker.click()
    await choices.getByText('iCloud 邮箱', { exact: true }).click()
    await picker.locator('img[data-provider="icloud"]').waitFor()
    await dialog.locator('label').filter({ hasText: 'Apple App 专用密码' }).waitFor()
    await picker.click()
    await choices.getByText('阿里邮箱', { exact: true }).click()
  }

  await page.getByRole('button', { name: '添加账号' }).click()
  const addDialog = page.getByRole('dialog', { name: '添加邮箱账号' })
  await addDialog.getByRole('heading', { name: '添加邮箱账号' }).waitFor()
  await checkProviderPicker(addDialog)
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

  assert.equal(await addDialog.getByRole('checkbox', { name: '同步全部文件夹' }).isChecked(), true)
  assert.equal(await addDialog.getByRole('checkbox', { name: '同步已有邮件' }).isChecked(), true)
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
  const recentPanel = page.getByRole('region', { name: '最新邮件' })
  const recentMail = recentPanel.getByRole('button')
  const mailboxFlow = () => page.locator('.mailbox-view').evaluate(view => {
    const origin = view.getBoundingClientRect().top - view.scrollTop
    return Object.fromEntries(['.mail-code', '.mail-recent', '.mail-history', '.mail-history-footer', '.mail-accounts'].map(selector => {
      return [selector, view.querySelector(selector).getBoundingClientRect().top - origin]
    }))
  })
  const [heroPosition, recentPosition, historyPosition, accountPosition] = await Promise.all([
    codePanel.boundingBox(), recentPanel.boundingBox(), history.boundingBox(), accounts.boundingBox(),
  ])
  assert.ok(heroPosition && recentPosition && historyPosition && accountPosition)
  assert.ok(heroPosition.y < recentPosition.y && recentPosition.y < historyPosition.y && heroPosition.x === historyPosition.x)
  assert.ok(accountPosition.x > historyPosition.x)
  assert.ok(accountPosition.width >= 460)
  const providerIcons = accounts.locator('.mail-provider-icon')
  assert.equal(await providerIcons.count(), await accounts.locator('.mail-account').count())
  for (const provider of ['alibaba', 'gmail']) {
    const icon = accounts.locator(`img.mail-provider-icon[data-provider="${provider}"]`).first()
    assert.equal(await icon.evaluate(async image => { await image.decode(); return image.naturalWidth }), 100)
  }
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
  assert.equal(await history.getByRole('region', { name: '当前邮箱' }).count(), 0)
  await accounts.getByRole('button', { name: '全部收件地址' }).click()
  await history.getByText('19 封已收取的邮件').waitFor()
  await recentMail.waitFor()
  assert.equal(await recentMail.count(), 1)
  const initialSubject = await recentMail.locator('strong').textContent()
  await history.getByRole('button', { name: '下一页' }).click()
  await history.getByText('第 2 / 2 页').waitFor()
  assert.equal(await recentMail.locator('strong').textContent(), initialSubject)
  await history.getByRole('button', { name: '上一页' }).click()
  await accounts.getByRole('button', { name: '管理 browser@workbench.test' }).click()
  await page.getByRole('menuitem', { name: '编辑' }).click()
  await page.getByRole('dialog', { name: '编辑邮箱账号' }).getByRole('button', { name: '取消' }).click()

  const filter = page.getByLabel('收件地址', { exact: true })
  await filter.fill('alias@workbench.test')
  await page.getByRole('button', { name: '筛选收件地址' }).click()
  await page.getByText('1 封符合筛选的邮件').waitFor()
  await recentMail.getByText('双语验证码', { exact: true }).waitFor()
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
  const plainBody = page.locator('.mail-plain-body')
  await plainBody.waitFor()
  assert.equal(await plainBody.textContent(), '验证码 765432')
  assert.equal(await plainBody.evaluate(body => getComputedStyle(body).whiteSpace), 'pre-wrap')
  const shortDialog = await page.getByRole('dialog', { name: '邮件详情' }).locator('.ant-modal-content').boundingBox()
  assert.ok(shortDialog && shortDialog.height < 300, 'A short message should open in a short dialog.')
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-message-short-desktop.png', screenshots)) })
  await page.getByRole('button', { name: '关闭邮件详情' }).click()
  await mkdir(screenshots, { recursive: true })
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-console-desktop.png', screenshots)) })

  await page.getByRole('button', { name: '下一页' }).click()
  await page.getByText('第 2 / 2 页').waitFor()
  await page.getByRole('button', { name: '上一页' }).click()
  await page.getByRole('button', { name: /^验证链接测试邮件/ }).click()
  await page.getByText('核对验证码 654321。', { exact: false }).waitFor()
  const messageDialog = page.getByRole('dialog', { name: '邮件详情' })
  const richBody = messageDialog.locator('.mail-rich-body')
  await richBody.getByRole('heading', { name: '账户验证' }).waitFor()
  await richBody.getByRole('table').getByRole('cell', { name: '待验证' }).waitFor()
  assert.equal(await richBody.getByRole('table').count(), 2)
  assert.equal(await richBody.locator('center, table table').count(), 0)
  const greeting = richBody.getByText('还差最后一步', { exact: true })
  const instruction = richBody.getByText('请完成学生身份验证。', { exact: true })
  assert.equal(await greeting.evaluate(paragraph => paragraph.tagName), 'P')
  const [greetingPosition, instructionPosition] = await Promise.all([greeting.boundingBox(), instruction.boundingBox()])
  assert.ok(greetingPosition && instructionPosition && Math.abs(greetingPosition.x - instructionPosition.x) <= 1
    && instructionPosition.y - greetingPosition.y <= greetingPosition.height + 20)
  assert.ok(await richBody.locator('th, td').evaluateAll(cells => cells.every(cell => getComputedStyle(cell).borderBottomWidth === '1px')))
  assert.equal(await richBody.getByRole('listitem').count(), 2)
  assert.equal(await richBody.locator('strong').textContent(), '验证码')
  assert.equal(await richBody.locator('br').count(), 1)
  assert.equal(await richBody.locator('img, style, a[href], [src]').count(), 0)
  const closeMessage = messageDialog.getByRole('button', { name: '关闭邮件详情' })
  const [dialogBounds, closeBounds] = await Promise.all([messageDialog.locator('.ant-modal-content').boundingBox(), closeMessage.boundingBox()])
  assert.ok(dialogBounds && closeBounds)
  const closeInset = dialogBounds.x + dialogBounds.width - closeBounds.x - closeBounds.width
  assert.ok(closeInset >= 14, `The close button needs an inset from the dialog edge (measured ${closeInset}px).`)
  assert.ok(dialogBounds.height <= 611, 'A long message should stay within the desktop reading height.')
  const mailInfo = messageDialog.getByRole('button', { name: '邮件信息' })
  const metadata = messageDialog.locator('#mail-message-metadata')
  await metadata.waitFor({ state: 'hidden' })
  await mailInfo.click()
  await metadata.getByText('alpha@workbench.test', { exact: true }).waitFor()
  await mailInfo.click()
  await metadata.waitFor({ state: 'hidden' })
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-message-detail-desktop.png', screenshots)) })
  await page.getByRole('button', { name: '复制链接' }).click()
  assert.equal(await page.evaluate(() => navigator.clipboard.readText()), verificationLink)
  assert.deepEqual(outgoing, [])

  await page.getByRole('button', { name: '打开验证链接' }).click()
  await page.getByText('services.sheerid.com', { exact: true }).waitFor()
  await page.setViewportSize({ width: 375, height: 475 })
  const linkDialog = page.getByRole('dialog', { name: '确认打开验证链接' })
  const confirmBounds = await linkDialog.locator('.ant-modal-content').boundingBox()
  assert.ok(confirmBounds && confirmBounds.x >= 0 && confirmBounds.y >= 0
    && confirmBounds.x + confirmBounds.width <= 375 && confirmBounds.y + confirmBounds.height <= 475)
  const cancelLink = linkDialog.getByRole('button', { name: '取消', exact: true })
  await cancelLink.press('Escape')
  const openVerification = messageDialog.getByRole('button', { name: '打开验证链接' })
  await openVerification.waitFor()
  assert.ok(await openVerification.evaluate(button => document.activeElement === button))
  assert.ok(await messageDialog.locator('.mail-link-row').evaluate(row => {
    const [copy, open] = row.querySelectorAll('button')
    return Math.abs(copy.getBoundingClientRect().top - open.getBoundingClientRect().top) <= 1
  }), 'Keep both verification link actions on the same row on mobile.')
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
  const messageScroll = messageDialog.locator('.mail-detail-scroll')
  assert.ok(await messageScroll.evaluate(scroll => {
    const frame = scroll.closest('.mail-dialog-frame')
    const header = frame.querySelector('header')
    const toolbar = frame.querySelector('.mail-reader-toolbar')
    const titleTop = header.getBoundingClientRect().top
    const toolbarTop = toolbar.getBoundingClientRect().top
    const { top, bottom, left, right } = frame.getBoundingClientRect()
    scroll.scrollTop = scroll.scrollHeight
    return top >= 0 && bottom <= innerHeight && left >= 0 && right <= innerWidth
      && bottom - top <= innerHeight - 47
      && scroll.scrollTop > 0 && scroll.clientWidth === scroll.scrollWidth
      && titleTop === header.getBoundingClientRect().top && toolbarTop === toolbar.getBoundingClientRect().top
  }), 'Short mobile view should scroll raw content while fitting the viewport and keeping the controls visible.')
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-message-detail-mobile.png', screenshots)) })
  await messageDialog.getByRole('button', { name: '正文', exact: true }).click()
  await richBody.getByText('邮件详情滚动检查。', { exact: true }).first().waitFor()
  assert.ok(await messageScroll.evaluate(scroll => scroll.scrollHeight > scroll.clientHeight && scroll.scrollWidth === scroll.clientWidth))
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-message-body-mobile.png', screenshots)) })
  await closeMessage.click()

  await page.setViewportSize({ width: 375, height: 812 })
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth), false)
  assert.ok(await code.locator('span').first().evaluate(digit => parseFloat(getComputedStyle(digit).fontSize)) > 32)
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-console-mobile.png', screenshots)) })
  await page.getByRole('button', { name: '邮箱账号', exact: true }).click()
  assert.ok(await accounts.evaluate(element => document.activeElement === element))

  const submittedAddresses = []
  page.on('request', request => {
    if (request.method() === 'POST' && new URL(request.url()).pathname === '/api/v1/mailbox/accounts') {
      submittedAddresses.push(request.postDataJSON().email)
    }
  })
  await accounts.getByRole('button', { name: '批量导入', exact: true }).click()
  const batch = page.getByRole('dialog', { name: '批量导入邮箱账号' })
  await checkProviderPicker(batch)
  const batchInput = batch.locator('#mail-batch-input')
  const startImport = batch.getByRole('button', { name: '开始导入' })
  assert.equal(await batch.getByRole('checkbox', { name: '同步已有邮件' }).isChecked(), true)
  assert.equal(await batch.getByRole('checkbox', { name: '同步全部文件夹' }).isChecked(), true)
  await batchInput.fill(`batch@workbench.test,${credential}\n缺少凭据`)
  await startImport.click()
  await batch.getByText('第 2 行格式有误', { exact: false }).waitFor()
  assert.deepEqual(submittedAddresses, [])

  await batchInput.fill([
    `batch@workbench.test\t${credential}`,
    `BATCH@workbench.test,${credential}`,
    'browser@workbench.test,duplicate-fixture',
    'batch-retry@workbench.test，invalid-fixture-secret',
    `batch-third@workbench.test,${credential}`,
    `batch-fourth@workbench.test,${credential}`,
  ].join('\n'))
  await startImport.click()
  await batch.getByRole('button', { name: '修改未导入项' }).waitFor()
  await batch.getByText('已添加 3 · 跳过 2 · 失败 1', { exact: false }).waitFor()
  await batch.getByText('邮箱拒绝登录。', { exact: false }).waitFor()
  assert.deepEqual(submittedAddresses, ['batch@workbench.test', 'batch-retry@workbench.test', 'batch-third@workbench.test', 'batch-fourth@workbench.test'])
  assert.equal(await batch.getByText(credential, { exact: false }).count(), 0)
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-batch-account-mobile.png', screenshots)) })

  await batch.getByRole('button', { name: '修改未导入项' }).click()
  assert.equal(await batchInput.inputValue(), 'batch-retry@workbench.test,')
  await batchInput.fill(`batch-retry@workbench.test,${credential}`)
  await startImport.click()
  await batch.getByRole('button', { name: '继续导入' }).waitFor()
  await batch.getByText('已添加 1 · 跳过 0 · 失败 0', { exact: false }).waitFor()
  await batch.getByRole('button', { name: '关闭', exact: true }).click()
  const accountPagination = accounts.getByRole('navigation', { name: '邮箱账号分页' })
  await accountPagination.getByText('第 1 / 2 页').waitFor()
  assert.equal(await accounts.locator('.mail-account').count(), 5)
  await accountPagination.getByRole('button', { name: '下一页' }).click()
  await accounts.getByRole('button', { name: 'batch-retry@workbench.test', exact: true }).waitFor()
  assert.equal(await accounts.locator('.mail-account').count(), 1)

  const providerFilter = accounts.getByRole('combobox', { name: '邮箱服务商' })
  const accountSearch = accounts.getByRole('textbox', { name: '搜索邮箱账号' })
  await providerFilter.selectOption('alibaba')
  await accounts.getByRole('button', { name: 'batch@workbench.test', exact: true }).waitFor()
  assert.equal(await accounts.locator('.mail-account').count(), 5)
  assert.equal(await accounts.getByRole('button', { name: 'alpha@workbench.test', exact: true }).count(), 0)
  await accountSearch.fill('batch@workbench.test')
  await accounts.getByRole('button', { name: 'batch@workbench.test', exact: true }).waitFor()
  assert.equal(await accounts.locator('.mail-account').count(), 1)
  assert.equal(await filter.inputValue(), '')
  await accounts.getByRole('button', { name: '复制邮箱地址 batch@workbench.test', exact: true }).click()
  assert.equal(await page.evaluate(() => navigator.clipboard.readText()), 'batch@workbench.test')
  await accountSearch.fill('alias@workbench.test')
  await accounts.getByText('没有符合筛选条件的邮箱账号。').waitFor()
  await providerFilter.selectOption('gmail')
  await accounts.getByRole('button', { name: 'alpha@workbench.test', exact: true }).waitFor()
  await accountSearch.fill('')
  await providerFilter.selectOption('qq')
  await accounts.getByText('没有符合筛选条件的邮箱账号。').waitFor()
  await providerFilter.selectOption('')
  await accountPagination.getByText('第 1 / 2 页').waitFor()

  await page.waitForFunction(async () => {
    const response = await fetch('/api/v1/mailbox/messages?recipient=batch%40workbench.test&pageSize=50')
    if (!response.ok) return false
    const history = await response.json()
    return history.total === 24 && history.items.some(message => message.sourceFolder === 'spam' && message.subject === '已有的垃圾邮件')
  })
  assert.deepEqual(submittedAddresses, ['batch@workbench.test', 'batch-retry@workbench.test', 'batch-third@workbench.test', 'batch-fourth@workbench.test', 'batch-retry@workbench.test'])

  await page.setViewportSize({ width: 1400, height: 860 })
  await accountPagination.waitFor({ state: 'hidden' })
  assert.equal(await accounts.locator('.mail-account').count(), 6)
  await accounts.getByRole('button', { name: '批量导入', exact: true }).click()
  const pagingAddresses = Array.from({ length: 5 }, (_, index) => `paging-${index + 1}@workbench.test`)
  await batchInput.fill(pagingAddresses.map(address => `${address},${credential}`).join('\n'))
  await startImport.click()
  await batch.getByText('已添加 5 · 跳过 0 · 失败 0', { exact: false }).waitFor()
  await batch.getByRole('button', { name: '关闭', exact: true }).click()
  await accountPagination.getByText('第 1 / 2 页').waitFor()
  assert.equal(await accounts.locator('.mail-account').count(), 10)
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-accounts-desktop.png', screenshots)) })
  await accountPagination.getByRole('button', { name: '下一页' }).click()
  await accountPagination.getByText('第 2 / 2 页').waitFor()
  assert.equal(await accounts.locator('.mail-account').count(), 1)
  const lateEmail = 'paging-5@workbench.test'
  const hiddenArrival = 'workbench-browser-fixture@private.icloud.com'
  const lateCard = accounts.locator('.mail-account').filter({ has: page.getByRole('button', { name: lateEmail, exact: true }) })
  assert.equal(await accounts.locator('.mail-account-new').count(), 0)
  assert.equal(await history.getByText('匿名收件', { exact: true }).count(), 0)
  const beforeArrival = await mailboxFlow()
  await writeFile(arrivalTrigger, '')
  await accountPagination.getByText('第 1 / 2 页').waitFor()
  await lateCard.getByText('New', { exact: true }).waitFor()
  assert.equal(await accounts.locator('.mail-account').first().locator('.mail-account-address').textContent(), lateEmail)
  await recentMail.getByText('实时到达的邮件', { exact: true }).waitFor()
  await recentMail.getByText('New', { exact: true }).waitFor()
  await recentMail.getByText('匿名收件', { exact: true }).waitFor()
  await recentMail.getByText(hiddenArrival, { exact: true }).waitFor()
  await history.getByText(hiddenArrival, { exact: true }).waitFor()
  assert.deepEqual(await mailboxFlow(), beforeArrival, 'Receiving a new anonymous message keeps the main panels and pagination in place.')
  await page.reload()
  await page.getByRole('button', { name: '邮箱控制台', exact: true }).click()
  await lateCard.getByText('New', { exact: true }).waitFor()
  await accountSearch.fill('alpha@workbench.test')
  await accounts.getByRole('button', { name: 'alpha@workbench.test', exact: true }).click()
  await history.getByText('17 封符合筛选的邮件').waitFor()
  assert.equal(await lateCard.count(), 0)
  assert.equal(await recentMail.getByText('实时到达的邮件', { exact: true }).count(), 0)
  const arrivalAction = page.getByRole('button', { name: '查看新邮件', exact: true })
  await arrivalAction.waitFor()
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-recent-arrival-desktop.png', screenshots)) })
  await page.setViewportSize({ width: 375, height: 812 })
  await page.locator('.mailbox-view').evaluate(view => { view.scrollTop = view.scrollHeight })
  assert.ok(await page.locator('.mail-arrival').evaluate(notice => {
    const scroller = notice.closest('.mailbox-view')
    return scroller.scrollTop > 0 && notice.getBoundingClientRect().top >= scroller.getBoundingClientRect().top - 1
      && notice.getBoundingClientRect().bottom <= innerHeight
  }), 'The global arrival action stays visible above the scrolled mobile list.')
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth > innerWidth), false)
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-recent-arrival-mobile.png', screenshots)) })
  const beforeAcknowledgment = await mailboxFlow()
  await arrivalAction.click()
  const arrivalDetail = page.getByRole('dialog', { name: '邮件详情' })
  await arrivalDetail.getByRole('heading', { name: '实时到达的邮件' }).waitFor()
  await arrivalDetail.getByText('匿名收件', { exact: true }).waitFor()
  await arrivalDetail.getByText(hiddenArrival, { exact: true }).waitFor()
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-hidden-recipient-mobile.png', screenshots)) })
  await page.getByRole('button', { name: '关闭邮件详情' }).click()
  await arrivalAction.waitFor({ state: 'hidden' })
  assert.deepEqual(await mailboxFlow(), beforeAcknowledgment, 'Clearing the sticky notice keeps the mobile page positions stable.')
  await page.setViewportSize({ width: 1400, height: 860 })
  await accountSearch.fill('')
  await accounts.getByText('New', { exact: true }).waitFor({ state: 'hidden' })
  await accounts.getByRole('button', { name: '全部收件地址' }).click()
  await page.setViewportSize({ width: 1180, height: 860 })
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth > window.innerWidth), false)
  assert.ok((await accounts.boundingBox()).width >= 365)
  await page.setViewportSize({ width: 375, height: 812 })
  await accountPagination.getByText('第 1 / 3 页').waitFor()
  assert.equal(await accounts.locator('.mail-account').count(), 5)

  await page.setViewportSize({ width: 1400, height: 860 })
  const alphaCard = accounts.locator('.mail-account').filter({ has: page.getByRole('button', { name: 'alpha@workbench.test', exact: true }) })
  const browserCard = accounts.locator('.mail-account').filter({ has: page.getByRole('button', { name: 'browser@workbench.test', exact: true }) })
  await accountSearch.fill('browser@workbench.test')
  await browserCard.getByRole('button', { name: '停止监听 browser@workbench.test', exact: true }).click()
  await browserCard.getByText('账号已暂停', { exact: true }).waitFor()
  await accountSearch.fill('alpha@workbench.test')
  await alphaCard.getByText('监听中', { exact: true }).waitFor()
  await accountSearch.fill('browser@workbench.test')
  await browserCard.getByRole('button', { name: '开始监听 browser@workbench.test', exact: true }).click()
  await browserCard.getByText('监听中', { exact: true }).waitFor()
  await accountSearch.fill('')
  await page.getByRole('button', { name: '停止全部监听', exact: true }).click()
  await page.getByRole('button', { name: '开始全部监听', exact: true }).waitFor()
  await accountPagination.getByText('第 1 / 2 页').waitFor()
  await accountPagination.getByRole('button', { name: '下一页' }).click()
  await accountPagination.getByText('第 2 / 2 页').waitFor()
  const secondPageCard = accounts.locator('.mail-account').first()
  const focusedEmail = (await secondPageCard.locator('.mail-account-address').textContent()).trim()
  const focusedCard = accounts.locator('.mail-account').filter({ has: page.getByRole('button', { name: focusedEmail, exact: true }) })
  await secondPageCard.getByRole('button', { name: `开始监听 ${focusedEmail}`, exact: true }).click()
  await page.getByText('1 个邮箱监听中', { exact: true }).waitFor()
  await focusedCard.getByText('监听中', { exact: true }).waitFor()
  await accountPagination.getByText('第 1 / 2 页').waitFor()
  assert.equal(await accounts.locator('.mail-account').first().locator('.mail-account-address').textContent(), focusedEmail)
  await alphaCard.getByRole('button', { name: '开始监听 alpha@workbench.test' }).click()
  await page.getByText('2 个邮箱监听中', { exact: true }).waitFor()
  await accounts.getByRole('button', { name: `停止监听 ${focusedEmail}`, exact: true }).waitFor()
  await alphaCard.getByRole('button', { name: 'alpha@workbench.test', exact: true, pressed: true }).waitFor()
  await alphaCard.getByText('监听中', { exact: true }).waitFor()
  await history.getByText('17 封符合筛选的邮件').waitFor()
  await accounts.getByRole('button', { name: `停止监听 ${focusedEmail}`, exact: true }).click()
  await page.getByText('1 个邮箱监听中', { exact: true }).waitFor()
  await alphaCard.getByRole('button', { name: '停止监听 alpha@workbench.test', exact: true }).waitFor()
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-focused-desktop.png', screenshots)) })

  await accountSearch.fill(focusedEmail)
  await accounts.getByRole('button', { name: focusedEmail, exact: true }).click()
  await focusedCard.getByRole('button', { name: focusedEmail, exact: true, pressed: true }).waitFor()
  await focusedCard.getByText('未监听', { exact: true }).waitFor()
  await accountSearch.fill('')
  await alphaCard.getByRole('button', { name: '复制邮箱地址 alpha@workbench.test' }).click()
  assert.equal(await alphaCard.getByRole('button', { name: 'alpha@workbench.test', exact: true }).getAttribute('aria-pressed'), 'false')
  await page.reload()
  await page.getByRole('button', { name: '邮箱控制台', exact: true }).click()
  await alphaCard.getByRole('button', { name: 'alpha@workbench.test', exact: true, pressed: true }).waitFor()
  await page.getByRole('button', { name: '停止全部监听', exact: true }).click()
  await alphaCard.getByText('监听已停止', { exact: true }).waitFor()
  await page.getByRole('button', { name: '继续所选监听', exact: true }).click()
  await alphaCard.getByText('监听中', { exact: true }).waitFor()
  await page.getByRole('button', { name: '恢复全部监听', exact: true }).click()
  await accounts.getByRole('button', { name: '全部收件地址', pressed: true }).waitFor()
  await browserCard.getByText('监听中', { exact: true }).waitFor()

  await accounts.getByRole('textbox', { name: '搜索邮箱账号' }).fill('paging-1@workbench.test')
  await accounts.getByRole('button', { name: 'paging-1@workbench.test', exact: true }).click()
  const folderFilter = history.getByRole('combobox', { name: '邮件文件夹' })
  await folderFilter.locator('option[value="Sent"]').waitFor({ state: 'attached' })
  await folderFilter.selectOption('Sent')
  await history.getByText('1 封符合筛选的邮件').waitFor()
  await history.getByText('已发送文件夹测试邮件', { exact: true }).click()
  const sentDetail = page.getByRole('dialog', { name: '邮件详情' })
  await sentDetail.locator('.mail-folder').waitFor()
  assert.equal(await sentDetail.locator('.mail-folder').textContent(), 'Sent')
  await sentDetail.getByRole('button', { name: '关闭邮件详情' }).click()
  await accounts.getByRole('button', { name: '管理 paging-1@workbench.test' }).click()
  await page.getByRole('menuitem', { name: '补收全部历史邮件' }).click()
  await page.getByText('已启动历史补收，完成后自动停止监听').waitFor()
  await accounts.getByText('账号已暂停', { exact: true }).waitFor()
  assert.equal(await accounts.getByText('补收完成 · 监听已停止', { exact: true }).count(), 0)
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-folders-desktop.png', screenshots)) })
  await accountSearch.fill('paging-5@workbench.test')
  await accounts.getByRole('button', { name: '多选账号', exact: true }).click()
  await accounts.getByRole('checkbox', { name: '选择 paging-5@workbench.test' }).check()
  await accountSearch.fill('paging-4@workbench.test')
  await accounts.getByRole('button', { name: '全选本页' }).click()
  await accounts.getByText('已选 2 个', { exact: true }).waitFor()
  await accounts.getByRole('button', { name: '批量移除', exact: true }).click()
  await page.getByRole('dialog', { name: '确认批量移除', exact: true }).getByRole('button', { name: '继续' }).click()
  const secondConfirmation = page.getByRole('dialog', { name: '再次确认批量移除', exact: true })
  const bulkDeleteHistory = secondConfirmation.getByRole('checkbox', { name: '同时删除工作台历史邮件' })
  assert.equal(await bulkDeleteHistory.isChecked(), false)
  await bulkDeleteHistory.check()
  await secondConfirmation.getByRole('button', { name: '取消' }).click()
  await accounts.getByRole('checkbox', { name: '选择 paging-4@workbench.test' }).waitFor()
  await accounts.getByText('已选 2 个', { exact: true }).waitFor()
  await accounts.getByRole('button', { name: '批量移除', exact: true }).click()
  await page.getByRole('dialog', { name: '确认批量移除', exact: true }).getByRole('button', { name: '继续' }).click()
  assert.equal(await bulkDeleteHistory.isChecked(), false)
  await bulkDeleteHistory.check()
  await secondConfirmation.getByRole('button', { name: '确认移除' }).click()
  await accounts.getByText('没有符合筛选条件的邮箱账号。').waitFor()
  await accountSearch.fill('paging-5@workbench.test')
  await accounts.getByText('没有符合筛选条件的邮箱账号。').waitFor()
  await accounts.getByRole('button', { name: '全部收件地址' }).click()
  await filter.fill(hiddenArrival)
  await page.getByRole('button', { name: '筛选收件地址' }).click()
  await history.getByText('0 封符合筛选的邮件').waitFor()

  await accountSearch.fill('paging-3@workbench.test')
  const removeSingle = page.getByRole('dialog', { name: '移除邮箱账号', exact: true })
  const singleMore = accounts.getByRole('button', { name: '管理 paging-3@workbench.test' })
  await singleMore.click()
  await page.getByRole('menuitem', { name: '移除', exact: true }).click()
  const singleDeleteHistory = removeSingle.getByRole('checkbox', { name: '同时删除工作台历史邮件' })
  assert.equal(await singleDeleteHistory.isChecked(), false)
  await singleDeleteHistory.check()
  await removeSingle.getByRole('button', { name: '取消' }).click()
  await singleMore.click()
  await page.getByRole('menuitem', { name: '移除', exact: true }).click()
  assert.equal(await singleDeleteHistory.isChecked(), false)
  await removeSingle.getByRole('button', { name: '取消' }).click()

  await accountSearch.fill('batch@workbench.test')
  await accounts.getByRole('button', { name: 'batch@workbench.test', exact: true }).click()
  await history.getByText('已有的收件箱邮件 23', { exact: true }).waitFor()
  const countText = history.getByText(/^\d+ 封符合筛选的邮件$/)
  const beforeDelete = Number((await countText.textContent()).split(' ')[0])
  await history.getByRole('button', { name: '多选邮件', exact: true }).click()
  await history.getByRole('checkbox', { name: '选择邮件：已有的收件箱邮件 23', exact: true }).check()
  await history.getByRole('button', { name: '下一页' }).click()
  await history.getByText(/第 2 \/ \d+ 页/).waitFor()
  await history.locator('.mail-history-scroll[aria-busy="false"]').waitFor()
  const older = history.getByRole('checkbox', { name: /^选择邮件：已有的收件箱邮件 (?!23$)/ }).first()
  await older.check()
  await history.getByText('已选 2 封', { exact: true }).waitFor()
  await history.getByRole('button', { name: '删除所选' }).click()
  const deleteMessages = page.getByRole('dialog', { name: '删除所选邮件' })
  await deleteMessages.getByRole('button', { name: '取消' }).click()
  await history.getByText(`${beforeDelete} 封符合筛选的邮件`, { exact: true }).waitFor()
  assert.equal(await older.isChecked(), true)
  await history.getByRole('button', { name: '删除所选' }).click()
  await deleteMessages.getByRole('button', { name: '确认删除' }).click()
  await history.getByText(`${beforeDelete - 2} 封符合筛选的邮件`, { exact: true }).waitFor()
  await history.getByRole('button', { name: '上一页' }).click()
  await history.getByText(/第 1 \/ \d+ 页/).waitFor()
  await history.locator('.mail-history-scroll[aria-busy="false"]').waitFor()
  assert.equal(await history.getByText('已有的收件箱邮件 23', { exact: true }).count(), 0)

  await accounts.getByRole('button', { name: '隐藏邮件地址' }).click()
  const hidden = page.getByRole('dialog', { name: 'iCloud 隐藏邮件地址' })
  const pool = hidden.getByRole('region', { name: '匿名地址池' })
  await pool.getByText('可使用 1 个', { exact: true }).waitFor()
  const mailboxColors = await page.locator('.mailbox-view').evaluate(element => {
    const theme = getComputedStyle(element)
    return { blue: theme.getPropertyValue('--mail-blue'), border: theme.getPropertyValue('--mail-border') }
  })
  assert.deepEqual(await hidden.locator('.mailbox-surface').evaluate(element => {
    const theme = getComputedStyle(element)
    return { blue: theme.getPropertyValue('--mail-blue'), border: theme.getPropertyValue('--mail-border') }
  }), mailboxColors)
  assert.equal(await pool.getByRole('button', { name: '随机领取' }).evaluate(button => getComputedStyle(button).backgroundColor), 'rgb(0, 97, 201)')
  const poolRecords = pool.getByRole('list', { name: '地址记录列表' })
  const poolPager = pool.locator('.hme-page')
  const poolLayout = () => hidden.locator('.hme-dialog').evaluate(dialog => {
    return [dialog, dialog.querySelector('.hme-addresses'), dialog.querySelector('.hme-pool-footer')].map(element => {
      const { x, y, width, height } = element.getBoundingClientRect()
      return [x, y, width, height]
    })
  })
  const desktopViewport = page.viewportSize()
  for (const viewport of [desktopViewport, { width: 375, height: 620 }]) {
    await page.setViewportSize(viewport)
    const poolScroll = await poolRecords.evaluate(list => {
      const pager = list.parentElement.querySelector('.hme-page')
      const pageTop = pager.getBoundingClientRect().top
      list.scrollTop = list.scrollHeight
      const scrollable = list.scrollTop > 0 && list.scrollWidth <= list.clientWidth
      list.scrollTop = 0
      const pagerBounds = pager.getBoundingClientRect()
      return { scrollable, pageTop, pagerTop: pagerBounds.top, pagerBottom: pagerBounds.bottom, height: innerHeight }
    })
    assert.ok(poolScroll.scrollable && poolScroll.pagerTop === poolScroll.pageTop && poolScroll.pagerBottom <= poolScroll.height,
      `Keep the address list scrollable with pagination in view: ${JSON.stringify({ viewport, ...poolScroll })}`)
    const bounds = await hidden.locator('.hme-dialog').boundingBox()
    assert.ok(bounds.width <= viewport.width && bounds.height <= Math.min(740, viewport.height - 24))
    if (viewport.width >= 920) assert.ok(bounds.width >= 900 && bounds.height >= 600)
    const firstPageLayout = await poolLayout()
    const firstPageCount = await poolRecords.getByRole('listitem').count()
    await poolPager.getByRole('button', { name: '下一页' }).click()
    await poolPager.getByText(/^第 2 \/ 2 页$/).waitFor()
    assert.ok(await poolRecords.getByRole('listitem').count() < firstPageCount)
    assert.deepEqual(await poolLayout(), firstPageLayout, 'Keep the dialog, records and footer fixed on a partially filled page.')
    await poolPager.getByRole('button', { name: '上一页' }).click()
    await poolPager.getByText(/^第 1 \/ 2 页$/).waitFor()
  }
  await page.setViewportSize(desktopViewport)
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-alias-pool-desktop.png', screenshots)) })
  const poolFilter = pool.getByRole('combobox', { name: '地址记录' })
  await pool.getByRole('button', { name: '复制所有可用邮箱', exact: true }).click()
  const copiedAddresses = page.getByRole('dialog', { name: '复制可用邮箱', exact: true })
  await copiedAddresses.getByRole('textbox', { name: '复制的邮箱地址' }).waitFor()
  assert.equal(await copiedAddresses.getByRole('textbox', { name: '复制的邮箱地址' }).inputValue(), 'pool-browser-new@private.icloud.com')
  assert.equal(await page.evaluate(() => navigator.clipboard.readText()), 'pool-browser-new@private.icloud.com')
  await copiedAddresses.getByRole('textbox', { name: '复制的邮箱地址' }).press('Escape')
  await copiedAddresses.waitFor({ state: 'hidden' })
  await pool.getByText('可使用 1 个', { exact: true }).waitFor()
  await pool.getByRole('textbox', { name: '用途备注' }).fill('浏览器测试领取')
  await pool.getByRole('button', { name: '随机领取' }).click()
  const aliasInbox = hidden.getByRole('region', { name: '匿名地址来信' })
  await aliasInbox.getByText('pool-browser-new@private.icloud.com', { exact: true }).waitFor()
  await aliasInbox.getByRole('button', { name: '复制地址' }).click()
  assert.equal(await page.evaluate(() => navigator.clipboard.readText()), 'pool-browser-new@private.icloud.com')
  const requested = page.waitForResponse(response => response.request().method() === 'POST'
    && new URL(response.url()).pathname === '/api/v1/mailbox/refresh'
    && new URL(response.url()).searchParams.has('accountId'))
  await aliasInbox.getByRole('button', { name: '收取来信' }).click()
  assert.equal((await requested).status(), 202)
  await writeFile(`${arrivalTrigger}-alias-receipt`, '')
  const aliasPreview = aliasInbox.getByRole('article', { name: '邮件预览' })
  await aliasPreview.getByRole('heading', { name: '地址池收到来信' }).waitFor()
  await aliasPreview.getByRole('button', { name: '复制验证码', exact: true }).click()
  assert.equal(await page.evaluate(() => navigator.clipboard.readText()), '768890')
  await aliasPreview.getByRole('button', { name: '复制验证链接', exact: true }).click()
  assert.equal(await page.evaluate(() => navigator.clipboard.readText()), verificationLink)
  const aliasOpenLink = aliasPreview.getByRole('button', { name: '打开验证链接', exact: true })
  const outgoingBeforeAliasOpen = outgoing.length
  await aliasOpenLink.click()
  await linkDialog.getByText(/services\.sheerid\.com/).waitFor()
  await linkDialog.getByRole('button', { name: '取消', exact: true }).press('Escape')
  await linkDialog.waitFor({ state: 'hidden' })
  assert.equal(outgoing.length, outgoingBeforeAliasOpen)
  await aliasOpenLink.click()
  const [aliasPopup] = await Promise.all([
    page.waitForEvent('popup'),
    linkDialog.getByRole('button', { name: '确认打开', exact: true }).click(),
  ])
  await aliasPopup.getByRole('heading', { name: 'Local navigation fixture' }).waitFor()
  assert.equal(aliasPopup.url(), verificationLink)
  assert.deepEqual(outgoing.slice(outgoingBeforeAliasOpen), [verificationLink])
  await aliasPopup.close()
  assert.equal(await aliasPreview.locator('.mail-code-digits > span').count(), 6)
  assert.equal(await aliasPreview.evaluate(card => getComputedStyle(card).borderTopColor), 'rgb(219, 227, 239)')
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-alias-inbox-desktop.png', screenshots)) })
  const previousViewport = page.viewportSize()
  await page.setViewportSize({ width: 375, height: 812 })
  assert.ok(await aliasInbox.evaluate(view => view.scrollWidth <= view.clientWidth))
  await page.screenshot({ path: fileURLToPath(new URL('mailbox-alias-inbox-mobile.png', screenshots)) })
  await page.setViewportSize(previousViewport)
  await aliasPreview.getByRole('button', { name: '删除邮件', exact: true }).click()
  const aliasDelete = page.getByRole('dialog', { name: '删除邮件', exact: true })
  await aliasDelete.getByRole('button', { name: '取消', exact: true }).click()
  await aliasPreview.getByRole('heading', { name: '地址池收到来信' }).waitFor()
  await aliasPreview.getByRole('button', { name: '删除邮件', exact: true }).click()
  await aliasDelete.getByRole('button', { name: '确认删除', exact: true }).click()
  await aliasInbox.getByText('这个地址还没有来信。', { exact: true }).waitFor()
  await aliasInbox.getByText('工作台邮件已删除。', { exact: true }).waitFor()
  await aliasInbox.getByRole('button', { name: '返回地址池' }).click()
  await pool.getByText('可使用 0 个', { exact: true }).waitFor()
  await pool.getByRole('combobox', { name: '地址记录' }).selectOption('review')
  await pool.getByRole('checkbox', { name: '选择 pool-browser-old@private.icloud.com' }).check()
  await pool.getByRole('button', { name: '纳入地址池' }).click()
  await page.getByRole('dialog', { name: '纳入地址池' }).getByRole('button', { name: '确认纳入' }).click()
  await pool.getByText('可使用 1 个', { exact: true }).waitFor()
  await pool.getByRole('combobox', { name: '地址记录' }).selectOption('consumed')
  const claimedRow = pool.getByRole('listitem').filter({ hasText: 'pool-browser-new@private.icloud.com' })
  await claimedRow.getByText('已使用', { exact: true }).waitFor()
  await claimedRow.getByText(/^收信于 /).waitFor()
  await claimedRow.getByRole('button', { name: '查看来信', exact: true }).click()
  await aliasInbox.getByText('这个地址还没有来信。', { exact: true }).waitFor()
  await aliasInbox.getByRole('button', { name: '返回地址池' }).click()
  await pool.getByRole('combobox', { name: '地址记录' }).selectOption('all')
  await pool.getByRole('button', { name: '批量标记已使用', exact: true }).click()
  await pool.getByRole('checkbox', { name: '选择 pool-browser-old@private.icloud.com', exact: true }).check()
  await pool.getByRole('checkbox', { name: '选择 pool-history-16@private.icloud.com', exact: true }).check()
  await pool.getByText('已选 2 个', { exact: true }).waitFor()
  const markUsed = pool.getByRole('button', { name: '标记为已使用', exact: true })
  const markDialog = page.getByRole('dialog', { name: '标记为已使用', exact: true })
  await markUsed.click()
  await markDialog.getByRole('button', { name: '取消', exact: true }).click()
  await pool.getByText('可使用 1 个', { exact: true }).waitFor()
  await markUsed.click()
  await markDialog.getByRole('button', { name: '确认标记', exact: true }).click()
  await hidden.getByText('已标记 2 个地址为已使用', { exact: true }).waitFor()
  await pool.getByText('可使用 0 个', { exact: true }).waitFor()
  await pool.getByRole('combobox', { name: '地址记录' }).selectOption('consumed')
  const manuallyMarked = pool.getByRole('listitem').filter({ hasText: 'pool-browser-old@private.icloud.com' })
  await manuallyMarked.getByText(/^手动标记于/).waitFor()
  await manuallyMarked.getByRole('button', { name: '复制', exact: true }).click()
  assert.equal(await page.evaluate(() => navigator.clipboard.readText()), 'pool-browser-old@private.icloud.com')
  await hidden.getByRole('button', { name: '生成地址', exact: true }).click()
  await hidden.getByRole('textbox', { name: '标签', exact: true }).fill('取消重试验收')
  await hidden.getByRole('spinbutton', { name: '数量', exact: true }).fill('50')
  await hidden.getByRole('button', { name: '批量生成', exact: true }).click()
  const batchProgress = hidden.getByRole('status', { name: '批量生成进度' })
  await batchProgress.getByText('已生成 0 / 50', { exact: true }).waitFor()
  await batchProgress.getByText('剩余 50 个', { exact: true }).waitFor()
  await hidden.getByRole('button', { name: '地址池', exact: true }).click()
  await batchProgress.getByText('剩余 50 个', { exact: true }).waitFor()
  await writeFile(`${arrivalTrigger}-batch-limit`, '')
  await batchProgress.getByText('等待重试', { exact: true }).waitFor()
  const cancelRetryButton = batchProgress.getByRole('button', { name: '取消重试', exact: true })
  const cancelRetryDialog = page.getByRole('dialog', { name: '取消批量生成重试', exact: true })
  await cancelRetryButton.click()
  await cancelRetryDialog.getByRole('button', { name: '取消', exact: true }).click()
  await cancelRetryButton.click()
  await cancelRetryDialog.getByRole('button', { name: '确认取消重试', exact: true }).click()
  await batchProgress.getByText('已取消重试', { exact: true }).waitFor()
  await batchProgress.getByText('已取消 50 个', { exact: true }).waitFor()
  await hidden.getByRole('button', { name: 'Apple 地址管理', exact: true }).click()
  const appleDirectory = hidden.getByRole('region', { name: 'Apple 地址列表' })
  await appleDirectory.getByText('directory-active@icloud.com', { exact: true }).waitFor()
  const appleFilter = appleDirectory.getByRole('combobox', { name: 'Apple 状态' })
  await appleFilter.selectOption('inactive')
  await appleDirectory.getByRole('checkbox', { name: '选择 directory-inactive-unused@icloud.com', exact: true }).check()
  await appleDirectory.getByRole('checkbox', { name: '仅看工作台已使用' }).check()
  await appleDirectory.getByText('共 1 个地址', { exact: true }).waitFor()
  assert.equal(await appleDirectory.getByText('directory-inactive-unused@icloud.com', { exact: true }).count(), 0)
  await appleDirectory.getByText('已选 0 个', { exact: true }).waitFor()
  await appleDirectory.getByText('工作台已使用', { exact: true }).waitFor()
  await appleDirectory.getByRole('checkbox', { name: '选择 directory-inactive@icloud.com' }).check()
  assert.equal(await appleDirectory.getByText('directory-active@icloud.com', { exact: true }).count(), 0)
  await appleDirectory.getByRole('button', { name: /^批量永久删除\s*（1）$/ }).click()
  const appleDelete = page.getByRole('dialog', { name: '批量永久删除 Apple 地址' })
  await appleDelete.getByText('directory-inactive@icloud.com', { exact: true }).waitFor()
  const appleDeleteCancel = appleDelete.getByRole('button', { name: '取消', exact: true })
  await appleDeleteCancel.press('Shift+Tab')
  assert.ok(await appleDelete.getByRole('list', { name: '此次操作的地址' }).evaluate(list => list === document.activeElement))
  await appleDeleteCancel.click()

  await hidden.getByRole('button', { name: '地址池', exact: true }).click()
  async function admitBrowserAddresses(...ids) {
    await poolFilter.selectOption('review')
    for (const id of ids) {
      await pool.getByRole('checkbox', { name: `选择 pool-history-${id}@private.icloud.com`, exact: true }).check()
    }
    await pool.getByRole('button', { name: '纳入地址池', exact: true }).click()
    await page.getByRole('dialog', { name: '纳入地址池' }).getByRole('button', { name: '确认纳入' }).click()
    await pool.getByText(`可使用 ${ids.length} 个`, { exact: true }).waitFor()
    await poolFilter.selectOption('available')
  }
  await admitBrowserAddresses(15)
  await pool.getByRole('button', { name: '复制所有可用邮箱', exact: true }).click()
  await copiedAddresses.getByRole('button', { name: '标记为已使用', exact: true }).click()
  await copiedAddresses.getByText('已确认标记 1 个地址为已使用。', { exact: true }).waitFor()
  await copiedAddresses.getByRole('button', { name: '关闭', exact: true }).click()
  await pool.getByText('可使用 0 个', { exact: true }).waitFor()

  await admitBrowserAddresses(14, 13)
  await pool.getByRole('checkbox', { name: '选择 pool-history-14@private.icloud.com', exact: true }).check()
  // Deliver the actual command to MySQL via HTTP, then lose the response to exercise receipt recovery.
  await page.route('**/api/v1/mailbox/hide-my-email/pool/export-and-mark', async route => {
    const response = await route.fetch()
    assert.equal(response.status(), 200)
    assert.equal(await response.text(), 'pool-history-14@private.icloud.com\n')
    await route.abort('failed')
  }, { times: 1 })
  await pool.getByRole('button', { name: '导出所选', exact: true }).click()
  const retryExport = pool.getByRole('button', { name: '重试导出', exact: true })
  await retryExport.waitFor()
  await hidden.getByRole('button', { name: '关闭', exact: true }).click()
  await hidden.waitFor({ state: 'detached' })
  await accounts.getByRole('button', { name: '隐藏邮件地址' }).click()
  const [selectedAliases] = await Promise.all([
    page.waitForEvent('download'), retryExport.click(),
  ])
  assert.equal(await readFile(await selectedAliases.path(), 'utf8'), 'pool-history-14@private.icloud.com\n')
  await pool.getByText('可使用 1 个', { exact: true }).waitFor()
  const [allAliases] = await Promise.all([
    page.waitForEvent('download'), pool.getByRole('button', { name: '导出全部可使用', exact: true }).click(),
  ])
  assert.equal(allAliases.suggestedFilename(), 'icloud-available-addresses.txt')
  assert.equal(await readFile(await allAliases.path(), 'utf8'), 'pool-history-13@private.icloud.com\n')
  await pool.getByText('可使用 0 个', { exact: true }).waitFor()
  await hidden.getByRole('button', { name: '关闭', exact: true }).click()
  await hidden.waitFor({ state: 'detached' })
  assert.deepEqual(errors, [])
  console.log('PASS: mailbox actions, optional history removal, cross-page local message deletion, and anonymous address pool controls.')
} finally {
  await browser?.close()
  site.close()
}
