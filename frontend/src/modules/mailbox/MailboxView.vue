<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { Alert as AAlert, Button as AButton, Dropdown as ADropdown, Input as AInput, Menu as AMenu, MenuItem as AMenuItem, Switch as ASwitch, Tag as ATag } from 'ant-design-vue'
import { ChevronRight, Copy, Inbox, Mail, MoreHorizontal, Pause, Play, Plus, RefreshCw, Search, Volume2 } from 'lucide-vue-next'
import AppMessage, { type Notice } from '../../shared/AppMessage.vue'
import AppPagination from '../../shared/AppPagination.vue'
import ConfirmDialog from '../../shared/ConfirmDialog.vue'
import ContentLoading from '../../shared/ContentLoading.vue'
import MailboxAccountDialog from './MailboxAccountDialog.vue'
import MailboxBatchAccountDialog from './MailboxBatchAccountDialog.vue'
import MailboxMessageDialog from './MailboxMessageDialog.vue'
import { mailboxApi, mailboxError, mailFolderLabel, providers, type MailboxAccount, type MailboxStatus, type MailHistory, type MailProvider, type MailSummary } from './mailbox-api'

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
}
const format = new Intl.DateTimeFormat('zh-CN', {
  year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false,
})
const formatTime = (value: string) => format.format(new Date(value))
const status = ref<MailboxStatus>()
const history = ref<MailHistory>()
const historyScroller = ref<HTMLElement>()
const accountsPane = ref<HTMLElement>()
const accountsList = ref<HTMLElement>()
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
const deleting = ref<MailboxAccount>()
const message = ref<MailSummary>()
const notice = ref<Notice>()
const sound = ref(false)
let audio: AudioContext | undefined
let notificationTimer: number | undefined
let interval: number | undefined
let request: AbortController | undefined
let newestCodeId: string | undefined
let live = true

const addresses = computed(() => Array.from(new Set([
  ...(selectedAccount.value ? [selectedAccount.value] : status.value?.accounts ?? [])
    .flatMap(account => [account.email, ...account.aliases]),
  ...(history.value?.items.flatMap(item => item.recipients) ?? []),
])))
const total = computed(() => history.value?.total ?? 0)
const pages = computed(() => Math.max(1, Math.ceil(total.value / (history.value?.pageSize ?? 10))))
const latest = computed(() => loadedAccountId.value === selectedAccountId.value && loadedRecipient.value === recipient.value
  ? status.value?.latestCode : undefined)
const selectedAccount = computed(() => status.value?.accounts.find(account => account.id === selectedAccountId.value))
const selectedFolder = computed(() => status.value?.folders?.find(folder => folder.path === historyFolder.value))
const focusedAccount = computed(() => status.value?.accounts.find(account => account.id === status.value?.focusedAccountId))
const enabledAccounts = computed(() => status.value?.accounts.filter(account => account.enabled).length ?? 0)
const newArrivals = computed(() => new Map((status.value?.newArrivals ?? []).map((arrival, index) => [
  arrival.accountId, { messageId: arrival.messageId, index },
])))
const matchingAccounts = computed(() => {
  const selectedProvider = accountProvider.value
  const query = accountQuery.value.trim().toLowerCase()
  const arrivals = newArrivals.value
  return (status.value?.accounts ?? []).filter(account => {
    if (selectedProvider && account.provider !== selectedProvider) return false
    return !query || [account.email, ...account.aliases, providers[account.provider].label]
      .some(value => value.toLowerCase().includes(query))
  }).sort((left, right) => (arrivals.get(left.id)?.index ?? arrivals.size) - (arrivals.get(right.id)?.index ?? arrivals.size))
})
const newestVisibleArrival = computed(() => newArrivals.value.get(matchingAccounts.value[0]?.id ?? '')?.messageId)
const accountPages = computed(() => Math.max(1, Math.ceil(matchingAccounts.value.length / accountPageSize.value)))
const visibleAccounts = computed(() => {
  const offset = (accountPage.value - 1) * accountPageSize.value
  return matchingAccounts.value.slice(offset, offset + accountPageSize.value)
})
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
  if (monitoring.value) return focusedAccount.value ? '单邮箱监听中' : '监听中'
  if (!status.value.accounts.length) return '等待添加账号'
  if (focusedAccount.value) return accountState(focusedAccount.value).label
  if (!enabledAccounts.value) return '账号已暂停'
  return '监听已停止'
})

function listensTo(account: MailboxAccount) {
  return !!status.value?.listening && status.value.credentialStorageReady && account.enabled
    && (!status.value.focusedAccountId || status.value.focusedAccountId === account.id)
}

function accountState(account: MailboxAccount) {
  if (account.backfillState === 'running') return { label: '历史补收中', color: 'processing' }
  if (!account.enabled && account.backfillState === 'failed') return { label: '补收失败 · 监听已停止', color: 'error' }
  if (!account.enabled) return { label: '账号已暂停' }
  if (!status.value?.listening) return { label: '监听已停止' }
  if (status.value.focusedAccountId && status.value.focusedAccountId !== account.id) return { label: '未监听' }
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
    const scopeChanged = status.value?.focusedAccountId !== nextStatus.focusedAccountId
    status.value = nextStatus
    loadError.value = ''
    const found = nextStatus.latestUnfilteredCode?.id ?? ''
    if (!scopeChanged && newestCodeId !== undefined && newestCodeId !== found && found && sound.value) playTone()
    newestCodeId = found
    if (nextStatus.focusedAccountId && scopeChanged) {
      setSelection(nextStatus.focusedAccountId)
    } else if (accountId && !selectedAccount.value) {
      setSelection('')
    }
    if (accountId !== selectedAccountId.value || address !== recipient.value || folder !== historyFolder.value) return
    history.value = nextPage
    loadedAccountId.value = accountId
    loadedRecipient.value = address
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

watch([page, selectedAccountId, recipient, historyFolder], () => {
  if (historyScroller.value) historyScroller.value.scrollTop = 0
  void load(true)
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

async function viewAccount(accountId: string) {
  setSelection(accountId)
  const arrival = newArrivals.value.get(accountId)
  if (!arrival) return
  try {
    await mailboxApi.markArrivalSeen(accountId, arrival.messageId)
    await load(true)
  } catch (cause) {
    notify(mailboxError(cause), 'error')
  }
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

async function changeMonitor(listening: boolean, account: MailboxAccount | null = focusedAccount.value ?? null) {
  if (monitorBusy.value) return
  monitorBusy.value = true
  try {
    await mailboxApi.monitor(listening, account?.id ?? null)
    if (listening) setSelection(account?.id ?? '')
    await load(true)
    notify(listening ? (account ? '已开始单独监听此邮箱' : '已开始监听全部已启用账号') : '已停止监听')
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

async function accountAction(account: MailboxAccount, operation: 'test' | 'toggle' | 'backfill' | 'remove') {
  if (accountBusy.value) return
  accountBusy.value = account.id
  try {
    if (operation === 'test') {
      const tested = await mailboxApi.test(account.id)
      notify(tested.spamError ? '收件箱连接成功，垃圾邮件连接请查看账号状态' : '邮箱连接成功')
    } else if (operation === 'toggle') {
      await mailboxApi.enable(account.id, !account.enabled)
      notify(account.enabled ? '已暂停该账号' : '已恢复该账号')
    } else if (operation === 'backfill') {
      await mailboxApi.backfill(account.id)
      setSelection(account.id)
      historyFolder.value = ''
      notify('已启动历史补收，完成后自动停止监听')
    } else {
      await mailboxApi.remove(account.id)
      notify('已移除账号，历史邮件已保留')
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
  const account = deleting.value
  deleting.value = undefined
  if (accepted && account) void accountAction(account, 'remove')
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
  <section class="mailbox-view" aria-label="邮箱控制台">
    <AppMessage :notice="notice" @close="notice = undefined" />
    <header class="mailbox-heading">
      <div class="mail-heading-title">
        <span class="mail-heading-icon"><Inbox :size="22" /></span>
        <div>
          <h1>邮箱控制台</h1>
          <p class="mail-presence" :class="{ 'is-active': monitoring }" role="status">
            <span aria-hidden="true"></span>{{ monitorLabel }}<small v-if="monitoring">每 3 秒检查</small>
          </p>
        </div>
      </div>
      <div class="mail-actions">
        <div class="mail-sound"><Volume2 :size="16" /><span>提示音</span><ASwitch size="small" :checked="sound" aria-label="验证码提示音" @change="checked => toggleSound(checked === true)" /></div>
        <AButton class="mail-mobile-accounts" @click="showAccounts">邮箱账号</AButton>
        <AButton :loading="manualRefreshing" :disabled="!(focusedAccount ? focusedAccount.enabled : enabledAccounts)" @click="refreshNow"><RefreshCw :size="15" />立即刷新</AButton>
        <AButton v-if="focusedAccount" :disabled="monitorBusy" @click="changeMonitor(true, null)">恢复全部监听</AButton>
        <AButton :type="status?.listening ? 'default' : 'primary'"
          :disabled="!status?.listening && (!status?.accounts.length || focusedAccount?.backfillState === 'running')"
          :loading="monitorBusy" @click="changeMonitor(!status?.listening)">
          <Pause v-if="status?.listening" :size="15" /><Play v-else :size="15" />
          {{ status?.listening ? '停止监听' : focusedAccount ? '继续单邮箱监听' : '开始监听' }}
        </AButton>
      </div>
    </header>

    <AAlert v-if="loadError" type="error" :message="loadError" show-icon />
    <AAlert v-if="status && !status.credentialStorageReady" type="warning" show-icon
      message="邮箱凭据加密尚未配置，请在工作台后端配置后添加账号。" />

    <div class="mailbox-grid">
      <section class="mail-card mail-code" aria-labelledby="mail-latest-heading">
        <header class="mail-code-head">
          <div><h2 id="mail-latest-heading">最新验证码</h2><p v-if="recipient && !latest && !selectedAccount">{{ recipient }}</p></div>
          <span v-if="latest" class="mail-code-source" :class="{ 'is-spam': latest.sourceFolder === 'spam' }">
            {{ mailFolderLabel(latest.sourceFolder, latest.remoteFolder) }}
          </span>
        </header>
        <div v-if="latest?.code" class="mail-code-content">
          <div class="mail-code-main">
            <output class="mail-code-digits" aria-label="最新验证码"><span v-for="(digit, index) in latest.code" :key="index">{{ digit }}</span></output>
            <div class="mail-code-meta">
              <strong>{{ latest.recipient }}</strong>
              <time :datetime="latest.receivedAt">{{ formatTime(latest.receivedAt) }}</time>
            </div>
          </div>
          <div class="mail-code-actions">
            <AButton type="primary" class="mail-code-copy" @click="copy(latest.code, '验证码')"><Copy :size="17" />复制验证码</AButton>
            <AButton type="text" class="mail-code-detail" @click="message = latest">查看邮件<ChevronRight :size="15" /></AButton>
          </div>
        </div>
        <div v-else class="mail-code-wait">
          <Mail :size="25" />
          <p>{{ pending ? '正在读取验证码' : (selectedAccount || recipient) ? '当前筛选暂无验证码' : '暂无验证码' }}</p>
        </div>
      </section>

      <section class="mail-card mail-history" aria-labelledby="mail-history-heading">
        <header class="mail-card-head">
          <div><h2 id="mail-history-heading">收件记录</h2><p>{{ total }} 封{{ selectedAccount || recipient ? '符合筛选' : '已收取' }}的邮件</p></div>
          <form class="mail-filter" aria-label="按收件地址筛选" @submit.prevent="applyRecipient">
            <AInput v-model:value="filterInput" list="mail-recipient-options" :maxlength="254" inputmode="email"
              aria-label="收件地址" :placeholder="selectedAccount ? '该邮箱的全部收件地址' : '全部收件地址'" />
            <datalist id="mail-recipient-options"><option v-for="address in addresses" :key="address" :value="address" /></datalist>
            <AButton html-type="submit" aria-label="筛选收件地址"><Search :size="15" />筛选</AButton>
            <AButton v-if="recipient" type="text" @click="setSelection(selectedAccountId)">清除</AButton>
          </form>
        </header>
        <section v-if="selectedAccount" class="mail-selected-account" aria-label="当前邮箱">
          <div class="mail-selected-title">
            <strong>{{ selectedAccount.email }}</strong>
            <ATag :color="accountState(selectedAccount).color" role="status">{{ accountState(selectedAccount).label }}</ATag>
          </div>
          <div class="mail-selected-meta">
            <span>{{ providers[selectedAccount.provider].label }}</span>
            <span v-if="focusedAccount?.id === selectedAccount.id">单邮箱监听</span>
            <span v-if="selectedAccount.syncAllFolders">同步全部文件夹</span>
            <time v-if="selectedAccount.lastCheckedAt" :datetime="selectedAccount.lastCheckedAt">最后检查 {{ formatTime(selectedAccount.lastCheckedAt) }}</time>
          </div>
          <div v-if="status?.folders?.length" class="mail-folder-filter">
            <label for="mail-history-folder">邮件文件夹</label>
            <select id="mail-history-folder" v-model="historyFolder" @change="changeHistoryFolder">
              <option value="">全部文件夹</option>
              <option v-for="folder in status.folders" :key="folder.path" :value="folder.path">{{ mailFolderLabel(folder.source, folder.path) }}</option>
            </select>
          </div>
          <p v-if="listensTo(selectedAccount) && selectedAccount.connectionError" class="mail-account-error">
            {{ errors[selectedAccount.connectionError] ?? '收件暂时失败。' }}
          </p>
          <p v-if="selectedAccount.folderDiscoveryError" class="mail-account-error">
            {{ errors[selectedAccount.folderDiscoveryError] ?? '暂时无法列出全部文件夹。' }}
          </p>
          <p v-if="selectedAccount.backfillError && !selectedAccount.enabled" class="mail-account-error">
            历史补收 · {{ selectedAccount.backfillError === 'MAIL_FOLDER_PATH_TOO_LONG' ? '邮箱有路径过长的文件夹，无法完整补收。'
              : errors[selectedAccount.backfillError] ?? '暂时无法补收，请重试。' }}
          </p>
          <p v-if="selectedFolder?.error" class="mail-account-error">文件夹 · {{ errors[selectedFolder.error] ?? '暂时无法读取。' }}</p>
        </section>
        <div ref="historyScroller" class="mail-history-scroll" :aria-busy="pending">
          <ContentLoading v-if="pending && !history" />
          <div v-else-if="!history?.items.length" class="mail-empty">
            <Mail :size="26" /><p>{{ selectedAccount || recipient ? '当前筛选暂无邮件' : '暂无邮件' }}</p>
          </div>
          <ul v-else class="mail-list">
            <li v-for="item in history.items" :key="item.id" class="mail-list-item">
              <button type="button" class="mail-row" @click="message = item">
                <span class="mail-row-mark"><Mail :size="16" /></span>
                <span class="mail-row-content">
                  <strong>{{ item.subject || '无主题' }}</strong>
                  <span>{{ item.sender || '未知发件人' }} · 收件 {{ item.recipient }}</span>
                </span>
                <span class="mail-row-meta">
                  <time :datetime="item.receivedAt">{{ formatTime(item.receivedAt) }}</time>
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
            <div><h2 id="mail-accounts-heading">邮箱账号</h2><p>{{ enabledAccounts }} 个已启用</p></div>
            <div class="mail-account-buttons">
              <AButton :disabled="!status?.credentialStorageReady" @click="accountDialog = {}"><Plus :size="15" />添加账号</AButton>
              <AButton :disabled="!status?.credentialStorageReady" @click="batchAccountDialog = true">批量导入</AButton>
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
          <button class="mail-all-addresses" type="button" :aria-pressed="!selectedAccountId && !recipient" @click="setSelection('')">
            <Inbox :size="16" />全部收件地址<ChevronRight :size="15" />
          </button>
          <div v-if="!status?.accounts.length" class="mail-empty">添加收件账号后开始接收新邮件。</div>
          <div v-else-if="!matchingAccounts.length" class="mail-empty">没有符合筛选条件的邮箱账号。</div>
          <ul v-else ref="accountsList" class="mail-account-list">
            <li v-for="account in visibleAccounts" :key="account.id" class="mail-account"
              :class="{ 'is-selected': selectedAccountId === account.id }" @click="viewAccount(account.id)">
              <div class="mail-account-title">
                <button class="mail-account-address" type="button" :aria-pressed="selectedAccountId === account.id"
                  :title="`查看 ${account.email} 的收件记录`" @click.stop="viewAccount(account.id)">
                  {{ account.email }}
                </button>
                <span v-if="newArrivals.has(account.id)" class="mail-account-new" title="有新邮件">New</span>
                <AButton type="text" class="icon-button" :aria-label="`复制邮箱地址 ${account.email}`" title="复制邮箱地址"
                  @click.stop="copy(account.email, '邮箱地址')"><Copy :size="15" aria-hidden="true" /></AButton>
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
                      <AMenuItem key="toggle" :disabled="account.backfillState === 'running'"
                        @click="accountAction(account, 'toggle')">{{ account.enabled ? '暂停' : '恢复' }}</AMenuItem>
                      <AMenuItem key="remove" danger @click="deleting = account">移除</AMenuItem>
                    </AMenu>
                  </template>
                </ADropdown>
              </div>
              <div class="mail-account-meta">
                <span>{{ providers[account.provider].label }}</span>
                <ATag :color="accountState(account).color">{{ accountState(account).label }}</ATag>
                <time v-if="!account.connectionError && account.lastCheckedAt" :datetime="account.lastCheckedAt">最后检查 {{ formatTime(account.lastCheckedAt) }}</time>
              </div>
              <p v-if="listensTo(account) && account.connectionError" class="mail-account-error" role="status">{{ errors[account.connectionError] ?? '收件暂时失败。' }}</p>
              <p v-if="listensTo(account) && account.watchSpam && account.spamError" class="mail-account-error">
                垃圾邮件 · {{ errors[account.spamError] ?? '暂时无法收取。' }}
              </p>
              <p v-else-if="account.watchSpam && listensTo(account)">
                {{ account.spamReady ? '同时监听垃圾邮件' : '正在检查垃圾邮件文件夹' }}
              </p>
              <div class="mail-account-actions">
                <details v-if="account.aliases.length" class="mail-aliases">
                  <summary @click.stop>{{ account.aliases.length }} 个收件别名</summary>
                  <button v-for="alias in account.aliases" :key="alias" type="button"
                    :aria-pressed="selectedAccountId === account.id && recipient === alias" @click.stop="setSelection(account.id, alias)">{{ alias }}</button>
                </details>
                <span v-if="focusedAccount?.id === account.id && listensTo(account)" class="mail-focused-label">单邮箱监听</span>
                <AButton v-else type="link" size="small" :disabled="monitorBusy || !status.credentialStorageReady || account.backfillState === 'running'"
                  :aria-label="`仅监听 ${account.email}`" @click.stop="changeMonitor(true, account)">仅监听此邮箱</AButton>
              </div>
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
    <MailboxMessageDialog v-if="message" :key="message.id" :message="message" :format-time="formatTime"
      @close="message = undefined" @copy="copy" />
    <ConfirmDialog v-if="deleting" title="移除邮箱账号" confirm-label="移除"
      :message="`移除 ${deleting.email} 后将停止接收这个账号的新邮件，已收历史会保留。`" @answer="confirmRemove" />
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
  padding: 16px 22px 22px;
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
.mailbox-heading h1 { margin: 0; font-size: 23px; line-height: 1.25; }
.mail-heading-icon, .mail-row-mark {
  display: grid;
  place-items: center;
  flex-shrink: 0;
  width: 42px;
  height: 42px;
  border-radius: 11px;
  color: var(--color-primary);
  background: var(--color-accent-soft);
}

.mail-presence {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 3px 0 0;
  color: var(--color-text-muted);
  font-size: 12px;
}
.mail-presence > span { width: 7px; height: 7px; border-radius: 50%; background: #827d74; }
.mail-presence.is-active > span { background: #348266; }
.mail-presence.is-active { color: #28674f; }
.mail-presence small { margin-inline-start: 3px; color: var(--color-text-muted); font-size: inherit; }
.mail-actions { flex-wrap: wrap; }
.mail-actions > .ant-btn { min-height: 36px; }
.mail-sound { color: var(--color-text-muted); white-space: nowrap; font-size: 13px; }
.mail-mobile-accounts.ant-btn { display: none; }

.mailbox-grid {
  display: grid;
  grid-template-areas: 'code accounts' 'history accounts';
  grid-template-columns: minmax(0, 1fr) clamp(365px, 42%, 620px);
  grid-template-rows: auto minmax(0, 1fr);
  gap: 14px;
  flex: 1 0 0;
  min-height: 0;
}

.mail-card {
  min-width: 0;
  min-height: 0;
  border: 1px solid var(--color-border);
  border-radius: 14px;
  background: var(--color-surface);
}
.mail-card h2 { margin: 0; font-size: 16px; line-height: 1.4; }
.mail-card p { margin: 4px 0 0; color: var(--color-text-muted); font-size: 13px; }

.mail-code {
  --code-bg: #172d42;
  --code-text: #f4f8ff;
  --code-muted: #c0cfe1;
  grid-area: code;
  padding: clamp(16px, 2.5vw, 24px);
  border-color: var(--code-bg);
  background: var(--code-bg);
  color: var(--code-text);
}
.mail-code-head { display: flex; justify-content: space-between; align-items: flex-start; gap: 8px; }
.mail-code-head h2 { font-size: 17px; }
.mail-code-head p, .mail-code p { color: var(--code-muted); overflow-wrap: anywhere; }
.mail-code-source {
  flex: 0 0 auto;
  padding: 4px 9px;
  border: 1px solid #6d8baa;
  border-radius: 7px;
  color: #e7f0fc;
  background: #2e4863;
  font-size: 12px;
}
.mail-code-source.is-spam { border-color: #a28255; background: #543d2c; color: #ffdfae; }
.mail-code-content { display: flex; justify-content: space-between; align-items: flex-end; gap: 14px 22px; }
.mail-code-main { flex: 1; min-width: 0; }
.mail-code-digits {
  display: grid;
  grid-template-columns: repeat(6, minmax(0, 1fr));
  max-width: 460px;
  gap: clamp(4px, 1.2vw, 9px);
  margin: 13px 0 11px;
}
.mail-code-digits span {
  display: grid;
  place-items: center;
  min-width: 0;
  padding: 5px 0 6px;
  border: 1px solid #6f8cab;
  border-radius: 9px;
  background: #27445f;
  color: var(--code-text);
  font-family: 'Cascadia Mono', 'SFMono-Regular', Consolas, monospace;
  font-size: clamp(2.25rem, 4.5vw, 3.4rem);
  line-height: 1.16;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.mail-code-meta { display: flex; flex-wrap: wrap; align-items: baseline; gap: 4px 12px; font-size: 13px; }
.mail-code-meta strong { overflow-wrap: anywhere; }
.mail-code-meta time { color: var(--code-muted); }
.mail-code-actions { display: flex; flex: 0 0 auto; flex-direction: column; gap: 4px; }
.mail-code-copy.ant-btn {
  min-height: 44px;
  padding-inline: 18px;
  border-color: #e4efff;
  background: #e4efff;
  color: #172d42;
  font-weight: 650;
}
.mail-code-copy.ant-btn:hover { border-color: #fff; background: #fff; color: #10243a; }
.mail-code-copy:focus-visible, .mail-code-detail:focus-visible { outline-color: #e4efff; }
.mail-code-detail.ant-btn { min-height: 34px; color: var(--code-muted); }
.mail-code-detail.ant-btn:hover { color: #fff; background: #304b67; }
.mail-code-wait { display: flex; align-items: center; gap: 10px; min-height: 82px; color: var(--code-muted); }
.mail-code-wait p { margin: 0; }

.mail-history, .mail-accounts { display: flex; flex-direction: column; }
.mail-history { grid-area: history; }
.mail-card-head { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 10px; padding: 14px 15px; }
.mail-selected-account { padding: 9px 11px; margin: 0 14px 9px; border: 1px solid var(--color-border); border-radius: 8px; background: var(--color-accent-soft); }
.mail-selected-title, .mail-selected-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 4px 9px; }
.mail-selected-title strong { min-width: 0; overflow-wrap: anywhere; }
.mail-selected-meta { margin-top: 4px; font-size: 12px; color: var(--color-text-muted); }
.mail-folder-filter { display: flex; flex-wrap: wrap; align-items: center; gap: 5px 8px; margin-top: 7px; font-size: 12px; }
.mail-folder-filter select { max-width: 100%; min-width: 0; }
.mail-history-scroll, .mail-account-list { min-height: 0; overflow: auto; }
.mail-history-scroll { flex: 1 1 0; scroll-padding-block: 6px; }
.mail-history-footer, .mail-accounts-footer { padding: 9px 14px; border-top: 1px solid var(--color-border); }
.mail-filter { display: flex; min-width: 0; align-items: center; gap: 6px; }
.mail-filter > input { width: 210px; min-width: 0; }
.mail-list, .mail-account-list { margin: 0; padding: 0; list-style: none; }
.mail-list-item { display: flex; align-items: center; gap: 8px; padding-inline-end: 12px; border-top: 1px solid var(--color-border); }
.mail-list-item:hover { background: var(--color-accent-soft); }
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
.mail-row-mark { width: 30px; height: 30px; border-radius: 7px; }
.mail-row-content, .mail-row-meta { display: grid; gap: 3px; min-width: 0; }
.mail-row-content { flex: 1; }
.mail-row-content :is(strong, span) { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.mail-row-content span, .mail-row-meta { color: var(--color-text-muted); font-size: 12px; }
.mail-row-meta { justify-items: end; text-align: right; }
.mail-row-folder { max-width: 11rem; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.mail-row-meta :deep(.ant-tag), .mail-account-meta :deep(.ant-tag) { margin-inline-end: 0; }
.mail-history-code.ant-btn {
  min-height: 34px;
  padding-inline: 8px;
  color: var(--color-primary);
  font-family: 'Cascadia Mono', 'SFMono-Regular', Consolas, monospace;
  font-weight: 650;
}
.mail-empty { display: grid; justify-items: center; gap: 4px; padding: 22px 14px; color: var(--color-text-muted); text-align: center; }

.mail-accounts { grid-area: accounts; }
.mail-account-buttons { display: flex; flex-wrap: wrap; gap: 6px; }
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
.mail-aliases button[aria-pressed='true'] { background: var(--color-accent-soft); color: var(--color-primary); }
.mail-account-list { flex: 1 1 0; padding: 0 10px 10px; }
.mail-account { margin-bottom: 8px; padding: 9px; border: 1px solid var(--color-border); border-radius: 10px; cursor: pointer; }
.mail-account:hover { border-color: var(--color-primary); }
.mail-account.is-selected { border-color: var(--color-primary); background: var(--color-accent-soft); }
.mail-account-title { display: flex; align-items: center; gap: 5px; }
.mail-account-title .icon-button { flex-shrink: 0; min-height: 34px; }
.mail-account-new {
  flex: 0 0 auto;
  padding: 2px 6px;
  border-radius: 5px;
  color: var(--color-accent-warm);
  background: var(--color-paper-tint);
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
.mail-account-address:hover, .mail-account-address[aria-pressed='true'] { color: var(--color-primary); text-decoration: underline; }
.mail-account-meta { display: flex; flex-wrap: wrap; align-items: center; gap: 3px 8px; color: var(--color-text-muted); font-size: 12px; }
.mail-account p { overflow-wrap: anywhere; }
.mail-account .mail-account-error, .mail-selected-account .mail-account-error { color: var(--color-danger); }
.mail-account-actions { display: flex; flex-wrap: wrap; align-items: flex-start; justify-content: space-between; gap: 4px 8px; margin-top: 3px; }
.mail-account-actions :is(.ant-btn, .mail-focused-label) { margin-inline-start: auto; }
.mail-focused-label { padding: 3px 8px; font-size: 12px; color: var(--color-primary); }
.mail-aliases { color: var(--color-text-muted); font-size: 12px; }
.mail-aliases summary { padding: 3px 0; cursor: pointer; }
.mail-aliases button { display: block; width: 100%; padding: 5px 7px; overflow-wrap: anywhere; text-align: left; }

@media (width < 1071px) {
  .mailbox-view { padding: 14px 14px 18px; }
  .mailbox-grid {
    flex: 1 0 auto;
    grid-template-areas: 'code' 'history' 'accounts';
    grid-template-columns: minmax(0, 1fr);
    grid-template-rows: auto auto auto;
  }
  .mail-mobile-accounts.ant-btn { display: inline-flex; }
  .mail-history-scroll { flex: 0 1 auto; max-height: 52dvh; }
  .mail-account-list { flex: 0 1 auto; max-height: 50dvh; }
}

@media (min-width: 1071px) and (max-height: 660px) {
  .mailbox-grid { flex: 1 0 auto; grid-template-rows: auto minmax(18rem, 1fr); }
}

@media (max-width: 570px) {
  .mailbox-heading { align-items: flex-start; }
  .mail-actions { width: 100%; gap: 5px; }
  .mail-actions > .ant-btn { padding-inline: 6px; }
  .mail-sound { gap: 4px; margin-inline-end: 3px; }
  .mail-sound > span { display: none; }
  .mail-code-content { flex-direction: column; align-items: stretch; gap: 11px; }
  .mail-code-actions { flex-direction: row; align-items: center; }
  .mail-code-copy.ant-btn { flex: 1; }
  .mail-row { flex-wrap: wrap; gap: 4px 7px; padding-inline-start: 9px; }
  .mail-row-meta { display: flex; flex-basis: 100%; align-items: center; flex-wrap: wrap; gap: 4px; padding-inline-start: 37px; }
  .mail-list-item { padding-inline-end: 8px; }
  .mail-history-code.ant-btn { padding-inline: 6px; }
  .mail-filter { flex: 1 0 100%; }
  .mail-filter > input { width: 0; flex: 1; }
}
</style>
