<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { Alert as AAlert, Button as AButton, InputSearch as AInputSearch, Tag as ATag } from 'ant-design-vue'
import { RefreshCw } from 'lucide-vue-next'
import { ApiError } from '../../shared/api/client'
import AppPagination from '../../shared/AppPagination.vue'
import ConfirmDialog from '../../shared/ConfirmDialog.vue'
import {
  mailboxApi, mailboxError,
  type AppleAddress, type AppleAddressAction, type AppleAddressFilter, type AppleAddressPage, type AppleAddressState,
} from './mailbox-api'

const props = defineProps<{ open: boolean; canManage: boolean; needsAuth: boolean; connectionId?: string }>()
const emit = defineEmits<{ changed: []; authorize: [] }>()

type BatchSelection = { action: AppleAddressAction; addresses: AppleAddress[]; removeFromPool: boolean }
type BatchResult = { address: string; state: 'success' | 'failed' | 'skipped'; text: string }
type DirectoryFilter = { state: AppleAddressFilter; poolUsedOnly: boolean; search: string }

const stateLabels: Record<AppleAddressState, string> = {
  active: '启用中', inactive: '已停用', deleted: '已删除', unknown: '待核实',
}
const actionLabels: Record<AppleAddressAction, string> = { deactivate: '停用', delete: '永久删除' }
const requestPage = ref<AppleAddressPage>()
const filter = ref<DirectoryFilter>({ state: 'all', poolUsedOnly: false, search: '' })
const filterInput = ref({ ...filter.value })
const searchInput = ref('')
const selected = ref(new Map<string, AppleAddress>())
const list = ref<HTMLElement>()
const loading = ref(false)
const syncing = ref(false)
const error = ref('')
const notice = ref('')
const confirmation = ref<BatchSelection>()
const batch = ref<BatchSelection>()
const results = ref<BatchResult[]>([])

const busy = computed(() => loading.value || syncing.value || !!batch.value)
const page = computed(() => requestPage.value?.page ?? 1)
const pages = computed(() => Math.max(1, Math.ceil((requestPage.value?.total ?? 0) / (requestPage.value?.pageSize ?? 15))))
const items = computed(() => requestPage.value?.items ?? [])
const selectable = computed(() => items.value.filter(item => item.state === 'active' || item.state === 'inactive'))
const allSelected = computed(() => !!selectable.value.length && selectable.value.every(item => selected.value.has(item.id)))
const chosenActive = computed(() => [...selected.value.values()].filter(item => item.state === 'active'))
const chosenInactive = computed(() => [...selected.value.values()].filter(item => item.state === 'inactive'))
const succeeded = computed(() => results.value.filter(result => result.state === 'success').length)
const failed = computed(() => results.value.filter(result => result.state === 'failed').length)
const attempted = computed(() => succeeded.value + failed.value)

let active = true
let controller: AbortController | undefined

async function load(target = page.value, nextFilter = filter.value) {
  controller?.abort()
  const current = new AbortController()
  controller = current
  loading.value = true
  try {
    const response = await mailboxApi.appleAddresses(target, nextFilter.state, nextFilter.poolUsedOnly, nextFilter.search,
      current.signal, props.connectionId)
    if (!active || current.signal.aborted) return
    if (nextFilter.state !== filter.value.state || nextFilter.poolUsedOnly !== filter.value.poolUsedOnly
      || nextFilter.search !== filter.value.search) selected.value.clear()
    filter.value = nextFilter
    filterInput.value = { ...nextFilter }
    requestPage.value = response
    if (list.value) list.value.scrollTop = 0
  } catch (cause) {
    if (!current.signal.aborted) {
      filterInput.value = { ...filter.value }
      error.value = mailboxError(cause)
    }
  } finally {
    if (controller === current) {
      controller = undefined
      loading.value = false
    }
  }
}

function applyFilters(search = filter.value.search) {
  error.value = ''
  void load(1, { ...filterInput.value, search })
}

function searchAddresses(value = '') {
  applyFilters(value.trim())
}

function changePage(next: number) {
  error.value = ''
  void load(next)
}

async function sync() {
  if (busy.value || !props.canManage) return
  syncing.value = true
  error.value = ''
  notice.value = ''
  selected.value.clear()
  try {
    await mailboxApi.syncAppleAddresses(props.connectionId)
    if (!active || !props.open) return
    emit('changed')
    notice.value = 'Apple 地址已同步'
    await load(1)
  } catch (cause) {
    if (active) {
      error.value = mailboxError(cause)
      if (cause instanceof ApiError && cause.code === 'HME_AUTH_REQUIRED') emit('changed')
    }
  } finally {
    syncing.value = false
  }
}

function selectOnPage() {
  const checked = !allSelected.value
  for (const item of selectable.value) selectAddress(item, checked)
}

function selectAddress(item: AppleAddress, checked: boolean) {
  if (checked) selected.value.set(item.id, item)
  else selected.value.delete(item.id)
}

function prepare(action: AppleAddressAction) {
  const addresses = action === 'deactivate' ? chosenActive.value : chosenInactive.value
  if (busy.value || !props.canManage || !addresses.length) return
  confirmation.value = { action, addresses, removeFromPool: false }
}

function shouldPause(cause: unknown) {
  return !(cause instanceof ApiError) || [401, 403, 408, 429].includes(cause.status) || cause.status >= 500
    || /AUTH_REQUIRED|RATE_LIMIT|CONNECTION_|BUSY/.test(cause.code)
}

async function confirm(accepted: boolean) {
  const selection = confirmation.value
  confirmation.value = undefined
  if (!accepted || !selection || busy.value || !props.canManage || !props.open) return
  batch.value = selection
  results.value = []
  selected.value.clear()
  error.value = ''
  notice.value = ''
  try {
    let paused = false
    for (const item of selection.addresses) {
      if (!active || !props.open) break
      if (paused) {
        results.value.push({ address: item.address, state: 'skipped', text: '未处理' })
        continue
      }
      try {
        await mailboxApi.changeAppleAddress(item.id, selection.action, props.connectionId, selection.removeFromPool)
        results.value.push({ address: item.address, state: 'success', text: selection.action === 'deactivate' ? '已停用' : '已删除' })
      } catch (cause) {
        results.value.push({ address: item.address, state: 'failed', text: mailboxError(cause) })
        paused = shouldPause(cause)
      }
    }
    if (!active || !props.open) return
    if (paused) notice.value = '已停止提交剩余地址。处理错误后可同步列表，再选择需要操作的地址。'
    emit('changed')
    await load()
  } finally {
    batch.value = undefined
  }
}

onMounted(() => { void load() })
onBeforeUnmount(() => {
  active = false
  controller?.abort()
})
</script>

<template>
  <section class="apple-directory" aria-label="Apple 地址列表">
    <AInputSearch v-model:value="searchInput" class="hme-address-search" aria-label="搜索 Apple 邮箱地址"
      placeholder="输入邮箱地址或片段" enter-button="搜索" :maxlength="254" allow-clear :loading="loading" :disabled="syncing || !!batch"
      @search="searchAddresses" />
    <div class="apple-directory-toolbar">
      <div class="apple-directory-filters">
        <div class="apple-directory-filter">
          <label for="apple-address-state">Apple 状态</label>
          <select id="apple-address-state" v-model="filterInput.state" :disabled="busy" @change="applyFilters()">
            <option value="all">全部状态</option>
            <option v-for="(label, state) in stateLabels" :key="state" :value="state">{{ label }}</option>
          </select>
        </div>
        <label class="apple-directory-used-filter">
          <input v-model="filterInput.poolUsedOnly" type="checkbox" :disabled="busy" @change="applyFilters()" />
          仅看工作台已使用
        </label>
      </div>
      <AButton size="small" type="primary" class="mail-primary-button" :loading="syncing" :disabled="busy || !canManage" @click="sync">
        <template #icon><RefreshCw :size="14" aria-hidden="true" /></template>
        同步 Apple 地址
      </AButton>
    </div>
    <div v-if="!canManage" class="apple-directory-toolbar">
      <p class="apple-directory-muted">{{ needsAuth ? 'Apple 会话已过期，请更新授权。' : '连接 Apple 网页会话后即可同步和管理地址。' }}</p>
      <AButton size="small" @click="emit('authorize')">{{ needsAuth ? '更新授权' : '前往授权' }}</AButton>
    </div>
    <div class="apple-directory-actions">
      <label class="apple-directory-select-all">
        <input type="checkbox" :checked="allSelected" :disabled="busy || !canManage || !selectable.length" @change="selectOnPage" />
        选择本页
      </label>
      <span class="apple-directory-muted" role="status">已选 {{ selected.size }} 个</span>
      <AButton size="small" :disabled="busy || !canManage || !chosenActive.length" @click="prepare('deactivate')">
        批量停用<span v-if="chosenActive.length">（{{ chosenActive.length }}）</span>
      </AButton>
      <AButton size="small" danger :disabled="busy || !canManage || !chosenInactive.length" @click="prepare('delete')">
        批量永久删除<span v-if="chosenInactive.length">（{{ chosenInactive.length }}）</span>
      </AButton>
    </div>
    <AAlert v-if="error" type="error" :message="error" show-icon />
    <p v-if="notice" class="apple-directory-muted" role="status">{{ notice }}</p>
    <div v-if="batch" class="apple-directory-progress" role="status">
      <progress :value="attempted" :max="batch.addresses.length" aria-label="批量操作进度" />
      <span>正在{{ actionLabels[batch.action] }} {{ attempted }} / {{ batch.addresses.length }} 个地址</span>
      <span class="apple-directory-muted">离开此页签会停止提交剩余地址。</span>
    </div>
    <details v-if="results.length && !batch" class="mail-card apple-directory-results">
      <summary>操作结果 · 成功 {{ succeeded }} 个 · 失败 {{ failed }} 个 · 未处理 {{ results.length - attempted }} 个</summary>
      <ul>
        <li v-for="result in results" :key="result.address">
          <strong>{{ result.address }}</strong>
          <span :class="{ 'apple-directory-failure': result.state === 'failed' }">{{ result.text }}</span>
        </li>
      </ul>
    </details>
    <div ref="list" class="mail-card apple-directory-list" :aria-busy="loading" tabindex="0" aria-label="同步的 Apple 地址">
      <ul v-if="items.length">
        <li v-for="item in items" :key="item.id" class="apple-directory-row">
          <input v-if="item.state === 'active' || item.state === 'inactive'" type="checkbox" :checked="selected.has(item.id)"
            :disabled="busy || !canManage" :aria-label="`选择 ${item.address}`"
            @change="selectAddress(item, ($event.target as HTMLInputElement).checked)" />
          <div class="apple-directory-record">
            <div class="apple-directory-heading">
              <strong>{{ item.address }}</strong>
              <ATag :color="item.state === 'active' ? 'success' : item.state === 'unknown' ? 'warning' : undefined">{{ stateLabels[item.state] }}</ATag>
              <ATag v-if="item.poolUsed" color="purple">工作台已使用</ATag>
            </div>
            <p v-if="item.label || item.note" class="apple-directory-muted">
              {{ [item.label, item.note].filter(Boolean).join(' · ') }}
            </p>
            <p v-if="item.forwardTo || item.createdAt !== null" class="apple-directory-meta apple-directory-muted">
              <span v-if="item.forwardTo">转发至 {{ item.forwardTo }}</span>
              <time v-if="item.createdAt !== null" :datetime="new Date(item.createdAt).toISOString()">{{ new Date(item.createdAt).toLocaleString('zh-CN') }}</time>
            </p>
          </div>
        </li>
      </ul>
      <p v-else class="apple-directory-empty apple-directory-muted" role="status">
        {{ loading || syncing ? '正在读取 Apple 地址…' : filter.search ? '没有找到匹配的地址，请更换关键词或清空搜索。'
          : filter.state === 'all' && !filter.poolUsedOnly ? '暂无地址记录。点击「同步 Apple 地址」读取 Apple 列表。' : '暂无符合筛选条件的地址。' }}
      </p>
    </div>
    <footer class="apple-directory-footer">
      <span class="apple-directory-muted">共 {{ requestPage?.total ?? 0 }} 个地址</span>
      <AppPagination v-if="pages > 1" class="apple-directory-pagination" :page="page" :pages="pages" :disabled="busy"
        show-less-items show-page-summary @update:page="changePage" />
    </footer>
  </section>
  <ConfirmDialog v-if="confirmation" :title="`批量${actionLabels[confirmation.action]} Apple 地址`"
    :confirm-label="`确认${actionLabels[confirmation.action]}`"
    :message="confirmation.action === 'delete'
      ? `将永久删除以下 ${confirmation.addresses.length} 个已停用地址，删除后无法恢复。工作台的历史邮件和使用记录会保留。`
      : `将停用以下 ${confirmation.addresses.length} 个 Apple 地址。停用后新邮件会退回发件人。`"
    @answer="confirm">
    <label v-if="confirmation.action === 'delete'" class="apple-cleanup">
      <input v-model="confirmation.removeFromPool" type="checkbox" />
      同时移除工作台地址池记录
    </label>
    <ul class="apple-directory-confirm-list" aria-label="此次操作的地址" tabindex="0">
      <li v-for="item in confirmation.addresses" :key="item.id">{{ item.address }}</li>
    </ul>
  </ConfirmDialog>
</template>

<style scoped>
.apple-directory { display: flex; flex: 1 1 0; flex-direction: column; min-inline-size: 0; min-block-size: 0; gap: 8px; }
.apple-directory-toolbar, .apple-directory-actions, .apple-directory-filters, .apple-directory-filter,
.apple-directory-used-filter, .apple-directory-select-all,
.apple-directory-meta, .apple-directory-heading, .apple-directory-progress, .apple-directory-footer {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px 8px;
}
.apple-directory-toolbar, .apple-directory-footer { justify-content: space-between; }
.apple-directory-footer { flex-shrink: 0; min-block-size: 32px; }
.apple-directory-filter label, .apple-directory-used-filter { color: var(--mail-muted); font-size: 13px; font-weight: 600; }
.apple-directory-filter select { padding: 0 7px; min-block-size: 32px; border: 1px solid var(--mail-border); border-radius: 7px; background: var(--color-surface); color: var(--mail-ink); font: inherit; }
.apple-directory-used-filter { min-block-size: 32px; }
.apple-directory-used-filter, .apple-directory-select-all { cursor: pointer; }
.apple-directory-used-filter input, .apple-directory-select-all input { margin: 0; accent-color: var(--mail-blue); }
.apple-directory-muted { margin: 0; color: var(--mail-muted); font-size: 13px; overflow-wrap: anywhere; }
.apple-directory-list { flex: 1 1 0; min-block-size: 64px; overflow-y: auto; scrollbar-gutter: stable; overscroll-behavior: contain; }
.apple-directory-list ul, .apple-directory-results ul, .apple-directory-confirm-list { margin: 0; list-style: none; padding: 0; }
.apple-directory-row { display: grid; grid-template-columns: 16px minmax(0, 1fr); align-items: start; gap: 8px; min-block-size: 42px; padding: 8px 12px; }
.apple-directory-row + .apple-directory-row { border-block-start: 1px solid var(--mail-border); }
.apple-directory-row input { margin: 4px 0 0; }
.apple-directory-record { grid-column: 2; display: grid; min-inline-size: 0; gap: 4px; }
.apple-directory-heading strong { min-inline-size: 0; overflow-wrap: anywhere; }
.apple-directory-heading :deep(.ant-tag) { margin-inline-end: 0; }
.apple-directory-empty { display: grid; place-items: center; min-block-size: 100%; padding: 12px; text-align: center; }
.apple-directory-progress progress { inline-size: min(140px, 40%); accent-color: var(--mail-blue-hover); }
.apple-directory-progress { font-size: 13px; }
.apple-directory-results { padding: 8px 12px; }
.apple-directory-results summary { cursor: pointer; }
.apple-directory-results ul, .apple-directory-confirm-list { max-block-size: min(140px, 25dvh); overflow-y: auto; overscroll-behavior: contain; }
.apple-directory-results li { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); gap: 8px; padding: 6px 0; overflow-wrap: anywhere; }
.apple-directory-results li + li, .apple-directory-confirm-list li + li { border-block-start: 1px solid var(--mail-border, var(--color-border)); }
.apple-cleanup { display: flex; align-items: center; gap: 6px; margin-bottom: 10px; }
.apple-directory-confirm-list li { padding: 5px 0; overflow-wrap: anywhere; }
.apple-directory-failure { color: var(--color-danger); }

@media (max-width: 560px) {
  .apple-directory-pagination :deep(.ant-pagination-item),
  .apple-directory-pagination :deep(.ant-pagination-jump-prev),
  .apple-directory-pagination :deep(.ant-pagination-jump-next) { display: none; }
  .apple-directory-results li { grid-template-columns: 1fr; gap: 2px; }
}
</style>
