<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Alert as AAlert, Button as AButton, Input as AInput, InputNumber as AInputNumber, InputPassword as AInputPassword, Select as ASelect, Tag as ATag } from 'ant-design-vue'
import { MailPlus, X } from 'lucide-vue-next'
import AppDialog from '../../shared/AppDialog.vue'
import AppPagination from '../../shared/AppPagination.vue'
import ConfirmDialog from '../../shared/ConfirmDialog.vue'
import MailboxHmeInbox from './MailboxHmeInbox.vue'
import { mailboxApi, mailboxError, type HiddenMailAddress, type HiddenMailPoolFilter, type HiddenMailStatus, type MailboxAccount } from './mailbox-api'

const props = defineProps<{ accounts: MailboxAccount[] }>()
const emit = defineEmits<{ close: [] }>()
const maxBatchSize = 50
const status = ref<HiddenMailStatus>()
const mailboxId = ref('')
const region = ref<'global' | 'china'>()
const cookie = ref('')
const label = ref('')
const count = ref<number | undefined>(5)
const editing = ref(false)
const saving = ref(false)
const error = ref('')
const notice = ref('')
const page = ref(1)
const view = ref<'pool' | 'generate' | 'inbox'>('pool')
const navigation = ref<HTMLElement>()
const addressList = ref<HTMLUListElement>()
const poolFilter = ref<HiddenMailPoolFilter>('all')
const purpose = ref('')
const claimRequestId = ref<string>()
const inbox = ref<HiddenMailAddress>()
const selectedForPool = ref(new Set<string>())
const selectingUsed = ref(false)
const poolConfirmation = ref<{ action: 'admit' | 'mark-used'; addresses: string[] }>()
const pages = computed(() => Math.max(1, Math.ceil((status.value?.total ?? 0) / 15)))
const accountOptions = computed(() => props.accounts.map(account => ({ label: account.email, value: account.id })))
const mailboxIds = computed(() => new Set(props.accounts.map(account => account.id)))
const selectingAvailable = computed(() => !selectingUsed.value && poolFilter.value === 'available')
const selectingPool = computed(() => selectingUsed.value || selectingAvailable.value || poolFilter.value === 'review')
const selectableOnPage = computed(() => status.value?.addresses.filter(canSelect).map(item => item.address) ?? [])
const poolPageSelected = computed(() => selectableOnPage.value.length > 0
  && selectableOnPage.value.every(address => selectedForPool.value.has(address)))
const connectedEmail = computed(() => props.accounts.find(account => account.id === status.value?.mailboxId)?.email)
const batchQuantity = computed(() => {
  const quantity = count.value
  return quantity != null && Number.isInteger(quantity) && quantity >= 1 && quantity <= maxBatchSize ? quantity : undefined
})
const pending = computed(() => ['queued', 'waiting', 'auth_required'].includes(status.value?.latestJob?.state ?? ''))
const showConnection = computed(() => status.value?.available && (!connectedEmail.value || status.value.needsAuth || editing.value))
const job = computed(() => status.value?.latestJob)
const stateNames = {
  queued: '处理中',
  waiting: '等待重试',
  auth_required: '需要重新授权',
  complete: '已完成',
  failed: '部分或全部失败',
}
const poolStates: Record<HiddenMailAddress['poolState'], { label: string; color?: string }> = {
  review: { label: '待确认' },
  available: { label: '可使用', color: 'success' },
  claimed: { label: '待来信', color: 'blue' },
  consumed: { label: '已使用', color: 'purple' },
}
let active = true
let interval: ReturnType<typeof setInterval> | undefined
let request: AbortController | undefined

async function refresh(requestedPage = page.value) {
  request?.abort()
  const current = new AbortController()
  request = current
  try {
    const value = await mailboxApi.hiddenStatus(requestedPage, current.signal, poolFilter.value)
    if (!active || current.signal.aborted) return
    if (!status.value) {
      mailboxId.value = value.mailboxId ?? props.accounts[0]?.id ?? ''
      region.value = value.region ?? undefined
    }
    status.value = value
    page.value = value.page
  } catch (cause) {
    if (!current.signal.aborted) error.value = mailboxError(cause)
  } finally {
    if (request === current) request = undefined
  }
}

async function submit(action: () => Promise<unknown>) {
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    await action()
    await refresh(1)
  } catch (cause) {
    error.value = mailboxError(cause)
  } finally {
    saving.value = false
  }
}

function connect() {
  const selectedRegion = region.value
  if (!mailboxId.value || !cookie.value.trim() || !selectedRegion) return
  void submit(async () => {
    const value = cookie.value.trim()
    cookie.value = ''
    await mailboxApi.connectHidden({ mailboxId: mailboxId.value, region: selectedRegion, cookie: value })
    editing.value = false
    notice.value = 'Apple 网页会话已验证'
  })
}

function generate() {
  const quantity = batchQuantity.value
  const batchLabel = label.value.trim()
  if (quantity == null || !batchLabel) return
  void submit(async () => {
    await mailboxApi.generateHidden({ label: batchLabel, count: quantity })
    notice.value = '已加入后台队列'
  })
}

function changePoolFilter(event: Event) {
  poolFilter.value = (event.target as HTMLSelectElement).value as HiddenMailPoolFilter
  selectedForPool.value = new Set()
  if (poolFilter.value === 'consumed') selectingUsed.value = false
  void refresh(1)
}

function canSelect(item: HiddenMailAddress) {
  if (selectingUsed.value) return item.poolState !== 'consumed'
  if (selectingAvailable.value) return item.poolState === 'available' && mailboxIds.value.has(item.mailboxId)
  return poolFilter.value === 'review' && item.poolState === 'review' && mailboxIds.value.has(item.mailboxId)
}

function toggleUsedSelection() {
  selectingUsed.value = !selectingUsed.value
  selectedForPool.value = new Set()
}

function updatePoolSelection(addresses: string[], selected: boolean) {
  const next = new Set(selectedForPool.value)
  for (const address of addresses) {
    if (selected) next.add(address)
    else next.delete(address)
  }
  if (next.size > 1000) {
    error.value = '一次最多选择 1000 个地址。'
    return
  }
  selectedForPool.value = next
}

async function exportAddresses(all: boolean) {
  const selected = all ? undefined : [...selectedForPool.value]
  if (saving.value || selected?.length === 0) return
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    const response = await mailboxApi.exportHiddenAvailable(selected)
    const text = await response.text()
    if (!active) return
    if (!text) {
      notice.value = '没有可导出的地址。'
      await refresh()
      return
    }
    const url = URL.createObjectURL(new Blob([text], { type: 'text/plain;charset=utf-8' }))
    const link = document.createElement('a')
    link.href = url
    link.download = 'icloud-available-addresses.txt'
    link.click()
    setTimeout(() => URL.revokeObjectURL(url), 60_000)
    const exported = text.trimEnd().split('\n').length
    notice.value = `已导出 ${exported} 个可使用地址`
    if (selected && exported < selected.length) await refresh()
  } catch (cause) {
    if (active) error.value = mailboxError(cause)
  } finally {
    saving.value = false
  }
}

function claimAddress() {
  if (saving.value || (!status.value?.availableCount && !claimRequestId.value)) return
  const requestId = claimRequestId.value ??= crypto.randomUUID()
  void submit(async () => {
    try {
      const item = await mailboxApi.claimHiddenAddress(requestId, purpose.value.trim())
      claimRequestId.value = undefined
      purpose.value = ''
      openInbox(item)
    } catch (cause) {
      await refresh()
      throw cause
    }
  })
}

function confirmPoolAction(accepted: boolean) {
  const confirmation = poolConfirmation.value
  poolConfirmation.value = undefined
  if (!accepted || !confirmation?.addresses.length || saving.value) return
  void submit(async () => {
    if (confirmation.action === 'mark-used') {
      const result = await mailboxApi.markHiddenAddressesUsed(confirmation.addresses)
      selectingUsed.value = false
      notice.value = result.marked ? `已标记 ${result.marked} 个地址为已使用` : '所选地址已处理。'
    } else {
      const result = await mailboxApi.admitHiddenAddresses(confirmation.addresses)
      notice.value = result.added ? `已纳入 ${result.added} 个可使用地址` : '所选地址无需再次纳入。'
    }
    selectedForPool.value = new Set()
  })
}

function openInbox(item: HiddenMailAddress) {
  inbox.value = item
  notice.value = ''
  view.value = 'inbox'
}

async function backToPool() {
  inbox.value = undefined
  notice.value = ''
  view.value = 'pool'
  void refresh()
  await nextTick()
  navigation.value?.querySelector<HTMLElement>('[aria-pressed="true"]')?.focus()
}

async function copy(value: string, label = '地址') {
  try {
    await navigator.clipboard.writeText(value)
    notice.value = `${label}已复制`
  } catch {
    error.value = '无法写入剪贴板，请检查浏览器权限后重试。'
  }
}

watch([page, poolFilter], () => {
  if (addressList.value) addressList.value.scrollTop = 0
})

onMounted(() => {
  void refresh()
  interval = setInterval(() => {
    if ((pending.value || view.value === 'pool') && !request && !saving.value) void refresh()
  }, 2500)
})
onBeforeUnmount(() => {
  active = false
  request?.abort()
  clearInterval(interval)
  cookie.value = ''
})
</script>

<template>
  <AppDialog label="iCloud 隐藏邮件地址" :width="920">
    <section class="mail-account-form mailbox-surface hme-dialog" :class="{ 'hme-dialog-pool': view === 'pool' }">
      <header class="mail-account-header hme-header">
        <span class="mail-account-icon"><MailPlus :size="17" aria-hidden="true" /></span>
        <h2>iCloud 隐藏邮件地址</h2>
        <AButton type="text" aria-label="关闭" title="关闭" @click="emit('close')"><X :size="18" aria-hidden="true" /></AButton>
      </header>
      <div v-if="view !== 'inbox'" ref="navigation" class="hme-navigation" role="group" aria-label="隐藏地址功能">
        <AButton type="text" :aria-pressed="view === 'pool'" @click="view = 'pool'">地址池</AButton>
        <AButton type="text" :aria-pressed="view === 'generate'" @click="view = 'generate'">生成地址</AButton>
      </div>
      <div class="mail-account-fields hme-content">
        <MailboxHmeInbox v-if="view === 'inbox' && inbox" :key="inbox.address" :alias="inbox" @back="backToPool" @copy="copy" />
        <div v-if="job && (view === 'generate' || view === 'pool' && pending)" class="mail-card hme-status" role="status" aria-label="批量生成进度">
          <div class="hme-job-summary">
            <ATag :color="job.state === 'complete' ? 'success' : job.state === 'failed' ? 'error' : 'processing'">{{ stateNames[job.state] }}</ATag>
            <strong>已生成 {{ job.completedCount }} / {{ job.requestedCount }}</strong>
            <span>剩余 {{ job.requestedCount - job.completedCount }} 个</span>
          </div>
          <p v-if="job.state === 'waiting'" class="hme-hint">
            {{ job.error === 'rate_limited' ? 'Apple 暂时限制创建。' : '暂时无法完成。' }}
            下次重试 <time :datetime="job.nextAttemptAt">{{ new Date(job.nextAttemptAt).toLocaleString('zh-CN') }}</time>
          </p>
          <p v-else-if="job.state === 'failed'" class="hme-hint">已生成的地址仍可使用。可重试剩余部分。</p>
          <AButton v-if="job.state === 'failed' && connectedEmail && status?.available && !status.needsAuth" size="small" :loading="saving"
            @click="submit(mailboxApi.retryHidden)">重试剩余任务</AButton>
        </div>
        <section v-if="status && view === 'pool'" class="hme-pool" aria-label="匿名地址池">
          <form class="mail-card hme-pool-claim" @submit.prevent="claimAddress">
            <strong>可使用 {{ status.availableCount }} 个</strong>
            <div class="hme-pool-controls">
              <AInput v-model:value="purpose" aria-label="用途备注" placeholder="用途备注（可选）" :maxlength="160" :disabled="saving" />
              <AButton type="primary" class="mail-primary-button" html-type="submit" :loading="saving" :disabled="!status.availableCount && !claimRequestId">随机领取</AButton>
            </div>
            <p v-if="!status.availableCount && !claimRequestId" class="hme-hint">生成地址或纳入旧地址后即可领取。</p>
          </form>
          <div class="hme-list-toolbar">
            <div class="hme-pool-filters">
              <label for="hme-pool-filter">地址记录</label>
              <select id="hme-pool-filter" :value="poolFilter" :disabled="saving" @change="changePoolFilter">
                <option value="all">全部地址</option>
                <option value="review">待确认</option>
                <option value="available">可使用</option>
                <option value="awaiting">待来信</option>
                <option value="consumed">已使用</option>
              </select>
            </div>
            <div v-if="poolFilter !== 'consumed'" class="hme-review-actions">
              <span v-if="selectingPool" role="status">已选 {{ selectedForPool.size }} 个</span>
              <AButton v-if="selectingPool" size="small" :disabled="saving || !selectableOnPage.length"
                @click="updatePoolSelection(selectableOnPage, !poolPageSelected)">{{ poolPageSelected ? '取消本页全选' : '全选本页' }}</AButton>
              <AButton v-if="selectingUsed" size="small" type="primary" :disabled="saving || !selectedForPool.size"
                @click="poolConfirmation = { action: 'mark-used', addresses: [...selectedForPool] }">标记为已使用</AButton>
              <AButton v-else-if="poolFilter === 'review'" size="small" :disabled="saving || !selectedForPool.size"
                @click="poolConfirmation = { action: 'admit', addresses: [...selectedForPool] }">纳入地址池</AButton>
              <AButton v-if="selectingAvailable" size="small" :disabled="saving || !selectedForPool.size"
                @click="exportAddresses(false)">导出所选</AButton>
              <AButton v-if="!selectingUsed && (poolFilter === 'all' || selectingAvailable)" size="small"
                :disabled="saving || !status.availableCount" @click="exportAddresses(true)">导出全部可使用</AButton>
              <AButton size="small" :disabled="saving || (!selectingUsed && !status.total)" @click="toggleUsedSelection">
                {{ selectingUsed ? '结束多选' : '批量标记已使用' }}
              </AButton>
            </div>
          </div>
          <ul v-if="status.total" ref="addressList" class="mail-card hme-addresses" aria-label="地址记录列表" tabindex="0">
            <li v-for="item in status.addresses" :key="item.address">
              <div class="hme-address-description">
                <input v-if="canSelect(item)" type="checkbox" :checked="selectedForPool.has(item.address)"
                  :disabled="saving" :aria-label="`选择 ${item.address}`"
                  @change="updatePoolSelection([item.address], ($event.target as HTMLInputElement).checked)" />
                <strong>{{ item.address }}</strong>
                <ATag :color="poolStates[item.poolState].color">{{ poolStates[item.poolState].label }}</ATag>
                <small v-if="item.claimedAt" class="hme-claim-meta">{{ new Date(item.claimedAt).toLocaleString('zh-CN') }}<template v-if="item.claimNote"> · {{ item.claimNote }}</template></small>
                <small v-else-if="!mailboxIds.has(item.mailboxId)" class="hme-claim-meta">转发邮箱未接入</small>
                <small v-if="item.consumedAt" class="hme-claim-meta">
                  {{ item.consumptionSource === 'manual' ? '手动标记于' : item.consumptionSource === 'sheerid' ? 'SheerID 来信于' : '收信于' }}
                  {{ new Date(item.consumedAt).toLocaleString('zh-CN') }}
                </small>
              </div>
              <div class="hme-view-actions">
                <AButton v-if="item.claimedAt || item.poolState === 'consumed'" size="small" @click="copy(item.address)">复制</AButton>
                <AButton v-if="mailboxIds.has(item.mailboxId)" size="small" @click="openInbox(item)">查看来信</AButton>
              </div>
            </li>
          </ul>
          <p v-else class="mail-card hme-empty">暂无符合条件的地址。</p>
          <AppPagination v-if="pages > 1" class="hme-page" :page="page" :pages="pages" :disabled="saving" show-page-summary @update:page="refresh" />
        </section>
        <AAlert v-if="status && view === 'generate' && !status.available" type="info" message="当前工作台尚未启用 iCloud 地址生成。" show-icon />
        <template v-if="view === 'generate' && status?.available">
          <form v-if="showConnection" class="hme-form" @submit.prevent="connect">
            <div class="mail-account-field">
              <label for="hme-mailbox">Apple 转发到的收件邮箱</label>
              <ASelect id="hme-mailbox" v-model:value="mailboxId" :options="accountOptions" :disabled="saving || pending && !!connectedEmail" />
              <p v-if="!accounts.length" class="hme-hint">先在邮箱控制台添加接收转发的邮箱。</p>
            </div>
            <div class="mail-account-field">
              <label for="hme-region">iCloud 地区</label>
              <ASelect id="hme-region" v-model:value="region" placeholder="选择 iCloud 网页域名" :disabled="saving || pending && !!connectedEmail" :options="[
                { label: '国际区 · icloud.com', value: 'global' }, { label: '中国区 · icloud.com.cn', value: 'china' },
              ]" />
            </div>
            <div class="mail-account-field">
              <label for="hme-cookie">Apple 网页会话 Cookie</label>
              <AInputPassword id="hme-cookie" v-model:value="cookie" autocomplete="off" :maxlength="16384" :disabled="saving" />
              <p class="hme-hint">在 iCloud+ 登录后，打开「隐藏邮件地址」，输入该请求的 Cookie 请求头值。</p>
            </div>
            <div class="mail-account-actions">
              <AButton v-if="editing && connectedEmail && !status.needsAuth" @click="editing = false; cookie = ''">返回</AButton>
              <AButton html-type="submit" type="primary" class="mail-primary-button" :loading="saving" :disabled="!mailboxId || !region || !cookie.trim()">验证并连接</AButton>
            </div>
          </form>
          <template v-else-if="connectedEmail">
            <div class="hme-connection">
              <div><span class="hme-hint">转发至</span> <strong>{{ connectedEmail }}</strong></div>
              <AButton size="small" @click="editing = true">更新授权</AButton>
            </div>
            <form v-if="!pending" class="hme-form" @submit.prevent="generate">
              <div class="hme-generate-fields">
                <div class="mail-account-field">
                  <label for="hme-label">标签</label>
                  <AInput id="hme-label" v-model:value="label" :maxlength="64" :disabled="saving" />
                </div>
                <div class="mail-account-field">
                  <label for="hme-count">数量</label>
                  <AInputNumber id="hme-count" v-model:value="count" :min="1" :max="maxBatchSize" :precision="0" :disabled="saving" />
                  <small class="hme-hint">每批最多 {{ maxBatchSize }} 个</small>
                </div>
              </div>
              <div class="mail-account-actions">
                <AButton html-type="submit" type="primary" class="mail-primary-button" :loading="saving" :disabled="!label.trim() || !batchQuantity">批量生成</AButton>
              </div>
            </form>
          </template>
        </template>
        <p v-if="notice" class="hme-hint" role="status">{{ notice }}</p>
        <AAlert v-if="error" type="error" :message="error" show-icon />
      </div>
    </section>
  </AppDialog>
  <ConfirmDialog v-if="poolConfirmation?.action === 'admit'" title="纳入地址池" confirm-label="确认纳入"
    :message="`请确认这 ${poolConfirmation.addresses.length} 个旧地址从未使用过。纳入后，随机领取可以分配这些地址。`"
    @answer="confirmPoolAction" />
  <ConfirmDialog v-else-if="poolConfirmation" title="标记为已使用" confirm-label="确认标记"
    :message="`将 ${poolConfirmation.addresses.length} 个地址标记为已使用。它们会退出随机领取范围，仍可继续收信。`"
    @answer="confirmPoolAction" />
</template>

<style scoped src="./mailbox-account-dialog.css"></style>
<style scoped>
.hme-form, .hme-status { display: grid; gap: 10px; }
.hme-dialog { max-height: min(740px, calc(100dvh - 24px)); color: var(--mail-ink); border-radius: var(--mail-card-radius); }
.hme-header { padding-block: 10px; border-color: var(--mail-border); background: var(--mail-account-heading); }
.hme-header h2 { flex: 1; font-size: 17px; }
.hme-header .mail-account-icon { flex-basis: 32px; height: 32px; border-radius: 8px; color: var(--mail-violet); background: var(--mail-violet-tint); }
.hme-header > button { display: grid; place-items: center; color: var(--mail-muted); }
.hme-header > button:hover { color: var(--mail-blue-hover); background: var(--mail-blue-tint); }
.hme-content { flex: 1 1 auto; gap: 10px; padding-block: 12px; background: var(--mail-page-background); }
.hme-navigation { display: flex; flex-shrink: 0; gap: 6px; border-bottom: 1px solid var(--mail-border); padding: 6px 24px; }
.hme-navigation button:is([aria-pressed='true'], :hover) { color: var(--mail-violet); background: var(--mail-violet-tint); font-weight: 600; }
.hme-connection, .hme-addresses li { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px; }
.hme-connection strong, .hme-addresses span { overflow-wrap: anywhere; }
.hme-generate-fields { display: grid; grid-template-columns: minmax(0, 1fr) 100px; gap: 12px; }
.hme-hint { margin: 0; color: var(--mail-muted); font-size: 13px; }
.hme-status { padding: 10px 12px; }
.hme-job-summary { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.hme-status .ant-btn { justify-self: start; }
.hme-pool { display: grid; gap: 8px; min-width: 0; }
.hme-pool-claim { display: grid; grid-template-columns: auto minmax(0, 1fr); align-items: center; gap: 6px 16px; padding: 10px 12px; border-color: var(--mail-code-border); background: var(--mail-code-background); }
.hme-pool-claim > strong { color: var(--mail-code-ink); font-size: 15px; }
.hme-pool-claim > p { grid-column: 1 / -1; }
.hme-pool-controls { display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: 6px; }
.hme-list-toolbar, .hme-view-actions, .hme-pool-filters, .hme-review-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; }
.hme-list-toolbar { justify-content: space-between; }
.hme-pool-filters { color: var(--mail-muted); font-size: 13px; }
.hme-pool-filters label { font-weight: 600; }
.hme-pool-filters select { min-height: 32px; padding: 0 7px; border: 1px solid var(--mail-border); border-radius: 7px; background: #fff; color: var(--mail-ink); font: inherit; }
.hme-review-actions > span { color: var(--mail-muted); }
.hme-addresses { max-block-size: min(380px, 48dvh); list-style: none; padding: 0; margin: 0; overflow-y: auto; scrollbar-gutter: stable; overscroll-behavior: contain; }
.hme-addresses li { padding: 7px 10px; }
.hme-addresses li + li { border-top: 1px solid var(--mail-border); }
.hme-addresses li:hover { background: var(--mail-row-hover); }
.hme-addresses :deep(.ant-tag-success) { border-color: transparent; background: var(--mail-green-tint); color: var(--mail-green); }
.hme-addresses :deep(.ant-tag-purple) { border-color: transparent; background: var(--mail-violet-tint); color: var(--mail-violet); }
.hme-addresses :deep(.ant-tag-blue) { border-color: transparent; background: var(--mail-blue-tint); color: var(--mail-blue-hover); }
.hme-address-description { display: flex; flex: 1 1 230px; flex-wrap: wrap; align-items: center; gap: 4px 6px; min-width: 0; }
.hme-address-description strong { overflow-wrap: anywhere; }
.hme-claim-meta { color: var(--mail-muted); overflow-wrap: anywhere; }
.hme-empty { margin: 0; padding: 18px 12px; text-align: center; color: var(--mail-muted); }
.hme-page { justify-self: end; }

@media (min-width: 761px) {
  .hme-dialog-pool { min-height: min(520px, calc(100dvh - 24px)); }
  .hme-empty { display: grid; place-items: center; min-block-size: 120px; }
}

@media (max-width: 760px) {
  .hme-addresses { max-block-size: min(300px, 37dvh); }
}

@media (max-width: 560px) {
  .hme-navigation { padding-inline: 16px; }
  .hme-pool-claim { grid-template-columns: minmax(0, 1fr); }
  .hme-address-description { flex-basis: 100%; }
  .hme-view-actions { margin-inline-start: auto; }
}
</style>
