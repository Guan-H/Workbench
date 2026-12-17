<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Alert as AAlert, Button as AButton, Input as AInput, InputNumber as AInputNumber, InputPassword as AInputPassword, InputSearch as AInputSearch, Select as ASelect, Tag as ATag } from 'ant-design-vue'
import { MailPlus, X } from 'lucide-vue-next'
import AppDialog from '../../shared/AppDialog.vue'
import AppPagination from '../../shared/AppPagination.vue'
import ConfirmDialog from '../../shared/ConfirmDialog.vue'
import MailboxHmeAppleDirectory from './MailboxHmeAppleDirectory.vue'
import MailboxHmeCopyDialog from './MailboxHmeCopyDialog.vue'
import MailboxHmeInbox from './MailboxHmeInbox.vue'
import { mailboxApi, mailboxError, type HiddenMailAddress, type HiddenMailExportRequest, type HiddenMailPoolFilter, type HiddenMailStatus, type MailboxAccount } from './mailbox-api'

const props = defineProps<{ accounts: MailboxAccount[] }>()
const emit = defineEmits<{ close: [] }>()
const maxBatchSize = 50
const dialogOpen = ref(true)
const status = ref<HiddenMailStatus>()
const connectionId = computed(() => status.value?.connectionId ?? undefined)
const mailboxId = ref('')
const displayName = ref('')
const region = ref<'global' | 'china'>()
const cookie = ref('')
const label = ref('')
const count = ref<number | undefined>(5)
const editing = ref(false)
const addingConnection = ref(false)
const saving = ref(false)
const paging = ref(false)
const error = ref('')
const notice = ref('')
const page = ref(1)
const view = ref<'pool' | 'generate' | 'inbox' | 'apple'>('pool')
const navigation = ref<HTMLElement>()
const addressList = ref<HTMLUListElement>()
const poolFilter = ref<HiddenMailPoolFilter>('all')
const requestedFilter = ref<HiddenMailPoolFilter>()
const poolSearch = ref('')
const poolSearchInput = ref('')
const purpose = ref('')
const claimRequestId = ref<string>()
const inbox = ref<HiddenMailAddress>()
const selectedForPool = ref(new Set<string>())
const removing = ref(false)
const selectingUsed = ref(false)
const poolConfirmation = ref<{ action: 'admit' | 'mark-used' | 'remove'; addresses: string[] }>()
const cancelConfirmation = ref<NonNullable<HiddenMailStatus['latestJob']>>()
const pendingExport = defineModel<HiddenMailExportRequest>('pendingExport')
const copiedAddresses = ref<{ addresses: string[]; clipboardWritten: boolean }>()
const poolBusy = computed(() => saving.value || paging.value)
const pages = computed(() => Math.max(1, Math.ceil((status.value?.total ?? 0) / 15)))
const accountOptions = computed(() => props.accounts.map(account => ({ label: account.email, value: account.id })))
const connectionOptions = computed(() => status.value?.connections.map((connection, index) => {
  const name = connection.displayName || `Apple 账号 ${index + 1}`
  const email = props.accounts.find(account => account.id === connection.mailboxId)?.email ?? '收件邮箱未接入'
  const suffix = connection.needsAuth ? ' · 需要重新授权' : ''
  return { value: connection.id, label: `${name} · ${email}${suffix}` }
}) ?? [])
const poolAccountId = ref<string>()
const poolAccounts = computed(() => {
  const connections = status.value?.connections ?? []
  const options = connections.map(({ id, displayName }, index) => {
    const name = displayName || `Apple 账号 ${index + 1}`
    const duplicate = connections.some((other, i) => i !== index && (other.displayName || `Apple 账号 ${i + 1}`) === name)
    return { id, name: duplicate ? `${name} · ${id.slice(0, 8)}` : name }
  })
  for (const id of status.value?.historicalAccountIds ?? []) {
    options.push({ id, name: `历史账号 · ${id.slice(0, 8)}` })
  }
  return options
})
function poolAccountName(id?: string) {
  return id ? poolAccounts.value.find(option => option.id === id)?.name ?? '历史账号' : '全部账号'
}
const mailboxIds = computed(() => new Set(props.accounts.map(account => account.id)))
const selectingAvailable = computed(() => !removing.value && !selectingUsed.value && poolFilter.value === 'available')
const selectingPool = computed(() => removing.value || selectingUsed.value || selectingAvailable.value || poolFilter.value === 'review')
const selectableOnPage = computed(() => status.value?.addresses.filter(canSelect).map(item => item.address) ?? [])
const poolPageSelected = computed(() => selectableOnPage.value.length > 0
  && selectableOnPage.value.every(address => selectedForPool.value.has(address)))
const connectedEmail = computed(() => props.accounts.find(account => account.id === status.value?.mailboxId)?.email)
const batchQuantity = computed(() => {
  const quantity = count.value
  return quantity != null && Number.isInteger(quantity) && quantity >= 1 && quantity <= maxBatchSize ? quantity : undefined
})
const pending = computed(() => ['queued', 'waiting', 'auth_required'].includes(status.value?.latestJob?.state ?? ''))
const showConnection = computed(() => status.value?.available
  && (addingConnection.value || !connectedEmail.value || status.value.needsAuth || editing.value))
const lockBinding = computed(() => !addingConnection.value && pending.value && !!connectedEmail.value)
const job = computed(() => status.value?.latestJob)
const stateNames = {
  queued: '处理中',
  waiting: '等待重试',
  auth_required: '需要重新授权',
  complete: '已完成',
  failed: '部分或全部失败',
  cancelled: '已取消重试',
}
const poolStates: Record<HiddenMailAddress['poolState'], { label: string; color?: string }> = {
  review: { label: '待确认' },
  available: { label: '可使用', color: 'success' },
  claimed: { label: '待来信', color: 'blue' },
  consumed: { label: '已使用', color: 'purple' },
  unavailable: { label: 'Apple 不可用' },
}
let active = true
let interval: ReturnType<typeof setInterval> | undefined
let request: AbortController | undefined

async function refresh(requestedPage = page.value, filter = poolFilter.value, interactive = false,
  search = poolSearch.value, selectedConnection = connectionId.value, account = poolAccountId.value ?? '') {
  request?.abort()
  const current = new AbortController()
  request = current
  if (interactive) {
    paging.value = true
    requestedFilter.value = filter
    error.value = ''
  }
  try {
    const value = await mailboxApi.hiddenStatus(requestedPage, current.signal, filter, search, selectedConnection, account || undefined)
    if (!active || current.signal.aborted) return
    if (!status.value || value.connectionId !== status.value.connectionId) populateConnection(value)
    if (poolAccountId.value !== (account || undefined)) {
      poolAccountId.value = account || undefined
      claimRequestId.value = undefined
      selectedForPool.value = new Set()
      notice.value = ''
    }
    if (poolFilter.value !== filter || poolSearch.value !== search) {
      poolFilter.value = filter
      poolSearch.value = search
      selectedForPool.value = new Set()
      if (filter === 'consumed') selectingUsed.value = false
    }
    status.value = value
    page.value = value.page
  } catch (cause) {
    if (!current.signal.aborted) error.value = mailboxError(cause)
  } finally {
    if (request === current) {
      request = undefined
      paging.value = false
      requestedFilter.value = undefined
    }
  }
}

async function submit(action: () => Promise<unknown>, refreshPage = 1) {
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    await action()
    await refresh(refreshPage)
  } catch (cause) {
    error.value = mailboxError(cause)
  } finally {
    saving.value = false
  }
}

function populateConnection(value = status.value) {
  const connection = value?.connections.find(item => item.id === value.connectionId)
  mailboxId.value = value?.mailboxId ?? (connection ? '' : props.accounts[0]?.id ?? '')
  region.value = connection?.region
  displayName.value = connection?.displayName ?? ''
  cookie.value = ''
}

function selectConnection(event: Event) {
  const control = event.target as HTMLSelectElement
  const selected = control.value
  if (!selected || selected === connectionId.value || poolBusy.value) return
  control.value = connectionId.value ?? ''
  addingConnection.value = false
  editing.value = false
  cancelConfirmation.value = undefined
  notice.value = ''
  populateConnection()
  void refresh(page.value, poolFilter.value, true, poolSearch.value, selected)
}

function startConnection(add: boolean) {
  addingConnection.value = add
  editing.value = true
  populateConnection()
  if (add) {
    mailboxId.value = ''
    region.value = undefined
    displayName.value = ''
  }
  view.value = 'generate'
}

function closeConnectionForm() {
  addingConnection.value = false
  editing.value = false
  populateConnection()
}

async function connect() {
  const selectedRegion = region.value
  if (poolBusy.value || !mailboxId.value || !cookie.value.trim() || !selectedRegion) return
  const updating = !addingConnection.value ? connectionId.value : undefined
  saving.value = true
  error.value = ''
  notice.value = ''
  const value = cookie.value.trim()
  cookie.value = ''
  try {
    const response = await mailboxApi.connectHidden({ mailboxId: mailboxId.value, region: selectedRegion, cookie: value,
      displayName: displayName.value.trim(), connectionId: updating })
    if (!active) return
    const connectedId = response.headers.get('X-HME-Connection-Id') ?? updating
    await refresh(1, poolFilter.value, false, poolSearch.value, connectedId)
    closeConnectionForm()
    notice.value = 'Apple 网页会话已验证'
  } catch (cause) {
    if (active) error.value = mailboxError(cause)
  } finally {
    saving.value = false
  }
}

function generate() {
  const quantity = batchQuantity.value
  const batchLabel = label.value.trim()
  if (poolBusy.value || quantity == null || !batchLabel || !connectionId.value) return
  void submit(async () => {
    await mailboxApi.generateHidden({ label: batchLabel, count: quantity }, connectionId.value)
    notice.value = '已加入后台队列'
  })
}

function retryGeneration() {
  const id = connectionId.value
  if (id && !poolBusy.value) void submit(() => mailboxApi.retryHidden(id))
}

function changePoolAccount(event: Event) {
  const control = event.target as HTMLSelectElement
  const account = control.value
  control.value = poolAccountId.value ?? ''
  void refresh(1, poolFilter.value, true, poolSearch.value, connectionId.value, account)
}

function changePoolFilter(event: Event) {
  const filter = (event.target as HTMLSelectElement).value as HiddenMailPoolFilter
  void refresh(1, filter, true)
}

function searchPool(value = '') {
  void refresh(1, requestedFilter.value ?? poolFilter.value, true, value.trim())
}

function confirmCancelRetry(accepted: boolean) {
  const target = cancelConfirmation.value
  cancelConfirmation.value = undefined
  if (!accepted || !target || saving.value) return
  void submit(async () => {
    try {
      await mailboxApi.cancelHiddenRetry(target.id)
    } catch (cause) {
      await refresh()
      throw cause
    }
  }, page.value)
}

function canSelect(item: HiddenMailAddress) {
  if (removing.value) return true
  if (selectingUsed.value) return item.poolState !== 'consumed'
  if (selectingAvailable.value) return item.poolState === 'available' && mailboxIds.value.has(item.mailboxId)
  return poolFilter.value === 'review' && item.poolState === 'review' && mailboxIds.value.has(item.mailboxId)
}

function toggleRemoval() {
  removing.value = !removing.value
  selectedForPool.value = new Set()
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

function startExport(all: boolean) {
  const addresses = all ? undefined : [...selectedForPool.value]
  if (poolBusy.value || pendingExport.value || addresses?.length === 0) return
  const attempt = { requestId: crypto.randomUUID(), addresses, poolAccountId: poolAccountId.value }
  pendingExport.value = attempt
  void exportAddresses(attempt)
}

async function exportAddresses(attempt: HiddenMailExportRequest | undefined) {
  if (!attempt || poolBusy.value) return
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    const response = await mailboxApi.exportHiddenAvailable(attempt)
    const text = await response.text()
    if (!active) return
    if (text) {
      const url = URL.createObjectURL(new Blob([text], { type: 'text/plain;charset=utf-8' }))
      try {
        const link = document.createElement('a')
        link.href = url
        link.download = 'icloud-available-addresses.txt'
        link.click()
      } finally {
        setTimeout(() => URL.revokeObjectURL(url), 60_000)
      }
    }
    pendingExport.value = undefined
    selectedForPool.value = new Set()
    notice.value = text ? `已导出并标记 ${text.trimEnd().split('\n').length} 个地址为已使用` : '没有可导出的地址。'
    await refresh()
  } catch (cause) {
    if (active) error.value = `${mailboxError(cause)} 可点击「重试导出」重新下载本次地址。`
  } finally {
    saving.value = false
  }
}

async function copyAvailableAddresses() {
  if (poolBusy.value || !status.value?.availableCount) return
  saving.value = true
  error.value = ''
  notice.value = ''
  try {
    const response = await mailboxApi.copyHiddenAvailable(poolAccountId.value)
    const addresses = (await response.text()).trim().split(/\r?\n/).filter(Boolean)
    if (!active || !dialogOpen.value) return
    if (!addresses.length) {
      notice.value = '没有可复制的地址。'
      await refresh()
      return
    }
    let clipboardWritten = false
    try {
      await navigator.clipboard.writeText(addresses.join('\n'))
      clipboardWritten = true
    } catch {
      // Keep the list accessible for manual copying if clipboard permission was denied.
    }
    if (active && dialogOpen.value) copiedAddresses.value = { addresses, clipboardWritten }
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
      const item = await mailboxApi.claimHiddenAddress(requestId, purpose.value.trim(), poolAccountId.value)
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
    if (confirmation.action === 'remove') {
      const result = await mailboxApi.removeHiddenAddresses(confirmation.addresses, poolAccountId.value)
      removing.value = false
      notice.value = `已从地址池移除 ${result.removed} 个地址`
    } else if (confirmation.action === 'mark-used') {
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

watch([page, poolFilter, poolSearch, poolAccountId], () => {
  if (addressList.value) addressList.value.scrollTop = 0
})

watch(view, (current, previous) => {
  if (previous === 'generate' && current !== 'generate' && editing.value) closeConnectionForm()
  if (current === 'pool' && previous === 'apple') void refresh()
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
  <AppDialog label="iCloud 隐藏邮件地址" :width="920" :open="dialogOpen" :after-close="() => emit('close')"
    transition-name="hme-modal-fade" mask-transition-name="hme-modal-fade">
    <section class="mail-account-form mailbox-surface hme-dialog">
      <header class="mail-account-header hme-header">
        <span class="mail-account-icon"><MailPlus :size="17" aria-hidden="true" /></span>
        <h2>iCloud 隐藏邮件地址</h2>
        <AButton type="text" aria-label="关闭" title="关闭" :disabled="saving && !!pendingExport"
          @click="dialogOpen = false"><X :size="18" aria-hidden="true" /></AButton>
      </header>
      <div v-if="view !== 'inbox'" ref="navigation" class="hme-navigation" role="group" aria-label="隐藏地址功能">
        <AButton type="text" :aria-pressed="view === 'pool'" @click="view = 'pool'">地址池</AButton>
        <AButton type="text" :aria-pressed="view === 'generate'" @click="view = 'generate'">生成地址</AButton>
        <AButton type="text" :aria-pressed="view === 'apple'" @click="view = 'apple'">Apple 地址管理</AButton>
      </div>
      <div :key="view" class="mail-account-fields hme-content" :class="{ 'hme-content-pool': view === 'pool' || view === 'apple' }">
        <MailboxHmeInbox v-if="view === 'inbox' && inbox" :key="inbox.address" :alias="inbox" @back="backToPool" @copy="copy" />
        <div v-if="status && (view === 'generate' || view === 'apple')" class="hme-account-toolbar">
          <template v-if="connectionOptions.length">
            <label for="hme-apple-account">Apple 账号</label>
            <select id="hme-apple-account" :value="connectionId" :disabled="poolBusy || addingConnection" @change="selectConnection">
              <option v-for="option in connectionOptions" :key="option.value" :value="option.value">{{ option.label }}</option>
            </select>
          </template>
          <AButton v-if="status.available && !addingConnection && (connectionOptions.length || view === 'apple')" size="small"
            :disabled="poolBusy" @click="startConnection(true)">新增 Apple 账号</AButton>
        </div>
        <MailboxHmeAppleDirectory v-if="view === 'apple' && status" :key="connectionId ?? ''" :open="dialogOpen && !paging"
          :connection-id="connectionId" :can-manage="!poolBusy && !!status.available && !!connectedEmail && !status.needsAuth"
          :needs-auth="status.needsAuth" @changed="refresh()" @authorize="startConnection(!connectionId)" />
        <p v-if="view !== 'apple' && !status && !error" class="hme-hint" role="status">正在读取隐藏邮件地址…</p>
        <div v-if="job && !addingConnection && (view === 'generate' || view === 'pool' && (pending || job.state === 'cancelled'))" class="mail-card hme-status" role="status" aria-label="批量生成进度">
          <div class="hme-job-summary">
            <ATag :color="job.state === 'complete' ? 'success' : job.state === 'failed' ? 'error' : job.state === 'cancelled' ? undefined : 'processing'">{{ stateNames[job.state] }}</ATag>
            <strong>已生成 {{ job.completedCount }} / {{ job.requestedCount }}</strong>
            <span>{{ job.state === 'cancelled' ? '已取消' : '剩余' }} {{ job.requestedCount - job.completedCount }} 个</span>
          </div>
          <div v-if="job.state === 'waiting'" class="hme-job-retry">
            <p class="hme-hint">
              {{ job.error === 'rate_limited' ? 'Apple 暂时限制创建。' : '暂时无法完成。' }}
              <span>下次重试 <time :datetime="job.nextAttemptAt">{{ new Date(job.nextAttemptAt).toLocaleString('zh-CN') }}</time></span>
            </p>
            <AButton size="small" :disabled="poolBusy" @click="cancelConfirmation = job">取消重试</AButton>
          </div>
          <p v-else-if="job.state === 'failed'" class="hme-hint">已生成的地址仍可使用。可重试剩余部分。</p>
          <AButton v-if="job.state === 'failed' && connectedEmail && status?.available && !status.needsAuth" size="small" :loading="saving"
            :disabled="paging" @click="retryGeneration">重试剩余任务</AButton>
        </div>
        <section v-if="status && view === 'pool'" class="hme-pool" aria-label="匿名地址池">
          <form class="mail-card hme-pool-claim" @submit.prevent="claimAddress">
            <strong>可使用 {{ status.availableCount }} 个</strong>
            <div class="hme-pool-controls">
              <AInput v-model:value="purpose" aria-label="用途备注" placeholder="用途备注（可选）" :maxlength="160" :disabled="poolBusy" />
              <AButton type="primary" class="mail-primary-button" html-type="submit" :loading="saving" :disabled="paging || (!status.availableCount && !claimRequestId)">随机领取</AButton>
            </div>
            <p v-if="!status.availableCount && !claimRequestId" class="hme-hint">生成地址或纳入旧地址后即可领取。</p>
          </form>
          <div class="hme-pool-query hme-pool-filters">
            <select aria-label="所属 Apple 账号" :value="poolAccountId ?? ''" :disabled="poolBusy" @change="changePoolAccount">
              <option value="">全部 Apple 账号</option>
              <option v-for="account in poolAccounts" :key="account.id" :value="account.id">{{ account.name }}</option>
            </select>
            <AInputSearch v-model:value="poolSearchInput" class="hme-address-search" aria-label="搜索地址池邮箱"
              placeholder="输入邮箱地址或片段" enter-button="搜索" :maxlength="254" allow-clear :loading="paging" :disabled="saving"
              @search="searchPool" />
          </div>
          <div class="hme-list-toolbar">
            <div class="hme-pool-filters">
              <label for="hme-pool-filter">地址记录</label>
              <select id="hme-pool-filter" :value="requestedFilter ?? poolFilter" :disabled="poolBusy" @change="changePoolFilter">
                <option value="all">全部地址</option>
                <option value="review">待确认</option>
                <option value="available">可使用</option>
                <option value="awaiting">待来信</option>
                <option value="consumed">已使用</option>
              </select>
            </div>
            <div class="hme-review-actions">
              <span v-if="selectingPool" role="status">已选 {{ selectedForPool.size }} 个</span>
              <AButton v-if="selectingPool" size="small" :disabled="poolBusy || !selectableOnPage.length"
                @click="updatePoolSelection(selectableOnPage, !poolPageSelected)">{{ poolPageSelected ? '取消本页全选' : '全选本页' }}</AButton>
              <AButton v-if="removing" size="small" danger :disabled="poolBusy || !selectedForPool.size"
                @click="poolConfirmation = { action: 'remove', addresses: [...selectedForPool] }">移除所选</AButton>
              <AButton v-else-if="selectingUsed" size="small" type="primary" :disabled="poolBusy || !selectedForPool.size"
                @click="poolConfirmation = { action: 'mark-used', addresses: [...selectedForPool] }">标记为已使用</AButton>
              <AButton v-else-if="poolFilter === 'review'" size="small" :disabled="poolBusy || !selectedForPool.size"
                @click="poolConfirmation = { action: 'admit', addresses: [...selectedForPool] }">纳入地址池</AButton>
              <AButton v-if="selectingAvailable" size="small" :disabled="poolBusy || !!pendingExport || !selectedForPool.size"
                @click="startExport(false)">导出所选</AButton>
              <AButton v-if="!removing && !selectingUsed && (poolFilter === 'all' || selectingAvailable)" size="small"
                :disabled="poolBusy || !!pendingExport || !status.availableCount" @click="startExport(true)">导出全部可使用</AButton>
              <AButton v-if="!removing && !selectingUsed && (poolFilter === 'all' || selectingAvailable)" size="small"
                :disabled="poolBusy || !status.availableCount" @click="copyAvailableAddresses">复制所有可用邮箱</AButton>
              <AButton v-if="!removing && poolFilter !== 'consumed'" size="small" :disabled="poolBusy || (!selectingUsed && !status.total)" @click="toggleUsedSelection">
                {{ selectingUsed ? '结束多选' : '批量标记已使用' }}
              </AButton>
              <AButton v-if="!selectingUsed" size="small" :danger="!removing" :disabled="poolBusy || (!removing && !status.total)"
                @click="toggleRemoval">{{ removing ? '取消移除' : '移除本地记录' }}</AButton>
            </div>
          </div>
          <AButton v-if="pendingExport && !saving" size="small" class="hme-export-retry" :disabled="poolBusy"
            @click="exportAddresses(pendingExport)">重试导出（{{ poolAccountName(pendingExport.poolAccountId) }}）</AButton>
          <ul v-if="status.total" ref="addressList" class="mail-card hme-addresses" aria-label="地址记录列表" :aria-busy="paging" tabindex="0">
            <li v-for="item in status.addresses" :key="item.address">
              <div class="hme-address-info">
                <input v-if="canSelect(item)" type="checkbox" :checked="selectedForPool.has(item.address)"
                  :disabled="poolBusy" :aria-label="`选择 ${item.address}`"
                  @change="updatePoolSelection([item.address], ($event.target as HTMLInputElement).checked)" />
                <div class="hme-address-description">
                  <div class="hme-address-title">
                    <strong>{{ item.address }}</strong>
                    <ATag :color="poolStates[item.poolState].color">{{ poolStates[item.poolState].label }}</ATag>
                  </div>
                  <small class="hme-claim-meta hme-owner">所属 Apple 账号 · {{ poolAccountName(item.poolAccountId) }}</small>
                  <small v-if="item.claimedAt" class="hme-claim-meta"><time :datetime="item.claimedAt">{{ new Date(item.claimedAt).toLocaleString('zh-CN') }}</time><template v-if="item.claimNote"> · {{ item.claimNote }}</template></small>
                  <small v-else-if="!mailboxIds.has(item.mailboxId)" class="hme-claim-meta">转发邮箱未接入</small>
                  <small v-if="item.consumedAt" class="hme-claim-meta">
                    {{ item.consumptionSource === 'manual' ? '手动标记于' : item.consumptionSource === 'sheerid' ? 'SheerID 来信于' : '收信于' }}
                    <time :datetime="item.consumedAt">{{ new Date(item.consumedAt).toLocaleString('zh-CN') }}</time>
                  </small>
                </div>
              </div>
              <div class="hme-view-actions">
                <AButton v-if="item.claimedAt || item.poolState === 'consumed'" size="small" :disabled="paging" @click="copy(item.address)">复制</AButton>
                <AButton v-if="mailboxIds.has(item.mailboxId)" size="small" :disabled="paging" @click="openInbox(item)">查看来信</AButton>
              </div>
            </li>
          </ul>
          <p v-else class="mail-card hme-empty" role="status">{{ poolSearch ? '没有找到匹配的地址，请更换关键词或清空搜索。' : '暂无符合条件的地址。' }}</p>
          <footer class="hme-pool-footer">
            <AppPagination v-if="pages > 1" class="hme-page" :page="page" :pages="pages" :disabled="poolBusy" show-page-summary
              show-less-items @update:page="refresh($event, poolFilter, true)" />
          </footer>
        </section>
        <AAlert v-if="status && view === 'generate' && !status.available" type="info" message="当前工作台尚未启用 iCloud 地址生成。" show-icon />
        <template v-if="view === 'generate' && status?.available">
          <form v-if="showConnection" class="hme-form" @submit.prevent="connect">
            <div class="mail-account-field">
              <label for="hme-apple-name">账号备注</label>
              <AInput id="hme-apple-name" v-model:value="displayName" placeholder="例如个人账号（可选）" :maxlength="64" :disabled="poolBusy" />
            </div>
            <div class="mail-account-field">
              <label for="hme-mailbox">Apple 转发到的收件邮箱</label>
              <ASelect id="hme-mailbox" v-model:value="mailboxId" :options="accountOptions" :disabled="poolBusy || lockBinding" />
              <p v-if="!accounts.length" class="hme-hint">先在邮箱控制台添加接收转发的邮箱。</p>
            </div>
            <div class="mail-account-field">
              <label for="hme-region">iCloud 地区</label>
              <ASelect id="hme-region" v-model:value="region" placeholder="选择 iCloud 网页域名" :disabled="poolBusy || lockBinding" :options="[
                { label: '国际区 · icloud.com', value: 'global' }, { label: '中国区 · icloud.com.cn', value: 'china' },
              ]" />
            </div>
            <div class="mail-account-field">
              <label for="hme-cookie">Apple 网页会话 Cookie</label>
              <AInputPassword id="hme-cookie" v-model:value="cookie" autocomplete="off" :maxlength="16384" :disabled="poolBusy" />
              <p class="hme-hint">在 iCloud+ 登录后，打开「隐藏邮件地址」，输入该请求的 Cookie 请求头值。</p>
            </div>
            <div class="mail-account-actions">
              <AButton v-if="connectionId && (addingConnection || editing && connectedEmail && !status.needsAuth)"
                :disabled="poolBusy" @click="closeConnectionForm">返回</AButton>
              <AButton html-type="submit" type="primary" class="mail-primary-button" :loading="saving"
                :disabled="paging || !mailboxId || !region || !cookie.trim()">验证并连接</AButton>
            </div>
          </form>
          <template v-else-if="connectedEmail">
            <div class="hme-connection">
              <div><span class="hme-hint">转发至</span> <strong>{{ connectedEmail }}</strong></div>
              <AButton size="small" :disabled="poolBusy" @click="startConnection(false)">更新授权</AButton>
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
                <AButton html-type="submit" type="primary" class="mail-primary-button" :loading="saving" :disabled="paging || !label.trim() || !batchQuantity">批量生成</AButton>
              </div>
            </form>
          </template>
        </template>
        <p v-if="notice" class="hme-hint" role="status">{{ notice }}</p>
        <AAlert v-if="error" type="error" :message="error" show-icon />
      </div>
    </section>
  </AppDialog>
  <MailboxHmeCopyDialog v-if="copiedAddresses" :addresses="copiedAddresses.addresses" :pool-account-id="poolAccountId"
    :clipboard-written="copiedAddresses.clipboardWritten" @close="copiedAddresses = undefined" @changed="refresh()" />
  <ConfirmDialog v-if="cancelConfirmation" title="取消批量生成重试" confirm-label="确认取消重试"
    :message="`取消后将结束这批剩余的 ${cancelConfirmation.requestedCount - cancelConfirmation.completedCount} 个地址生成任务，已入池的地址会保留。`"
    @answer="confirmCancelRetry" />
  <ConfirmDialog v-else-if="poolConfirmation?.action === 'admit'" title="纳入地址池" confirm-label="确认纳入"
    :message="`请确认这 ${poolConfirmation.addresses.length} 个旧地址从未使用过。纳入后，随机领取可以分配这些地址。`"
    @answer="confirmPoolAction" />
  <ConfirmDialog v-else-if="poolConfirmation?.action === 'remove'" title="移除本地记录" confirm-label="确认移除"
    :message="`将从工作台地址池移除以下 ${poolConfirmation.addresses.length} 个地址。Apple 地址、历史邮件和使用记录保留。移除后无法从地址池恢复。`"
    @answer="confirmPoolAction">
    <ul class="hme-remove-list" tabindex="0">
      <li v-for="address in poolConfirmation.addresses" :key="address">{{ address }}</li>
    </ul>
  </ConfirmDialog>
  <ConfirmDialog v-else-if="poolConfirmation" title="标记为已使用" confirm-label="确认标记"
    :message="`将 ${poolConfirmation.addresses.length} 个地址标记为已使用。它们会退出随机领取范围，仍可继续收信。`"
    @answer="confirmPoolAction" />
</template>

<style scoped src="./mailbox-account-dialog.css"></style>
<style scoped>
.hme-form, .hme-status { display: grid; gap: 10px; }
.hme-dialog {
  --hme-dialog-height: min(740px, calc(100dvh - 24px));
  --hme-content-fade: 160ms;
  block-size: var(--hme-dialog-height);
  max-block-size: var(--hme-dialog-height);
  color: var(--mail-ink);
  border-radius: var(--mail-card-radius);
}
:global(.hme-modal-fade-enter) { transition: opacity 200ms ease-out; }
:global(.hme-modal-fade-enter-start) { opacity: 0; }
:global(.hme-modal-fade-leave-active) { opacity: 0; transition: opacity 150ms ease-in; }
:global(.hme-modal-fade-leave) { opacity: 1; }
.hme-header { padding-block: 10px; border-color: var(--mail-border); background: var(--mail-account-heading); }
.hme-header h2 { flex: 1; font-size: 17px; }
.hme-header .mail-account-icon { flex-basis: 32px; height: 32px; border-radius: 8px; color: var(--mail-violet); background: var(--mail-violet-tint); }
.hme-header > button { display: grid; place-items: center; color: var(--mail-muted); }
.hme-header > button:hover { color: var(--mail-blue-hover); background: var(--mail-blue-tint); }
.hme-content {
  flex: 1 1 0;
  gap: 10px;
  padding-block: 12px;
  background: var(--mail-page-background);
  animation: hme-content-in var(--hme-content-fade) ease-out;
}
.hme-content-pool { display: flex; flex-direction: column; }
.hme-navigation { display: flex; flex-shrink: 0; flex-wrap: wrap; gap: 6px; border-bottom: 1px solid var(--mail-border); padding: 6px 24px; }
.hme-navigation button:is([aria-pressed='true'], :hover) { color: var(--mail-violet); background: var(--mail-violet-tint); font-weight: 600; }
.hme-connection { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px; }
.hme-connection strong { overflow-wrap: anywhere; }
.hme-account-toolbar { display: flex; flex-shrink: 0; flex-wrap: wrap; align-items: center; gap: 8px; }
.hme-account-toolbar label { font-weight: 600; }
.hme-account-toolbar select { flex: 1 1 220px; min-width: 0; max-width: 100%; height: 34px; padding: 0 8px; border: 1px solid var(--mail-border); border-radius: 7px; background: var(--color-surface); color: var(--mail-ink); font: inherit; }
.hme-generate-fields { display: grid; grid-template-columns: minmax(0, 1fr) 100px; gap: 12px; }
.hme-hint { margin: 0; color: var(--mail-muted); font-size: 13px; }
.hme-status { flex-shrink: 0; padding: 10px 12px; }
.hme-job-summary { display: flex; align-items: center; flex-wrap: wrap; gap: 8px; }
.hme-job-summary :deep(.ant-tag) { margin-inline-end: 0; }
.hme-job-retry { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 6px 12px; }
.hme-job-retry span { display: inline-block; }
.hme-status .ant-btn { justify-self: start; }
.hme-pool {
  display: flex;
  flex-direction: column;
  flex: 1 1 0;
  gap: 8px;
  min-inline-size: 0;
  min-block-size: 0;
}
.hme-pool-claim, .hme-list-toolbar, .hme-pool-footer { flex-shrink: 0; }
.hme-export-retry { flex-shrink: 0; align-self: flex-start; }
.hme-addresses, .hme-empty { flex: 1 1 0; min-block-size: 64px; }
.hme-pool-claim { display: grid; grid-template-columns: auto minmax(0, 1fr); align-items: center; gap: 6px 16px; padding: 10px 12px; border-color: var(--mail-code-border); background: var(--mail-code-background); }
.hme-pool-claim > strong { color: var(--mail-code-ink); font-size: 15px; }
.hme-pool-claim > p { grid-column: 1 / -1; }
.hme-pool-controls { display: grid; grid-template-columns: minmax(0, 1fr) auto; gap: 6px; }
.hme-list-toolbar, .hme-view-actions, .hme-pool-filters, .hme-review-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; }
.hme-list-toolbar { justify-content: space-between; }
.hme-pool-filters { color: var(--mail-muted); font-size: 13px; }
.hme-pool-filters.hme-pool-query { display: grid; grid-template-columns: minmax(0, 2fr) minmax(0, 3fr); flex: none; }
.hme-pool-query select { min-width: 0; width: 100%; text-overflow: ellipsis; }
.hme-remove-list { max-height: 25vh; overflow: auto; margin: 0; padding-left: 18px; overflow-wrap: anywhere; }
.hme-pool-filters label { font-weight: 600; }
.hme-pool-filters select { min-height: 32px; padding: 0 7px; border: 1px solid var(--mail-border); border-radius: 7px; background: #fff; color: var(--mail-ink); font: inherit; }
.hme-review-actions > span { color: var(--mail-muted); }
.hme-addresses { list-style: none; padding: 0; margin: 0; overflow-y: auto; scrollbar-gutter: stable; overscroll-behavior: contain; }
.hme-addresses li {
  display: grid;
  grid-template-columns: minmax(0, 1fr) auto;
  align-items: center;
  gap: 8px;
  min-block-size: 42px;
  padding: 7px 10px;
  animation: hme-content-in var(--hme-content-fade) ease-out;
}
.hme-addresses[aria-busy='true'] { cursor: progress; }
.hme-addresses li + li { border-top: 1px solid var(--mail-border); }
.hme-addresses li:hover { background: var(--mail-row-hover); }
.hme-addresses :deep(.ant-tag-success) { border-color: transparent; background: var(--mail-green-tint); color: var(--mail-green); }
.hme-addresses :deep(.ant-tag-purple) { border-color: transparent; background: var(--mail-violet-tint); color: var(--mail-violet); }
.hme-addresses :deep(.ant-tag-blue) { border-color: transparent; background: var(--mail-blue-tint); color: var(--mail-blue-hover); }
.hme-address-info { display: flex; align-items: flex-start; gap: 8px; min-inline-size: 0; }
.hme-address-info input { flex: none; margin: 4px 0 0; }
.hme-address-description { display: grid; gap: 3px; min-inline-size: 0; }
.hme-address-title { display: flex; flex-wrap: wrap; align-items: center; gap: 4px 8px; min-inline-size: 0; }
.hme-address-title strong { min-inline-size: 0; overflow-wrap: anywhere; }
.hme-address-title :deep(.ant-tag) { margin-inline-end: 0; }
.hme-claim-meta { color: var(--mail-muted); overflow-wrap: anywhere; font-variant-numeric: tabular-nums; }
.hme-empty { display: grid; place-items: center; margin: 0; padding: 18px 12px; text-align: center; color: var(--mail-muted); }
.hme-pool-footer { display: flex; justify-content: flex-end; min-block-size: 32px; }

@keyframes hme-content-in {
  from { opacity: 0.55; }
  to { opacity: 1; }
}

@media (max-width: 560px) {
  .hme-navigation { padding-inline: 16px; }
  .hme-pool-claim { grid-template-columns: minmax(0, 1fr); }
  .hme-addresses li { grid-template-columns: minmax(0, 1fr); }
  .hme-view-actions { justify-content: flex-end; }
  .hme-page :deep(.ant-pagination-item),
  .hme-page :deep(.ant-pagination-jump-prev),
  .hme-page :deep(.ant-pagination-jump-next) { display: none; }
}

@media (prefers-reduced-motion: reduce) {
  :global(.hme-modal-fade-enter), :global(.hme-modal-fade-leave-active) { transition: none; }
  .hme-content, .hme-addresses li { animation: none; }
}
</style>
