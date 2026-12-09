<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Alert as AAlert, Button as AButton, Checkbox as ACheckbox, Dropdown as ADropdown, Input as AInput, Menu as AMenu, MenuItem as AMenuItem, Switch as ASwitch, Tag as ATag } from 'ant-design-vue'
import { Bell, ChevronRight, Copy, Inbox, List, Mail, MailOpen, MoreHorizontal, Pause, Play, Plus, Radio, RefreshCw, Search, UsersRound, Volume2 } from 'lucide-vue-next'
import AppMessage, { type Notice } from '../../shared/AppMessage.vue'
import AppPagination from '../../shared/AppPagination.vue'
import ConfirmDialog from '../../shared/ConfirmDialog.vue'
import ContentLoading from '../../shared/ContentLoading.vue'
import MailboxAccountDialog from './MailboxAccountDialog.vue'
import MailboxBatchAccountDialog from './MailboxBatchAccountDialog.vue'
import MailboxHmeDialog from './MailboxHmeDialog.vue'
import MailboxHiddenRecipient from './MailboxHiddenRecipient.vue'
import MailboxMessageDialog from './MailboxMessageDialog.vue'
import MailboxProviderIcon from './MailboxProviderIcon.vue'
import { mailboxApi, mailboxError, mailFolderLabel, providers, type HiddenMailExportRequest, type MailboxAccount, type MailboxStatus, type MailHistory, type MailProvider, type MailSummary } from './mailbox-api'
import './mailbox-theme.css'

const errors: Record<string, string> = {
  MAIL_AUTH_FAILED: '邮箱拒绝登录，请核对专用凭据和 IMAP 权限。',
  MAIL_CONNECTION_TIMEOUT: '邮箱连接超时或服务器不可达。',
  MAIL_TLS_FAILED: '邮箱服务器证书校验失败。',
  MAIL_CONNECTION_FAILED: '连接或读取收件箱失败，请检查 IMAP 权限。',
  MAIL_KEY_UNAVAILABLE: '凭据加密密钥不可用，请检查后端配置。',
  MAIL_UID_RESET: '邮箱重新分配了邮件编号，已从新的收件位置继续监听。',
  MAIL_SPAM_UNAVAILABLE: '邮箱未通过 IMAP 提供垃圾邮件文件夹。',
  MAIL_FOLDER_PATH_TOO_LONG: '邮箱有路径过长的文件夹，其余文件夹仍会同步。',
  MAIL_BACKFILL_UID_CHANGED: '邮箱文件夹重新分配了邮件编号，可重新补收。',
  MAIL_BACKFILL_LATEST_CHANGED: '邮箱内最新邮件已变化，请重新补收。',
}
const format = new Intl.DateTimeFormat('zh-CN', {
  year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false,
})
const formatTime = (value: string) => format.format(new Date(value))
const compactFormat = new Intl.DateTimeFormat('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hour12: false })
const compactTime = (value: string) => compactFormat.format(new Date(value))
const status = ref<MailboxStatus>()
const history = ref<MailHistory>()
const historyScroller = ref<HTMLElement>()
const accountsPane = ref<HTMLElement>()
const accountsList = ref<HTMLElement>()
const latestMessageButton = ref<HTMLButtonElement>()
const accountQuery = ref('')
const accountProvider = ref<MailProvider | ''>('')
const accountPage = ref(1)
const desktopLayout = window.matchMedia('(min-width: 1071px)')
const accountPageSize = ref(desktopLayout.matches ? 10 : 5)
const page = ref(1)
const filterInput = ref('')
const selectedAccountId = ref('')
const historyFolder = ref('')
const recipient = ref('')
const loadedAccountId = ref('')
const loadedRecipient = ref('')
const loadError = ref('')
const pending = ref(false)
const manualRefreshing = ref(false)
const monitorBusy = ref(false)
const accountBusy = ref<string>()
const accountDialog = ref<{ account?: MailboxAccount }>()
const batchAccountDialog = ref(false)
const hiddenMailDialog = ref(false)
const pendingHiddenExport = ref<HiddenMailExportRequest>()
const knownHiddenAddresses = ref(new Set<string>())
const deleting = ref<{ account: MailboxAccount; deleteHistory: boolean }>()
const clearing = ref<MailboxAccount>()
const batchSelecting = ref(false)
const selectedForRemoval = ref<string[]>([])
const bulkConfirmation = ref<{ ids: string[]; step: 1 | 2; deleteHistory: boolean }>()
const selectingMessages = ref(false)
const selectedMessages = ref(new Set<string>())
const deleteMessageConfirmation = ref<string[]>()
const deletingMessages = ref<string[]>()
const message = ref<MailSummary>()
const notice = ref<Notice>()
const sound = ref(false)
let audio: AudioContext | undefined
let notificationTimer: number | undefined
let interval: number | undefined
let request: AbortController | undefined
let newestCodeId: string | undefined
let messageTrigger: HTMLElement | undefined
let live = true
let hiddenDirectoryRequest: AbortController | undefined
let hiddenDirectoryLoadedAt = 0

const addresses = computed(() => Array.from(new Set([
  ...(selectedAccount.value ? [selectedAccount.value] : status.value?.accounts ?? [])
    .flatMap(account => [account.email, ...account.aliases]),
  ...(history.value?.items.flatMap(item => item.recipients) ?? []),
])))
const total = computed(() => history.value?.total ?? 0)
const pages = computed(() => Math.max(1, Math.ceil(total.value / (history.value?.pageSize ?? 10))))
const visibleMessageIds = computed(() => history.value?.items.map(item => item.id) ?? [])
const currentPageSelected = computed(() => visibleMessageIds.value.length > 0
  && visibleMessageIds.value.every(id => selectedMessages.value.has(id)))
const selectionLoaded = computed(() => loadedAccountId.value === selectedAccountId.value && loadedRecipient.value === recipient.value)
const latest = computed(() => selectionLoaded.value ? status.value?.latestCode : undefined)
const recentMessage = computed(() => selectionLoaded.value ? status.value?.latestMessage : undefined)
const recentHiddenRecipient = computed(() => recentMessage.value ? hiddenRecipientFor(recentMessage.value) : null)
const selectedAccount = computed(() => status.value?.accounts.find(account => account.id === selectedAccountId.value))
const selectedFolder = computed(() => status.value?.folders?.find(folder => folder.path === historyFolder.value))
const selectedMonitorIds = computed(() => new Set(status.value?.selectedAccountIds ?? []))
const enabledAccounts = computed(() => status.value?.accounts.filter(account => account.enabled).length ?? 0)
const refreshableAccounts = computed(() => status.value?.accounts.filter(account => account.enabled && inMonitorScope(account)).length ?? 0)
const newArrivals = computed(() => new Map((status.value?.newArrivals ?? []).map((arrival, index) => [
  arrival.accountId, { messageId: arrival.messageId, index },
])))
const arrivalMessageIds = computed(() => new Set((status.value?.newArrivals ?? []).map(arrival => arrival.messageId)))
const matchingAccounts = computed(() => {
  const selectedProvider = accountProvider.value
  const query = accountQuery.value.trim().toLowerCase()
  const arrivals = newArrivals.value
  const rank = (account: MailboxAccount) => arrivals.get(account.id)?.index
    ?? (arrivals.size + Number(accountState(account).color !== 'success'))
  return (status.value?.accounts ?? []).filter(account => {
    if (selectedProvider && account.provider !== selectedProvider) return false
    return !query || [account.email, ...account.aliases, providers[account.provider].label]
      .some(value => value.toLowerCase().includes(query))
  }).sort((left, right) => rank(left) - rank(right))
})
const newestVisibleArrival = computed(() => newArrivals.value.get(matchingAccounts.value[0]?.id ?? '')?.messageId)
const accountPages = computed(() => Math.max(1, Math.ceil(matchingAccounts.value.length / accountPageSize.value)))
const visibleAccounts = computed(() => {
  const offset = (accountPage.value - 1) * accountPageSize.value
  return matchingAccounts.value.slice(offset, offset + accountPageSize.value)
})
const selectedRemovalIds = computed(() => new Set(selectedForRemoval.value))
const allVisibleForRemoval = computed(() => visibleAccounts.value.length > 0
  && visibleAccounts.value.every(account => selectedRemovalIds.value.has(account.id)))
const accountFilters = [accountQuery, accountProvider, accountPageSize] as const
watch(accountFilters, () => { accountPage.value = 1 })
watch(accountPages, pages => { accountPage.value = Math.min(accountPage.value, pages) })
watch([accountPage, ...accountFilters], () => { if (accountsList.value) accountsList.value.scrollTop = 0 })
watch(newestVisibleArrival, (next, previous) => {
  if (!next || (previous && BigInt(next) <= BigInt(previous))) return
  accountPage.value = 1
  if (accountsList.value) accountsList.value.scrollTop = 0
})
const monitoring = computed(() => status.value?.accounts.some(listensTo) ?? false)
const monitorLabel = computed(() => {
  if (!status.value) return loadError.value ? '状态不可用' : '正在读取状态'
  if (monitoring.value) return status.value.selectedOnly ? `${refreshableAccounts.value} 个邮箱监听中` : '监听中'
  if (!status.value.accounts.length) return '等待添加账号'
  if (!enabledAccounts.value) return '账号已暂停'
  return '监听已停止'
})

function inMonitorScope(account: MailboxAccount) {
  return !status.value?.selectedOnly || selectedMonitorIds.value.has(account.id)
}

function listensTo(account: MailboxAccount) {
  return !!status.value?.listening && status.value.credentialStorageReady && account.enabled && inMonitorScope(account)
}

function accountState(account: MailboxAccount) {
  if (account.backfillState === 'running') return { label: account.backfillLatest ? '补收最新一封中' : '历史补收中', color: 'processing' }
  if (!account.enabled && account.backfillState === 'failed') return { label: '补收失败 · 监听已停止', color: 'error' }
  if (!account.enabled) return { label: '账号已暂停' }
  if (!status.value?.listening) return { label: '监听已停止' }
  if (!inMonitorScope(account)) return { label: '未监听' }
  if (!status.value.credentialStorageReady) return { label: '凭据不可用', color: 'error' }
  if (account.connectionError) return { label: '连接异常', color: 'error' }
  return { label: '监听中', color: 'success' }
}

async function load(replace = false) {
  if (!live || (request && !replace)) return
  request?.abort()
  const current = new AbortController()
  const accountId = selectedAccountId.value
  const address = recipient.value
  const folder = historyFolder.value
  request = current
  if (replace) pending.value = true
  try {
    const [nextStatus, nextPage] = await Promise.all([
      mailboxApi.status(accountId, address, current.signal),
      mailboxApi.history(accountId, address, folder, page.value, current.signal),
    ])
    if (current.signal.aborted) return
    const previousSelection = status.value?.selectedAccountIds ?? []
    const nextSelection = nextStatus.selectedAccountIds ?? []
    const scopeChanged = status.value?.selectedOnly !== nextStatus.selectedOnly || previousSelection.join(',') !== nextSelection.join(',')
    const selectedListeningStarted = nextStatus.listening && nextStatus.selectedOnly
      && (!status.value?.listening || nextSelection.some(id => !previousSelection.includes(id)))
    status.value = nextStatus
    if (selectedForRemoval.value.length) {
      const availableIds = new Set(nextStatus.accounts.map(account => account.id))
      selectedForRemoval.value = selectedForRemoval.value.filter(id => availableIds.has(id))
    }
    if (selectedListeningStarted) {
      accountPage.value = 1
      if (accountsList.value) accountsList.value.scrollTop = 0
    }
    loadError.value = ''
    const found = nextStatus.latestUnfilteredCode?.id ?? ''
    if (!scopeChanged && newestCodeId !== undefined && newestCodeId !== found && found && sound.value
      && !deletingMessages.value?.includes(newestCodeId)) playTone()
    newestCodeId = found
    if (!accountId && scopeChanged && nextSelection.length === 1) {
      setSelection(nextSelection[0]!)
    } else if (accountId && !selectedAccount.value) {
      setSelection('')
    }
    if (accountId !== selectedAccountId.value || address !== recipient.value || folder !== historyFolder.value) return
    history.value = nextPage
    loadedAccountId.value = accountId
    loadedRecipient.value = address
    if (nextStatus.hideMyEmailAvailable && [nextStatus.latestMessage, ...nextPage.items]
      .some(item => item && item.hiddenRecipient === undefined)) void refreshHiddenDirectory()
    if (page.value > pages.value) page.value = pages.value
  } catch (cause) {
    if (!current.signal.aborted) loadError.value = mailboxError(cause)
  } finally {
    if (request === current) {
      request = undefined
      pending.value = false
    }
  }
}

onMounted(() => {
  desktopLayout.addEventListener('change', updateAccountPageSize)
  void load(true)
  interval = window.setInterval(() => {
    if (!document.hidden) void load()
  }, 3000)
  document.addEventListener('visibilitychange', refreshVisible)
})

onBeforeUnmount(() => {
  live = false
  desktopLayout.removeEventListener('change', updateAccountPageSize)
  request?.abort()
  hiddenDirectoryRequest?.abort()
  window.clearInterval(interval)
  window.clearTimeout(notificationTimer)
  void audio?.close()
  document.removeEventListener('visibilitychange', refreshVisible)
})

function updateAccountPageSize(event: MediaQueryListEvent) {
  accountPageSize.value = event.matches ? 10 : 5
}

function refreshVisible() {
  if (!document.hidden) void load(true)
}

async function refreshHiddenDirectory() {
  if (hiddenDirectoryRequest || Date.now() - hiddenDirectoryLoadedAt < 15000) return
  const current = new AbortController()
  hiddenDirectoryRequest = current
  hiddenDirectoryLoadedAt = Date.now()
  try {
    const first = await mailboxApi.hiddenStatus(1, current.signal)
    const directory = new Set(first.addresses.map(item => item.address))
    const pageSize = first.addresses.length
    const pages = pageSize ? Math.ceil(first.total / pageSize) : 0
    for (let page = 2; page <= pages; page++) {
      const result = await mailboxApi.hiddenStatus(page, current.signal)
      for (const item of result.addresses) directory.add(item.address)
    }
    if (!current.signal.aborted) knownHiddenAddresses.value = directory
  } catch {
    // Existing messages can still be viewed if the alias directory is temporarily unavailable.
  } finally {
    hiddenDirectoryRequest = undefined
  }
}

function hiddenRecipientFor(item: MailSummary) {
  if (item.hiddenRecipient !== undefined) return item.hiddenRecipient
  return knownHiddenAddresses.value.has(item.recipient) ? item.recipient : null
}

watch([page, selectedAccountId, recipient, historyFolder], () => {
  if (historyScroller.value) historyScroller.value.scrollTop = 0
  void load(true)
})

watch([selectedAccountId, recipient, historyFolder], () => {
  selectedMessages.value = new Set()
  deleteMessageConfirmation.value = undefined
})

function applyRecipient() {
  const next = filterInput.value.trim().toLowerCase()
  if (next && !/^[^\s@]+@[^\s@]+$/.test(next)) {
    notify('请输入完整的收件地址。', 'error')
    return
  }
  setSelection(selectedAccountId.value, next)
}

function setSelection(accountId: string, address = '') {
  filterInput.value = address
  if (selectedAccountId.value !== accountId) historyFolder.value = ''
  if (selectedAccountId.value !== accountId || recipient.value !== address) {
    history.value = undefined
    page.value = 1
    selectedAccountId.value = accountId
    recipient.value = address
  }
}

function viewAccount(accountId: string) {
  setSelection(accountId)
  const arrival = newArrivals.value.get(accountId)
  if (arrival) void acknowledgeArrival(accountId, arrival.messageId)
}

async function acknowledgeArrival(accountId: string, messageId: string) {
  try {
    await mailboxApi.markArrivalSeen(accountId, messageId)
    await load(true)
  } catch (cause) {
    notify(mailboxError(cause), 'error')
  }
}

function openMail(item: MailSummary) {
  messageTrigger = document.activeElement instanceof HTMLElement ? document.activeElement : undefined
  message.value = { ...item, hiddenRecipient: hiddenRecipientFor(item) }
  const arrival = status.value?.newArrivals.find(entry => entry.messageId === item.id)
  if (arrival) void acknowledgeArrival(arrival.accountId, item.id)
}

async function closeMail() {
  message.value = undefined
  await nextTick()
  const target = messageTrigger?.isConnected ? messageTrigger : latestMessageButton.value
  target?.focus({ preventScroll: true })
  messageTrigger = undefined
}

function changeHistoryFolder() {
  history.value = undefined
  page.value = 1
}

function showAccounts() {
  accountsPane.value?.scrollIntoView({ block: 'start' })
  accountsPane.value?.focus({ preventScroll: true })
}

function notify(text: string, kind: Notice['kind'] = 'success') {
  window.clearTimeout(notificationTimer)
  notice.value = { text, kind }
  if (kind !== 'error') notificationTimer = window.setTimeout(() => { notice.value = undefined }, 2000)
}

async function changeMonitor(listening: boolean, resumeScope = false) {
  if (monitorBusy.value) return
  monitorBusy.value = true
  try {
    await mailboxApi.monitor(listening, resumeScope)
    if (listening && !resumeScope) setSelection('')
    await load(true)
    notify(listening ? (resumeScope ? '已继续监听所选邮箱' : '已开始监听全部已启用账号') : '已停止全部监听')
  } catch (cause) {
    notify(mailboxError(cause), 'error')
  } finally {
    monitorBusy.value = false
  }
}

async function changeAccountMonitor(account: MailboxAccount, listening: boolean) {
  if (monitorBusy.value || accountBusy.value) return
  monitorBusy.value = true
  try {
    await mailboxApi.accountMonitor(account.id, listening)
    await load(true)
    if (listening) {
      setSelection(account.id)
      accountPage.value = 1
      if (accountsList.value) accountsList.value.scrollTop = 0
    }
    notify(listening ? '已开始监听此邮箱' : '已停止监听此邮箱')
  } catch (cause) {
    notify(mailboxError(cause), 'error')
  } finally {
    monitorBusy.value = false
  }
}

async function refreshNow() {
  manualRefreshing.value = true
  try {
    await mailboxApi.refresh()
    await load(true)
    notify('已请求刷新邮箱', 'info')
  } catch (cause) {
    notify(mailboxError(cause), 'error')
  } finally {
    manualRefreshing.value = false
  }
}

async function accountAction(account: MailboxAccount, operation: 'test' | 'toggle' | 'backfill' | 'latest' | 'clear' | 'remove', deleteHistory = false) {
  if (accountBusy.value) return
  accountBusy.value = account.id
  try {
    if (operation === 'test') {
      const tested = await mailboxApi.test(account.id)
      notify(tested.spamError ? '收件箱连接成功，垃圾邮件连接请查看账号状态' : '邮箱连接成功')
    } else if (operation === 'toggle') {
      await mailboxApi.enable(account.id, !account.enabled)
      notify(account.enabled ? '已暂停该账号' : '已恢复该账号')
    } else if (operation === 'backfill' || operation === 'latest') {
      const latest = operation === 'latest'
      await (latest ? mailboxApi.backfillLatest(account.id) : mailboxApi.backfill(account.id))
      setSelection(account.id)
      historyFolder.value = ''
      notify(latest ? '正在补收最新一封，完成后保持停止监听' : '已启动历史补收，完成后自动停止监听')
    } else if (operation === 'clear') {
      await mailboxApi.clearLocalMessages(account.id)
      notify('已清空工作台保存的邮件')
    } else {
      await mailboxApi.remove(account.id, deleteHistory)
      notify(deleteHistory ? '已移除账号并删除工作台历史邮件' : '已移除账号，历史邮件已保留')
    }
  } catch (cause) {
    notify(mailboxError(cause), 'error')
  } finally {
    accountBusy.value = undefined
    await load(true)
  }
}

function accountSaved() {
  notify(accountDialog.value?.account ? '邮箱账号已更新' : '连接成功，账号已添加')
  accountDialog.value = undefined
  void load(true)
}

function confirmRemove(accepted: boolean) {
  const confirmation = deleting.value
  deleting.value = undefined
  if (accepted && confirmation) void accountAction(confirmation.account, 'remove', confirmation.deleteHistory)
}

function confirmClear(accepted: boolean) {
  const account = clearing.value
  clearing.value = undefined
  if (accepted && account) void accountAction(account, 'clear')
}

function toggleMessageSelection() {
  selectingMessages.value = !selectingMessages.value
  selectedMessages.value = new Set()
}

function selectMessages(ids: string[], selected: boolean) {
  const updated = new Set(selectedMessages.value)
  for (const id of ids) {
    if (selected) updated.add(id)
    else updated.delete(id)
  }
  if (updated.size > 1000) {
    notify('一次最多删除 1000 封邮件。', 'error')
    return
  }
  selectedMessages.value = updated
}

async function confirmDeleteMessages(accepted: boolean) {
  const ids = deleteMessageConfirmation.value
  deleteMessageConfirmation.value = undefined
  if (!accepted || !ids?.length || deletingMessages.value) return
  deletingMessages.value = ids
  try {
    const result = await mailboxApi.deleteMessages(ids)
    if (message.value && ids.includes(message.value.id)) closeMail()
    toggleMessageSelection()
    await load(true)
    notify(result.deleted ? `已删除 ${result.deleted} 封工作台邮件` : '所选邮件已移除。')
  } catch (cause) {
    notify(mailboxError(cause), 'error')
  } finally {
    deletingMessages.value = undefined
  }
}

function toggleBatchSelecting() {
  batchSelecting.value = !batchSelecting.value
  selectedForRemoval.value = []
}

function changeRemovalSelection(ids: string[], selected: boolean) {
  const updated = new Set(selectedForRemoval.value)
  for (const id of ids) {
    if (selected) updated.add(id)
    else updated.delete(id)
  }
  if (updated.size > 1000) {
    notify('一次最多移除 1000 个邮箱账号。', 'error')
    return
  }
  selectedForRemoval.value = [...updated]
}

function selectAccountCard(id: string) {
  if (batchSelecting.value) changeRemovalSelection([id], !selectedRemovalIds.value.has(id))
  else viewAccount(id)
}

async function confirmBatchRemoval(accepted: boolean) {
  const confirmation = bulkConfirmation.value
  if (!confirmation || !accepted) {
    bulkConfirmation.value = undefined
    return
  }
  if (confirmation.step === 1) {
    bulkConfirmation.value = { ...confirmation, step: 2 }
    return
  }
  bulkConfirmation.value = undefined
  if (accountBusy.value) return
  accountBusy.value = 'batch-remove'
  try {
    await mailboxApi.removeAccounts(confirmation.ids, confirmation.deleteHistory)
    notify(`已移除 ${confirmation.ids.length} 个邮箱账号，${confirmation.deleteHistory ? '已删除对应的工作台历史邮件' : '历史邮件已保留'}`)
    toggleBatchSelecting()
  } catch (cause) {
    notify(mailboxError(cause), 'error')
  } finally {
    accountBusy.value = undefined
    await load(true)
  }
}

async function copy(value: string, type: '验证码' | '链接' | '邮箱地址') {
  try {
    await navigator.clipboard.writeText(value)
    notify(`${type}已复制`)
  } catch {
    notify('未能访问剪贴板，请检查浏览器权限或安全连接。', 'error')
  }
}

async function toggleSound(enabled: boolean) {
  if (!enabled) {
    sound.value = false
    return
  }
  try {
    audio ??= new AudioContext()
    await audio.resume()
    sound.value = true
  } catch {
    notify('浏览器暂时无法播放提示音。', 'error')
  }
}

function playTone() {
  if (!audio || audio.state !== 'running') return
  const tone = audio.createOscillator()
  const volume = audio.createGain()
  tone.frequency.value = 740
  volume.gain.setValueAtTime(0.09, audio.currentTime)
  volume.gain.exponentialRampToValueAtTime(0.001, audio.currentTime + 0.25)
  tone.connect(volume).connect(audio.destination)
  tone.start()
  tone.stop(audio.currentTime + 0.25)
}
</script>

<template>
  <section class="mailbox-view mailbox-surface" aria-label="邮箱控制台">
    <AppMessage :notice="notice" @close="notice = undefined" />
    <header class="mailbox-heading">
      <div class="mail-heading-title">
        <span class="mail-heading-icon"><Inbox :size="22" /></span>
        <div>
          <h1>邮箱控制台</h1>
          <p class="mail-presence" :class="{ 'is-active': monitoring }" role="status"><span aria-hidden="true"></span>{{ monitorLabel }}</p>
        </div>
      </div>
      <div class="mail-actions">
        <div class="mail-sound"><Volume2 :size="16" /><span>提示音</span><ASwitch size="small" :checked="sound" aria-label="验证码提示音" @change="checked => toggleSound(checked === true)" /></div>
        <AButton class="mail-mobile-accounts" @click="showAccounts">邮箱账号</AButton>
        <AButton :loading="manualRefreshing" :disabled="!refreshableAccounts" @click="refreshNow"><RefreshCw :size="15" />立即刷新</AButton>
        <AButton v-if="status?.selectedOnly" :disabled="monitorBusy || !enabledAccounts" @click="changeMonitor(true)">恢复全部监听</AButton>
        <AButton :type="status?.listening ? 'default' : 'primary'"
          :disabled="!status?.listening && !refreshableAccounts"
          :loading="monitorBusy" @click="changeMonitor(!status?.listening, !!status?.selectedOnly)">
          <Pause v-if="status?.listening" :size="15" /><Play v-else :size="15" />
          {{ status?.listening ? '停止全部监听' : status?.selectedOnly ? '继续所选监听' : '开始全部监听' }}
        </AButton>
      </div>
    </header>

    <AAlert v-if="loadError" type="error" :message="loadError" show-icon />
    <AAlert v-if="status && !status.credentialStorageReady" type="warning" show-icon
      message="邮箱凭据加密尚未配置，请在工作台后端配置后添加账号。" />

    <div class="mail-arrival" :class="{ 'has-arrival': status?.latestArrival }" aria-label="新邮件提醒">
      <Bell :size="18" aria-hidden="true" />
      <span role="status">{{ status?.latestArrival ? `${newArrivals.size} 个邮箱有新邮件` : '暂无新邮件提醒' }}</span>
      <AButton v-if="status?.latestArrival" type="primary" class="mail-primary-button" size="small"
        @click="openMail(status.latestArrival)">查看新邮件<ChevronRight :size="15" aria-hidden="true" /></AButton>
    </div>

    <div class="mailbox-grid">
      <section class="mail-card mail-code" aria-labelledby="mail-latest-heading">
        <header class="mail-code-head">
          <h2 id="mail-latest-heading">最新验证码</h2>
          <span v-if="latest" class="mail-code-source" :class="{ 'is-spam': latest.sourceFolder === 'spam' }" :title="latest.remoteFolder">
            {{ mailFolderLabel(latest.sourceFolder, latest.remoteFolder) }}
          </span>
        </header>
        <div v-if="latest?.code" class="mail-code-content">
          <div class="mail-code-main">
            <output class="mail-code-digits" aria-label="最新验证码"><span v-for="(digit, index) in latest.code" :key="index">{{ digit }}</span></output>
            <div class="mail-code-meta">
              <strong :title="latest.recipient">{{ latest.recipient }}</strong>
              <time :datetime="latest.receivedAt">{{ formatTime(latest.receivedAt) }}</time>
            </div>
          </div>
          <div class="mail-code-actions">
            <AButton type="primary" class="mail-primary-button mail-code-copy" @click="copy(latest.code, '验证码')"><Copy :size="17" />复制验证码</AButton>
            <AButton type="text" class="mail-code-detail" @click="openMail(latest)">查看邮件<ChevronRight :size="15" /></AButton>
          </div>
        </div>
        <div v-else class="mail-code-wait">
          <Mail :size="25" />
          <div>
            <p>{{ pending ? '正在读取验证码' : (selectedAccount || recipient) ? '当前筛选暂无验证码' : '暂无验证码' }}</p>
            <p v-if="recipient && !selectedAccount" class="mail-code-wait-recipient" :title="recipient">{{ recipient }}</p>
          </div>
        </div>
      </section>

      <section class="mail-card mail-recent" aria-labelledby="mail-recent-heading" :aria-busy="pending && !recentMessage">
        <header class="mail-recent-head">
          <h2 id="mail-recent-heading">最新邮件</h2>
          <span v-if="recentMessage" class="mail-folder-badge" :class="{ 'is-spam': recentMessage.sourceFolder === 'spam' }" :title="recentMessage.remoteFolder">
            {{ mailFolderLabel(recentMessage.sourceFolder, recentMessage.remoteFolder) }}
          </span>
        </header>
        <button v-if="recentMessage" ref="latestMessageButton" type="button" class="mail-recent-open"
          :class="{ 'has-new': arrivalMessageIds.has(recentMessage.id) }" @click="openMail(recentMessage)">
          <span class="mail-recent-icon"><MailOpen :size="19" aria-hidden="true" /></span>
          <span class="mail-recent-content">
            <span class="mail-recent-subject">
              <strong :title="recentMessage.subject">{{ recentMessage.subject || '无主题' }}</strong>
              <span v-if="arrivalMessageIds.has(recentMessage.id)" class="mail-account-new" aria-label="新邮件">New</span>
            </span>
            <span class="mail-recent-sender" :title="recentMessage.sender">{{ recentMessage.sender || '未知发件人' }}</span>
            <MailboxHiddenRecipient v-if="recentHiddenRecipient" :address="recentHiddenRecipient" />
          </span>
          <time :datetime="recentMessage.receivedAt" :title="formatTime(recentMessage.receivedAt)">{{ compactTime(recentMessage.receivedAt) }}</time>
          <ChevronRight :size="17" aria-hidden="true" />
        </button>
        <p v-else class="mail-recent-empty">{{ pending ? '正在读取邮件' : '暂无邮件' }}</p>
      </section>

      <section class="mail-card mail-history" aria-labelledby="mail-history-heading">
        <header class="mail-card-head">
          <div><h2 id="mail-history-heading"><List :size="16" aria-hidden="true" />收件记录</h2><p>{{ total }} 封{{ selectedAccount || recipient ? '符合筛选' : '已收取' }}的邮件</p></div>
          <div class="mail-history-actions">
            <form class="mail-filter" aria-label="按收件地址筛选" @submit.prevent="applyRecipient">
              <AInput v-model:value="filterInput" list="mail-recipient-options" :maxlength="254" inputmode="email"
                aria-label="收件地址" :placeholder="selectedAccount ? '该邮箱的全部收件地址' : '全部收件地址'" />
              <datalist id="mail-recipient-options"><option v-for="address in addresses" :key="address" :value="address" /></datalist>
              <AButton html-type="submit" aria-label="筛选收件地址"><Search :size="15" />筛选</AButton>
              <AButton v-if="recipient" type="text" @click="setSelection(selectedAccountId)">清除</AButton>
            </form>
            <AButton :aria-pressed="selectingMessages" :disabled="!!deletingMessages || (!selectingMessages && !total)"
              @click="toggleMessageSelection">{{ selectingMessages ? '结束多选' : '多选邮件' }}</AButton>
          </div>
        </header>
        <div v-if="selectedAccount && status?.folders?.length" class="mail-folder-filter">
          <label for="mail-history-folder">邮件文件夹</label>
          <select id="mail-history-folder" v-model="historyFolder" @change="changeHistoryFolder">
            <option value="">全部文件夹</option>
            <option v-for="folder in status.folders" :key="folder.path" :value="folder.path">{{ mailFolderLabel(folder.source, folder.path) }}</option>
          </select>
          <p v-if="selectedFolder?.error" class="mail-folder-error" role="status">文件夹 · {{ errors[selectedFolder.error] ?? '暂时无法读取。' }}</p>
        </div>
        <div v-if="selectingMessages" class="mail-message-selection">
          <span role="status">已选 {{ selectedMessages.size }} 封</span>
          <AButton :disabled="pending || !!deletingMessages || !visibleMessageIds.length"
            @click="selectMessages(visibleMessageIds, !currentPageSelected)">{{ currentPageSelected ? '取消本页全选' : '全选本页' }}</AButton>
          <AButton danger :loading="!!deletingMessages" :disabled="!selectedMessages.size"
            @click="deleteMessageConfirmation = [...selectedMessages]">删除所选</AButton>
        </div>
        <div ref="historyScroller" class="mail-history-scroll" :aria-busy="pending">
          <ContentLoading v-if="pending && !history" />
          <div v-else-if="!history?.items.length" class="mail-empty">
            <Mail :size="26" /><p>{{ selectedAccount || recipient ? '当前筛选暂无邮件' : '暂无邮件' }}</p>
          </div>
          <ul v-else class="mail-list">
            <li v-for="item in history.items" :key="item.id" class="mail-list-item" :class="{ 'is-selected': selectedMessages.has(item.id) }">
              <label v-if="selectingMessages" class="mail-message-checkbox">
                <input type="checkbox" :checked="selectedMessages.has(item.id)" :disabled="pending || !!deletingMessages"
                  :aria-label="`选择邮件：${item.subject || '无主题'}`"
                  @change="selectMessages([item.id], ($event.target as HTMLInputElement).checked)" />
              </label>
              <button type="button" class="mail-row" @click="openMail(item)">
                <span class="mail-row-mark"><Mail :size="16" /></span>
                <span class="mail-row-content">
                  <span class="mail-row-subject"><strong>{{ item.subject || '无主题' }}</strong><span v-if="arrivalMessageIds.has(item.id)" class="mail-account-new" aria-label="新邮件">New</span></span>
                  <span class="mail-row-sender" :title="`${item.sender} · ${item.recipient}`">{{ item.sender || '未知发件人' }}<template v-if="!recipient && !hiddenRecipientFor(item)"> · {{ item.recipient }}</template></span>
                  <MailboxHiddenRecipient v-if="hiddenRecipientFor(item)" :address="hiddenRecipientFor(item)!" />
                </span>
                <span class="mail-row-meta">
                  <time :datetime="item.receivedAt" :title="formatTime(item.receivedAt)">{{ compactTime(item.receivedAt) }}</time>
                  <ATag class="mail-row-folder" :title="item.remoteFolder" :color="item.sourceFolder === 'spam' ? 'orange' : undefined">
                    {{ mailFolderLabel(item.sourceFolder, item.remoteFolder) }}
                  </ATag>
                </span>
              </button>
              <AButton v-if="item.code" class="mail-history-code"
                :aria-label="`复制「${item.subject || '无主题'}」的验证码`" @click="copy(item.code, '验证码')">
                {{ item.code }}<Copy :size="13" aria-hidden="true" />
              </AButton>
            </li>
          </ul>
        </div>
        <footer class="mail-history-footer">
          <AppPagination v-model:page="page" :pages="pages" :total="total" :page-size="history?.pageSize ?? 10"
            :disabled="pending || total === 0" show-page-summary />
        </footer>
      </section>

      <aside ref="accountsPane" class="mail-card mail-accounts" tabindex="-1" aria-labelledby="mail-accounts-heading">
          <header class="mail-card-head">
            <div><h2 id="mail-accounts-heading"><UsersRound :size="16" aria-hidden="true" />邮箱账号</h2><p>{{ enabledAccounts }} 个已启用</p></div>
            <div class="mail-account-buttons">
              <AButton :disabled="!status?.credentialStorageReady" @click="accountDialog = {}"><Plus :size="15" />添加账号</AButton>
              <AButton :disabled="!status?.credentialStorageReady" @click="batchAccountDialog = true">批量导入</AButton>
              <AButton v-if="status?.accounts.length" :disabled="!!accountBusy" :aria-pressed="batchSelecting"
                @click="toggleBatchSelecting">{{ batchSelecting ? '结束多选' : '多选账号' }}</AButton>
              <AButton v-if="status?.hideMyEmailAvailable" @click="hiddenMailDialog = true">隐藏邮件地址</AButton>
            </div>
          </header>
          <div class="mail-account-filters">
            <div class="mail-account-filter">
              <label for="mail-account-search">搜索邮箱账号</label>
              <AInput id="mail-account-search" v-model:value="accountQuery" allow-clear placeholder="邮箱地址或别名">
                <template #prefix><Search :size="15" aria-hidden="true" /></template>
              </AInput>
            </div>
            <div class="mail-account-filter">
              <label for="mail-account-provider">邮箱服务商</label>
              <select id="mail-account-provider" v-model="accountProvider">
                <option value="">全部服务商</option>
                <option v-for="(provider, name) in providers" :key="name" :value="name">{{ provider.label }}</option>
              </select>
            </div>
          </div>
          <div v-if="batchSelecting" class="mail-batch-remove-toolbar">
            <span>已选 {{ selectedForRemoval.length }} 个</span>
            <AButton size="small" :disabled="!!accountBusy || !visibleAccounts.length"
              @click="changeRemovalSelection(visibleAccounts.map(account => account.id), !allVisibleForRemoval)">
              {{ allVisibleForRemoval ? '取消本页' : '全选本页' }}
            </AButton>
            <AButton size="small" danger :disabled="!!accountBusy || !selectedForRemoval.length"
              @click="bulkConfirmation = { ids: [...selectedForRemoval], step: 1, deleteHistory: false }">批量移除</AButton>
          </div>
          <button class="mail-all-addresses" type="button" :aria-pressed="!selectedAccountId && !recipient" @click="setSelection('')">
            <Inbox :size="16" />全部收件地址<ChevronRight :size="15" />
          </button>
          <div v-if="!status?.accounts.length" class="mail-empty">添加收件账号后开始接收新邮件。</div>
          <div v-else-if="!matchingAccounts.length" class="mail-empty">没有符合筛选条件的邮箱账号。</div>
          <ul v-else ref="accountsList" class="mail-account-list">
            <li v-for="account in visibleAccounts" :key="account.id" class="mail-account"
              :class="{ 'is-selected': batchSelecting ? selectedRemovalIds.has(account.id) : selectedAccountId === account.id, 'has-new': newArrivals.has(account.id) }"
              @click="selectAccountCard(account.id)">
              <div class="mail-account-title">
                <input v-if="batchSelecting" type="checkbox" class="mail-account-checkbox" :checked="selectedRemovalIds.has(account.id)"
                  :disabled="!!accountBusy" :aria-label="`选择 ${account.email}`" @click.stop @change="selectAccountCard(account.id)" />
                <MailboxProviderIcon :provider="account.provider" />
                <button class="mail-account-address" type="button" :aria-pressed="selectedAccountId === account.id"
                  :title="`查看 ${account.email} 的收件记录`" @click.stop="selectAccountCard(account.id)">
                  {{ account.email }}
                </button>
                <span v-if="newArrivals.has(account.id)" class="mail-account-new" title="有新邮件">New</span>
                <AButton type="text" class="icon-button" :aria-label="`复制邮箱地址 ${account.email}`" title="复制邮箱地址"
                  @click.stop="copy(account.email, '邮箱地址')"><Copy :size="15" aria-hidden="true" /></AButton>
                <AButton v-if="!listensTo(account)" type="text" class="icon-button"
                  :disabled="monitorBusy || !!accountBusy || !status.credentialStorageReady || account.backfillState === 'running'"
                  :aria-label="`开始监听 ${account.email}`" title="开始监听此邮箱" @click.stop="changeAccountMonitor(account, true)"><Radio :size="16" aria-hidden="true" /></AButton>
                <ADropdown :trigger="['click']">
                  <AButton type="text" class="icon-button" :aria-label="`管理 ${account.email}`" :disabled="!!accountBusy" @click.stop>
                    <MoreHorizontal :size="18" />
                  </AButton>
                  <template #overlay>
                    <AMenu>
                      <AMenuItem key="test" @click="accountAction(account, 'test')">测试连接</AMenuItem>
                      <AMenuItem key="edit" @click="accountDialog = { account }">编辑</AMenuItem>
                      <AMenuItem key="backfill" :disabled="!status.credentialStorageReady || account.backfillState === 'running'"
                        @click="accountAction(account, 'backfill')">补收全部历史邮件</AMenuItem>
                      <AMenuItem key="latest" :disabled="!status.credentialStorageReady || account.backfillState === 'running'"
                        @click="accountAction(account, 'latest')">补收最新一封</AMenuItem>
                      <AMenuItem key="toggle" :disabled="account.backfillState === 'running'"
                        @click="accountAction(account, 'toggle')">{{ account.enabled ? '暂停' : '恢复' }}</AMenuItem>
                      <AMenuItem key="clear" danger @click="clearing = account">清空工作台邮件</AMenuItem>
                      <AMenuItem key="remove" danger @click="deleting = { account, deleteHistory: false }">移除</AMenuItem>
                    </AMenu>
                  </template>
                </ADropdown>
              </div>
              <div class="mail-account-meta">
                <span>{{ providers[account.provider].label }}</span>
                <ATag :color="accountState(account).color">{{ accountState(account).label }}</ATag>
                <AButton v-if="listensTo(account)" type="text" size="small" class="mail-account-stop"
                  :disabled="monitorBusy || !!accountBusy" :aria-label="`停止监听 ${account.email}`"
                  @click.stop="changeAccountMonitor(account, false)"><Pause :size="13" aria-hidden="true" />停止监听</AButton>
              </div>
              <p v-if="listensTo(account) && account.connectionError" class="mail-account-error" role="status">{{ errors[account.connectionError] ?? '收件暂时失败。' }}</p>
              <p v-if="listensTo(account) && account.watchSpam && account.spamError" class="mail-account-error">
                垃圾邮件 · {{ errors[account.spamError] ?? '暂时无法收取。' }}
              </p>
              <p v-if="account.folderDiscoveryError" class="mail-account-error">
                {{ errors[account.folderDiscoveryError] ?? '暂时无法列出全部文件夹。' }}
              </p>
              <p v-if="account.backfillError && !account.enabled" class="mail-account-error">
                {{ account.backfillLatest ? '补收最新一封' : '历史补收' }} · {{ account.backfillError === 'MAIL_FOLDER_PATH_TOO_LONG' ? '邮箱有路径过长的文件夹，无法完整补收。'
                  : errors[account.backfillError] ?? '暂时无法补收，请重试。' }}
              </p>
              <details v-if="account.aliases.length" class="mail-aliases">
                <summary @click.stop>{{ account.aliases.length }} 个收件别名</summary>
                <button v-for="alias in account.aliases" :key="alias" type="button"
                  :aria-pressed="selectedAccountId === account.id && recipient === alias" @click.stop="setSelection(account.id, alias)">{{ alias }}</button>
              </details>
            </li>
          </ul>
          <nav v-if="accountPages > 1" class="mail-accounts-footer" aria-label="邮箱账号分页">
            <AppPagination v-model:page="accountPage" :pages="accountPages" :page-size="accountPageSize"
              :total="matchingAccounts.length" show-page-summary />
          </nav>
      </aside>
    </div>
    <MailboxAccountDialog v-if="accountDialog" :account="accountDialog.account" @close="accountDialog = undefined" @saved="accountSaved" />
    <MailboxBatchAccountDialog v-if="batchAccountDialog" :accounts="status?.accounts ?? []"
      @close="batchAccountDialog = false" @finished="load(true)" />
    <MailboxHmeDialog v-if="hiddenMailDialog" v-model:pending-export="pendingHiddenExport"
      :accounts="status?.accounts ?? []" @close="hiddenMailDialog = false" />
    <MailboxMessageDialog v-if="message" :key="message.id" :message="message" :format-time="formatTime"
      @close="closeMail" @copy="copy" />
    <ConfirmDialog v-if="deleting" title="移除邮箱账号" confirm-label="移除"
      :message="`移除 ${deleting.account.email} 后将停止接收该账号的新邮件。原邮箱里的邮件会保留。`" @answer="confirmRemove">
      <ACheckbox v-model:checked="deleting.deleteHistory">同时删除工作台历史邮件</ACheckbox>
    </ConfirmDialog>
    <ConfirmDialog v-if="clearing" title="清空工作台邮件" confirm-label="清空"
      :message="`将删除工作台里 ${clearing.email} 的邮件和验证码记录。原邮箱的邮件会保留，正在进行的补收会结束。`" @answer="confirmClear" />
    <ConfirmDialog v-if="deleteMessageConfirmation" title="删除所选邮件" confirm-label="确认删除"
      :message="`将删除工作台中的 ${deleteMessageConfirmation.length} 封邮件。原邮箱里的邮件会保留。`"
      @answer="confirmDeleteMessages" />
    <ConfirmDialog v-if="bulkConfirmation" :key="bulkConfirmation.step"
      :title="bulkConfirmation.step === 1 ? '确认批量移除' : '再次确认批量移除'"
      :confirm-label="bulkConfirmation.step === 1 ? '继续' : '确认移除'"
      :message="bulkConfirmation.step === 1 ? `已选中 ${bulkConfirmation.ids.length} 个邮箱账号。` : `移除后将停止接收这 ${bulkConfirmation.ids.length} 个账号的新邮件。原邮箱里的邮件会保留。`"
      @answer="confirmBatchRemoval">
      <template v-if="bulkConfirmation.step === 2" #default>
        <ACheckbox v-model:checked="bulkConfirmation.deleteHistory">同时删除工作台历史邮件</ACheckbox>
      </template>
    </ConfirmDialog>
  </section>
</template>

<style scoped>
.mailbox-view {
  display: flex;
  flex: 1;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
  min-height: 0;
  overflow: auto;
  scrollbar-gutter: stable;
  padding: 16px 22px 22px;
  color: var(--mail-ink);
  background: var(--mail-page-background);
}

.mailbox-heading,
.mail-heading-title,
.mail-actions,
.mail-sound {
  display: flex;
  align-items: center;
  gap: 10px;
}

.mailbox-heading { flex-wrap: wrap; justify-content: space-between; }
.mailbox-heading h1 { margin: 0; font-size: 23px; line-height: 1.25; letter-spacing: -.025em; }
.mail-heading-icon {
  display: grid;
  place-items: center;
  flex-shrink: 0;
  width: 42px;
  height: 42px;
  border-radius: 11px;
  color: #fff;
  background: linear-gradient(155deg, #287ee1, #0756c6);
  box-shadow: 0 4px 10px rgb(0 82 185 / 20%);
}

.mail-presence {
  display: flex;
  align-items: center;
  gap: 6px;
  width: fit-content;
  margin: 4px 0 0;
  padding: 2px 8px;
  border-radius: 999px;
  background: #edf0f5;
  color: var(--mail-muted);
  font-size: 12px;
}
.mail-presence > span { width: 7px; height: 7px; border-radius: 50%; background: #7a8799; }
.mail-presence.is-active > span { background: #248a59; }
.mail-presence.is-active { color: var(--mail-green); background: var(--mail-green-tint); }
.mail-actions { flex-wrap: wrap; }
.mail-actions > .ant-btn { min-height: 36px; }
.mail-sound { color: var(--mail-muted); white-space: nowrap; font-size: 13px; }
.mail-mobile-accounts.ant-btn { display: none; }

.mail-arrival {
  position: sticky;
  top: 0;
  z-index: 2;
  display: flex;
  flex-shrink: 0;
  align-items: center;
  gap: 10px;
  min-height: 45px;
  padding: 6px 10px 6px 13px;
  border: 1px solid var(--mail-border);
  border-radius: 12px;
  background: var(--color-surface);
  color: var(--mail-muted);
}
.mail-arrival.has-arrival {
  border-color: #b3d3fd;
  background: linear-gradient(105deg, #e1efff, #f1f5ff);
  color: var(--mail-blue-hover);
  font-weight: 650;
}
.mail-arrival > svg { flex-shrink: 0; }
.mail-arrival > span { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.mail-arrival .ant-btn { flex-shrink: 0; margin-inline-start: auto; min-height: 31px; }

.mailbox-grid {
  display: grid;
  grid-template-areas: 'code accounts' 'recent accounts' 'history accounts';
  grid-template-columns: minmax(0, 1fr) clamp(365px, 42%, 620px);
  grid-template-rows: auto auto minmax(18rem, 1fr);
  gap: 14px;
  flex: 1 0 0;
  min-height: 0;
}

.mail-card h2 { margin: 0; font-size: 16px; line-height: 1.4; }
.mail-card p { margin: 4px 0 0; color: var(--mail-muted); font-size: 13px; }

.mail-code {
  grid-area: code;
  padding: clamp(16px, 2.5vw, 24px);
  border-color: var(--mail-code-border);
  background: var(--mail-code-background);
  color: var(--mail-code-ink);
}
.mail-code-head { display: flex; justify-content: space-between; align-items: center; gap: 8px; min-block-size: 26px; }
.mail-code-head h2 { font-size: 17px; }
.mail-code p { overflow-wrap: anywhere; }
.mail-code-source {
  min-width: 0;
  max-width: 52%;
  padding: 3px 9px;
  border-radius: 999px;
  color: var(--mail-blue-hover);
  background: #fff;
  font-size: 12px;
  line-height: 20px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.mail-code-source.is-spam { background: var(--mail-amber-tint); color: var(--mail-amber); }
.mail-code-content, .mail-code-wait { min-block-size: 124px; }
.mail-code-content { display: flex; justify-content: space-between; align-items: flex-end; gap: 14px 22px; }
.mail-code-main { flex: 1; min-width: 0; }
.mail-code-meta { display: flex; align-items: baseline; gap: 12px; font-size: 13px; white-space: nowrap; }
.mail-code-meta strong { overflow: hidden; text-overflow: ellipsis; }
.mail-code-meta time { flex-shrink: 0; color: var(--mail-muted); }
.mail-code-actions { display: flex; flex: 0 0 auto; flex-direction: column; gap: 4px; }
.mail-code-copy.ant-btn {
  min-height: 44px;
  padding-inline: 18px;
  font-weight: 650;
}
.mail-code-detail.ant-btn { min-height: 34px; color: var(--mail-blue-hover); }
.mail-code-detail.ant-btn:hover { color: var(--mail-blue-hover); background: rgb(255 255 255 / 65%); }
.mail-code-wait { display: flex; align-items: center; gap: 10px; color: var(--mail-blue-hover); }
.mail-code-wait > svg { flex-shrink: 0; }
.mail-code-wait > div { min-width: 0; }
.mail-code-wait p { margin: 0; }
.mail-code-wait-recipient { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }

.mail-recent { grid-area: recent; padding: 10px 13px; border-color: #d4eae1; background: linear-gradient(122deg, #ecf9f3, #fff 64%); }
.mail-recent-head { display: flex; min-width: 0; justify-content: space-between; align-items: center; gap: 10px; min-block-size: 24px; margin-block-end: 7px; }
.mail-recent-open, .mail-recent-empty { min-block-size: 86px; }
.mail-recent-open {
  display: grid;
  grid-template-columns: auto minmax(0, 1fr) auto auto;
  align-items: center;
  gap: 10px;
  width: 100%;
  padding: 7px 10px;
  border: 1px solid var(--mail-border);
  border-radius: 9px;
  color: var(--mail-ink);
  background: #fff;
  text-align: start;
  font: inherit;
  cursor: pointer;
}
.mail-recent-open.has-new { border-color: #a5c8ed; background: var(--mail-blue-tint); }
.mail-recent-open:is(:hover, :focus-visible) { border-color: var(--mail-blue); background: #f2f7ff; }
.mail-recent-icon { display: grid; width: 34px; height: 34px; place-items: center; border-radius: 9px; color: var(--mail-green); background: var(--mail-green-tint); }
.mail-recent-content { display: grid; gap: 2px; min-width: 0; line-height: 1.4; }
.mail-recent-content :deep(.mail-hidden-recipient) { flex-wrap: nowrap; }
.mail-recent-content :deep(.mail-hidden-address) { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.mail-recent-subject, .mail-row-subject { display: flex; align-items: center; gap: 6px; min-width: 0; }
.mail-recent-subject strong { font-size: 14px; }
.mail-recent-subject strong, .mail-recent-sender, .mail-row-subject strong, .mail-row-sender { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.mail-recent-sender, .mail-recent-open time, .mail-recent-open > svg { color: var(--mail-muted); font-size: 12px; }
.mail-recent-open time { white-space: nowrap; }
.mail-recent p.mail-recent-empty { display: flex; align-items: center; margin: 0; }

.mail-history, .mail-accounts { display: flex; flex-direction: column; }
.mail-history { grid-area: history; }
.mail-card-head { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 10px; padding: 14px 15px; }
.mail-card-head h2 { display: flex; align-items: center; gap: 6px; }
.mail-history .mail-card-head svg { color: var(--mail-blue); }
.mail-accounts .mail-card-head { border-radius: 17px 17px 0 0; background: var(--mail-account-heading); }
.mail-accounts .mail-card-head h2 svg { color: var(--mail-violet); }
.mail-folder-filter { display: flex; flex-wrap: wrap; align-items: center; gap: 5px 8px; margin: 0 15px 8px; font-size: 12px; }
.mail-folder-filter select { max-width: 100%; min-width: 0; }
.mail-folder-filter .mail-folder-error { flex-basis: 100%; margin: 0; color: var(--color-danger); overflow-wrap: anywhere; }
.mail-history-scroll, .mail-account-list { min-height: 0; overflow: auto; scrollbar-gutter: stable; }
.mail-history-scroll { flex: 1 1 0; scroll-padding-block: 6px; }
.mail-history-footer, .mail-accounts-footer { padding: 9px 14px; border-top: 1px solid var(--color-border); }
.mail-history-actions, .mail-message-selection { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; min-width: 0; }
.mail-history-actions { justify-content: flex-end; }
.mail-message-selection { margin: 0 14px 8px; padding: 7px 9px; border-radius: 8px; background: #f3f7ff; }
.mail-message-selection > span { margin-inline-end: auto; color: var(--mail-muted); font-size: 12px; }
.mail-message-checkbox { flex: none; display: grid; place-items: center; align-self: stretch; width: 34px; cursor: pointer; }
.mail-message-checkbox input { margin: 0; accent-color: var(--mail-blue); cursor: inherit; }
.mail-message-checkbox + .mail-row { padding-inline-start: 0; }
.mail-list-item.is-selected { background: #f3f7ff; }
.mail-filter { display: flex; min-width: 0; align-items: center; gap: 6px; }
.mail-filter > input { width: 210px; min-width: 0; }
.mail-list, .mail-account-list { margin: 0; padding: 0; list-style: none; }
.mail-list-item { display: flex; align-items: center; gap: 8px; padding-inline-end: 12px; border-top: 1px solid var(--color-border); }
.mail-list-item:hover { background: var(--mail-row-hover); }
.mail-row {
  display: flex;
  align-items: center;
  flex: 1;
  gap: 9px;
  min-width: 0;
  padding: 11px 0 11px 14px;
  border: 0;
  color: var(--color-text);
  background: transparent;
  font: inherit;
  text-align: left;
  cursor: pointer;
}
.mail-row:focus-visible { outline-offset: -3px; }
.mail-row-content, .mail-row-meta { display: grid; gap: 3px; min-width: 0; }
.mail-row-content { flex: 1; }
.mail-row-sender, .mail-row-meta { color: var(--color-text-muted); font-size: 12px; }
.mail-row-meta { justify-items: end; text-align: right; }
.mail-row-folder { max-width: 11rem; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.mail-row-meta :deep(.ant-tag), .mail-account-meta :deep(.ant-tag) { margin-inline-end: 0; }
.mail-card :deep(.ant-tag-success) { border-color: transparent; background: var(--mail-green-tint); color: var(--mail-green); }
.mail-card :deep(.ant-tag-orange) { border-color: transparent; background: var(--mail-amber-tint); color: var(--mail-amber); }
.mail-history-code.ant-btn {
  min-height: 34px;
  padding-inline: 8px;
  color: var(--mail-blue);
  font-family: 'Cascadia Mono', 'SFMono-Regular', Consolas, monospace;
  font-weight: 650;
}
.mail-empty { display: grid; justify-items: center; gap: 4px; padding: 22px 14px; color: var(--color-text-muted); text-align: center; }

.mail-accounts { grid-area: accounts; }
.mail-account-buttons { display: flex; flex-wrap: wrap; gap: 6px; }
.mail-batch-remove-toolbar { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; margin: 0 10px 8px; }
.mail-batch-remove-toolbar > span { margin-inline-end: auto; color: var(--mail-muted); font-size: 12px; }
.mail-account-checkbox { flex: none; margin: 0 2px 0 0; accent-color: var(--mail-blue); }
.mail-account-filters { display: grid; grid-template-columns: minmax(0, 1fr) minmax(112px, 30%); gap: 8px; padding: 0 10px 8px; }
.mail-account-filter { display: grid; gap: 4px; min-width: 0; }
.mail-account-filter label { color: var(--color-text-muted); font-size: 12px; font-weight: 600; }
.mail-account-filter select { width: 100%; }
.mail-account-filter select, .mail-folder-filter select {
  min-height: 32px;
  padding: 0 7px;
  border: 1px solid var(--color-border);
  border-radius: 7px;
  background: var(--color-surface);
  color: var(--color-text);
  font: inherit;
}
.mail-accounts-footer { flex-shrink: 0; }
.mail-all-addresses, .mail-account-address, .mail-aliases button {
  color: inherit;
  border: 0;
  border-radius: 7px;
  background: transparent;
  font: inherit;
  cursor: pointer;
}
.mail-all-addresses {
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 40px;
  margin: 0 10px 8px;
  padding: 6px 9px;
  color: var(--color-text);
  font-weight: 600;
  text-align: left;
}
.mail-all-addresses svg:last-child { margin-inline-start: auto; }
.mail-all-addresses:hover, .mail-all-addresses[aria-pressed='true'], .mail-aliases button:hover,
.mail-aliases button[aria-pressed='true'] { background: var(--mail-violet-tint); color: var(--mail-violet); }
.mail-account-list { flex: 1 1 0; padding: 0 10px 10px; }
.mail-account { margin-bottom: 8px; padding: 7px 9px 8px; border: 1px solid var(--mail-border); border-radius: 12px; cursor: pointer; }
.mail-account.has-new { border-color: #b3d3fd; background: var(--mail-blue-tint); box-shadow: inset 3px 0 var(--mail-blue); }
.mail-account:hover { border-color: #93b6e0; }
.mail-account.is-selected { border-color: #9c81cc; background: var(--mail-violet-tint); }
.mail-account-title { display: flex; align-items: center; gap: 5px; }
.mail-account-title .icon-button { flex-shrink: 0; min-height: 34px; color: var(--color-text-muted); }
.mail-account-title .icon-button:hover { color: var(--mail-blue); }
.mail-account-new {
  flex: 0 0 auto;
  padding: 2px 6px;
  border-radius: 999px;
  color: #fff;
  background: var(--mail-blue);
  font-size: 11px;
  font-weight: 700;
  line-height: 1.4;
}
.mail-account-address {
  flex: 1;
  min-width: 0;
  padding: 4px 2px;
  overflow: hidden;
  font-weight: 650;
  text-align: left;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.mail-account-address:hover, .mail-account-address[aria-pressed='true'] { color: var(--mail-violet); }
.mail-account-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 3px 8px; color: var(--color-text-muted); font-size: 12px; }
.mail-account p { overflow-wrap: anywhere; }
.mail-account .mail-account-error { color: var(--color-danger); }
.mail-account-stop.ant-btn { margin-inline-start: auto; color: var(--mail-muted); font-size: 12px; }
.mail-account-stop.ant-btn:hover:not(:disabled) { background: var(--mail-amber-tint); color: var(--mail-amber); }
.mail-aliases { color: var(--color-text-muted); font-size: 12px; }
.mail-aliases summary { padding: 3px 0; cursor: pointer; }
.mail-aliases button { display: block; width: 100%; padding: 5px 7px; overflow-wrap: anywhere; text-align: left; }

@media (width < 1071px) {
  .mailbox-view { padding: 14px 14px 18px; }
  .mailbox-grid {
    flex: 1 0 auto;
    grid-template-areas: 'code' 'recent' 'history' 'accounts';
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: auto auto auto auto;
  }
  .mail-mobile-accounts.ant-btn { display: inline-flex; }
  .mail-history-scroll { flex: 0 0 auto; block-size: clamp(11rem, 36dvh, 22rem); }
  .mail-account-list { flex: 0 1 auto; max-height: 50dvh; }
}

@media (max-width: 570px) {
  .mailbox-heading { align-items: flex-start; }
  .mail-actions { width: 100%; gap: 5px; }
  .mail-actions > .ant-btn { padding-inline: 6px; }
  .mail-sound { gap: 4px; margin-inline-end: 3px; }
  .mail-sound > span { display: none; }
  .mail-code-content, .mail-code-wait { min-block-size: 160px; }
  .mail-code-content { flex-direction: column; align-items: stretch; gap: 11px; }
  .mail-code-actions { flex-direction: row; align-items: center; }
  .mail-code-copy.ant-btn { flex: 1; }
  .mail-recent-open, .mail-recent-empty { min-block-size: 102px; }
  .mail-recent-open { grid-template-columns: auto minmax(0, 1fr) auto; column-gap: 8px; row-gap: 0; }
  .mail-recent-icon { grid-row: span 2; }
  .mail-recent-open time { grid-column: 2; grid-row: 2; }
  .mail-recent-open > svg { grid-column: 3; grid-row: 1 / span 2; }
  .mail-row { flex-wrap: wrap; gap: 4px 7px; padding-inline-start: 9px; }
  .mail-row-meta { display: flex; flex-basis: 100%; align-items: center; flex-wrap: wrap; gap: 4px; padding-inline-start: 37px; }
  .mail-list-item { padding-inline-end: 8px; }
  .mail-history-code.ant-btn { padding-inline: 6px; }
  .mail-history-actions { flex: 1 0 100%; }
  .mail-filter { flex: 1 1 190px; }
  .mail-filter > input { width: 0; flex: 1; }
}
</style>
