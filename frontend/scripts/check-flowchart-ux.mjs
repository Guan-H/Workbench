import assert from 'node:assert/strict'
import { readFile } from 'node:fs/promises'
import { fileURLToPath } from 'node:url'
import { createServer } from 'vite'
import vue from '@vitejs/plugin-vue'
import { chromium } from 'playwright'

const backend = process.env.FEATURE_BACKEND
const port = Number(process.env.FEATURE_PORT)
const output = process.env.FEATURE_OUTPUT
assert.ok(output && port && /^http:\/\/127\.0\.0\.1:\d+$/.test(backend))
const server = await createServer({
  configFile: false, root: fileURLToPath(new URL('../', import.meta.url)), plugins: [vue()], logLevel: 'error',
  server: { host: '127.0.0.1', port, strictPort: true, proxy: { '/api': backend } },
})
let browser, page
try {
  await server.listen()
  browser = await chromium.launch({ channel: 'chrome' })
  const context = await browser.newContext({ viewport: { width: 1440, height: 1000 }, reducedMotion: 'reduce' })
  page = await context.newPage()
  page.setDefaultTimeout(20000)
  page.setDefaultNavigationTimeout(60000)
  const errors = []
  page.on('pageerror', error => errors.push(error.message))
  await page.goto(`http://127.0.0.1:${port}`)
  async function call(path, method = 'GET', body) {
    return page.evaluate(async ({ path, method, body }) => {
      const { api } = await import('/src/shared/api/client.ts')
      try {
        return { value: await api(path, { method, body: body === undefined ? undefined : JSON.stringify(body),
          headers: { 'Idempotency-Key': crypto.randomUUID() } }), status: 200 }
      } catch (error) { return { status: error.status, code: error.code } }
    }, { path, method, body })
  }
  assert.equal((await call('/auth/initialize', 'POST', { username: 'flow-it', password: process.env.FEATURE_PASSWORD,
    setupToken: process.env.FEATURE_SETUP })).status, 200)
  const mapId = crypto.randomUUID()
  const tree = { format: 'workbench-mindmap', schemaVersion: 1, direction: 2,
    nodeData: { id: 'original', topic: '旧思维导图内容', children: [] } }
  assert.equal((await call('/mindmaps/' + mapId, 'PUT', { baseVersion: '0', title: '旧思维导图', document: tree })).status, 200)
  await page.reload()
  const workspace = () => page.locator('.global-sidebar').getByRole('button', { name: '图表', exact: true }).click()
  const tab = name => page.getByRole('tab', { name, exact: true })
  const maps = page.getByRole('region', { name: '思维导图页面', exact: true })
  const flows = page.getByRole('region', { name: '流程图页面', exact: true })
  const canvas = flows.getByRole('region', { name: '流程图画布', exact: true })
  const stage = canvas.locator('.flowchart-stage')
  const node = name => stage.locator('.vue-flow__node').filter({ hasText: name })
  const connector = (nodeLocator, side) => nodeLocator.locator(`[data-flow-port="${side}"]`)
  const flowUrl = id => '/mindmaps/' + id + '?kind=flowchart'

  await workspace()
  await maps.getByRole('button', { name: '旧思维导图', exact: true }).click()
  await maps.getByText('旧思维导图内容', { exact: true }).waitFor()
  await tab('思维导图').press('ArrowRight')
  await flows.getByRole('button', { name: '新建流程图', exact: true }).click()
  const dialog = page.getByRole('dialog', { name: '新建流程图', exact: true })
  await dialog.getByRole('textbox', { name: '新流程图名称', exact: true }).fill('审批流程')
  await dialog.getByRole('button', { name: '创建并保存', exact: true }).click()
  await canvas.waitFor()
  await flows.getByRole('button', { name: '审批流程', exact: true }).waitFor()
  const flowId = await flows.getByRole('button', { name: '审批流程', exact: true }).getAttribute('data-map-id')
  assert.ok(flowId)
  const read = async () => (await call(flowUrl(flowId))).value
  async function save() {
    await flows.getByRole('button', { name: '保存', exact: true }).click()
    await flows.locator('.mindmap-title [role=status]').filter({ hasText: /^服务器已保存$/ }).waitFor()
    return read()
  }
  async function center(locator) {
    await locator.waitFor()
    const box = await locator.boundingBox()
    assert.ok(box)
    return { x: box.x + box.width / 2, y: box.y + box.height / 2 }
  }
  async function drag(from, to) {
    await page.mouse.move(from.x, from.y)
    await page.mouse.down()
    await page.mouse.move(to.x, to.y, { steps: 15 })
    await page.mouse.up()
  }
  async function place(name, xRatio, yRatio) {
    await canvas.getByRole('button', { name: '添加' + name + '节点', exact: true }).click()
    const before = await center(node(name))
    const frame = await stage.boundingBox()
    assert.ok(frame)
    await drag(before, { x: frame.x + frame.width * xRatio, y: frame.y + frame.height * yRatio })
  }
  await place('开始', 0.18, 0.23)
  await place('判断', 0.51, 0.23)
  await place('步骤', 0.51, 0.65)
  await place('结束', 0.82, 0.64)
  let latest = await save()
  const byShape = shape => latest.document.nodes.find(item => item.shape === shape)
  assert.ok(byShape('start').x < byShape('decision').x && byShape('decision').y < byShape('step').y)
  await node('判断').dblclick()
  await canvas.getByRole('textbox', { name: '节点文字', exact: true }).fill('审批通过？')
  await canvas.getByRole('button', { name: '完成', exact: true }).click()

  await drag(await center(connector(node('开始'), 'right')), await center(connector(node('审批通过？'), 'left')))
  await stage.locator('.vue-flow__edge-path').first().waitFor({ state: 'attached' })
  latest = await save()
  assert.equal(latest.document.edges.length, 1)
  const firstEdge = latest.document.edges[0]
  assert.equal(firstEdge.source, byShape('start').id)
  assert.equal(firstEdge.sourcePort, 'right')
  assert.equal(firstEdge.target, byShape('decision').id)
  assert.equal(firstEdge.targetPort, 'left')
  const arrow = stage.locator(`.vue-flow__edge[data-id="${firstEdge.id}"]`)
  await drag(await center(arrow.locator('.vue-flow__edgeupdater-source')), await center(connector(node('步骤'), 'top')))
  latest = await save()
  assert.equal(latest.document.edges[0].source, byShape('step').id)
  assert.equal(latest.document.edges[0].sourcePort, 'top')
  await drag(await center(arrow.locator('.vue-flow__edgeupdater-target')), await center(connector(node('结束'), 'left')))
  latest = await save()
  assert.equal(latest.document.edges[0].target, byShape('end').id)
  assert.equal(latest.document.edges[0].targetPort, 'left')

  const middle = arrow.locator('.flow-route-segment')
  const movedLane = await middle.evaluate(path => {
    const a = path.getPointAtLength(0)
    const start = path.getPointAtLength(path.getTotalLength() * 0.32).matrixTransform(path.getScreenCTM())
    const axis = path.getAttribute('data-route-axis')
    const zoom = Math.abs(path.getScreenCTM().a)
    return { x: start.x, y: start.y, axis, coordinate: Math.round(a[axis] + 74 / zoom) }
  })
  await drag(movedLane, { x: movedLane.x + (movedLane.axis === 'x' ? 74 : 0), y: movedLane.y + (movedLane.axis === 'y' ? 74 : 0) })
  latest = await save()
  assert.deepEqual(latest.document.edges[0].route, { axis: movedLane.axis, coordinate: movedLane.coordinate })
  await canvas.getByRole('button', { name: '撤销', exact: true }).click()
  assert.equal((await save()).document.edges[0].route, undefined)
  await canvas.getByRole('button', { name: '重做', exact: true }).click()
  assert.equal((await save()).document.edges[0].route.coordinate, movedLane.coordinate)
  await canvas.getByRole('button', { name: '编辑文字', exact: true }).click()
  await canvas.getByRole('textbox', { name: '箭头文字', exact: true }).fill('审批通过')
  await canvas.getByRole('button', { name: '完成', exact: true }).click()
  await drag(await center(connector(node('结束'), 'top')), await center(connector(node('步骤'), 'right')))
  latest = await save()
  assert.equal(latest.document.edges.length, 2, 'must allow a return path')
  assert.equal(latest.document.edges[0].label, '审批通过')
  const persisted = latest.document
  assert.equal((await call('/mindmaps/' + flowId)).status, 404)
  assert.equal((await call(flowUrl(mapId))).status, 404)
  const invalidDoc = { ...persisted, edges: [{ ...persisted.edges[0], target: 'missing' }] }
  assert.equal((await call(flowUrl(flowId), 'PUT', { baseVersion: latest.version, title: latest.title, document: invalidDoc })).code, 'INVALID_FLOWCHART')
  const stale = await call(flowUrl(flowId), 'PUT', { baseVersion: '1', title: latest.title, document: persisted })
  assert.equal(stale.status, 409)
  assert.deepEqual((await read()).document, persisted)

  const fileEvent = page.waitForEvent('download')
  await flows.getByRole('button', { name: '导出 JSON', exact: true }).click()
  const download = await fileEvent
  assert.equal(download.suggestedFilename(), '审批流程.flowchart.json')
  const exported = await readFile(await download.path())
  assert.deepEqual(JSON.parse(exported), persisted)
  await page.screenshot({ path: output + '/flowchart-desktop.png' })

  await page.reload()
  await workspace()
  await maps.getByRole('button', { name: '旧思维导图', exact: true }).waitFor()
  assert.equal(await maps.getByRole('button', { name: '审批流程', exact: true }).count(), 0)
  await tab('流程图').click()
  await flows.getByRole('button', { name: '审批流程', exact: true }).click()
  await stage.getByText('审批通过', { exact: true }).waitFor()
  assert.deepEqual((await read()).document, persisted)
  assert.equal(await stage.locator('.vue-flow__edge-path').count(), 2)
  const openedPath = await arrow.locator('.vue-flow__edge-path').getAttribute('d')
  const reopenedMidpoints = [...openedPath.matchAll(/[ML] (-?[\d.]+) (-?[\d.]+)/g)].slice(2, 4)
  assert.equal(reopenedMidpoints.length, 2)
  assert.deepEqual(reopenedMidpoints.map(point => Number(point[movedLane.axis === 'x' ? 1 : 2])),
    [movedLane.coordinate, movedLane.coordinate], 'the reopened line must actually use the saved mid-segment')
  await page.setViewportSize({ width: 375, height: 844 })
  await canvas.scrollIntoViewIfNeeded()
  await canvas.getByRole('button', { name: '适应流程图画布', exact: true }).click()
  await page.waitForFunction(() => {
    const area = document.querySelector('.flowchart-stage')
    const frame = area?.getBoundingClientRect()
    return frame && [...area.querySelectorAll('.vue-flow__node')].every(element => {
      const box = element.getBoundingClientRect()
      return box.left >= frame.left + 10 && box.right <= frame.right - 10
    })
  })
  assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth))
  await page.screenshot({ path: output + '/flowchart-mobile.png' })
  await page.setViewportSize({ width: 1440, height: 1000 })

  await flows.locator('input[type=file]').setInputFiles({ name: '流程副本.flowchart.json', mimeType: 'application/json', buffer: exported })
  await dialog.getByRole('button', { name: '创建并保存', exact: true }).click()
  await flows.getByRole('button', { name: '流程副本', exact: true }).waitFor()
  const duplicate = await flows.getByRole('button', { name: '流程副本', exact: true }).getAttribute('data-map-id')
  assert.deepEqual((await call(flowUrl(duplicate))).value.document, persisted)
  await flows.getByRole('button', { name: '删除流程图', exact: true }).click()
  await page.getByRole('button', { name: '移入回收站', exact: true }).click()
  await flows.getByRole('button', { name: '流程图回收站', exact: true }).click()
  await flows.getByRole('button', { name: '恢复', exact: true }).click()
  await flows.getByRole('button', { name: '返回流程图', exact: true }).click()
  await flows.getByRole('button', { name: '流程副本', exact: true }).waitFor()
  assert.equal((await call(flowUrl(duplicate))).value.deleted, false)
  assert.deepEqual((await call(flowUrl(duplicate))).value.document, persisted)
  assert.deepEqual(errors, [])
  console.log('PASS flowchart: both endpoint drags, middle-segment drag, redo, persistent reopen, type isolation, validation, import/export and recycle bin')
} catch (error) {
  await page?.screenshot({ path: output + '/flowchart-failure.png' }).catch(() => {})
  throw error
} finally {
  await browser?.close()
  await server.close()
}
