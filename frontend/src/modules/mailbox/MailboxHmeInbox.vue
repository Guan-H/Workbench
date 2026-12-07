<script setup lang="ts">
import { Button as AButton } from 'ant-design-vue'
import { ArrowLeft, Copy, ExternalLink, List, Mail, RefreshCw, Trash2 } from 'lucide-vue-next'
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import AppPagination from '../../shared/AppPagination.vue'
import ConfirmDialog from '../../shared/ConfirmDialog.vue'
import { mailboxApi, mailboxError, mailFolderLabel, verificationHost, type HiddenMailAddress, type MailDetail, type MailHistory, type MailSummary } from './mailbox-api'

const props = defineProps<{ alias: HiddenMailAddress }>()
const emit = defineEmits<{ back: []; copy: [value: string, label: string] }>()
const pageSize = 5
const history = ref<MailHistory>()
const activeId = ref('')
const preview = ref<MailDetail>()
const heading = ref<HTMLElement>()
const receiving = ref(false)
const reading = ref(false)
const listError = ref('')
const previewError = ref('')
const actionNotice = ref('')
const actionError = ref('')
const pendingDeletion = ref<MailSummary>()
const pendingLink = ref<string>()
const deleting = ref(false)
const message = computed(() => history.value?.items.find(item => item.id === activeId.value))
const links = computed(() => preview.value?.verificationLinks.filter(link => verificationHost(link)) ?? [])
const pendingLinkHost = computed(() => pendingLink.value && verificationHost(pendingLink.value))
const pages = computed(() => Math.max(1, Math.ceil((history.value?.total ?? 0) / pageSize)))
const time = new Intl.DateTimeFormat('zh-CN', { month: 'numeric', day: 'numeric', hour: '2-digit', minute: '2-digit' })
let listRequest: AbortController | undefined
let previewRequest: AbortController | undefined
let interval: ReturnType<typeof setInterval> | undefined
let active = true

async function load(page = history.value?.page ?? 1) {
  listRequest?.abort()
  const request = new AbortController()
  listRequest = request
  try {
    const value = await mailboxApi.history(props.alias.mailboxId, props.alias.address, '', page, request.signal, pageSize)
    if (request.signal.aborted) return
    const lastPage = Math.max(1, Math.ceil(value.total / pageSize))
    if (page > lastPage) {
      await load(lastPage)
      return
    }
    const previousNewest = history.value?.items[0]?.id
    const changed = history.value && value.items[0]?.id !== previousNewest
    history.value = value
    listError.value = ''
    if (changed) actionNotice.value = ''
    if ((changed && activeId.value === previousNewest) || !value.items.some(item => item.id === activeId.value)) {
      activeId.value = value.items[0]?.id ?? ''
    }
  } catch (cause) {
    if (!request.signal.aborted) listError.value = mailboxError(cause)
  } finally {
    if (listRequest === request) listRequest = undefined
  }
}

watch(activeId, async (id, _, cleanup) => {
  preview.value = undefined
  previewError.value = ''
  reading.value = !!id
  if (!id) return
  const request = new AbortController()
  previewRequest = request
  cleanup(() => request.abort())
  try {
    const value = await mailboxApi.detail(id, request.signal, false)
    if (!request.signal.aborted) preview.value = value
  } catch (cause) {
    if (!request.signal.aborted) previewError.value = mailboxError(cause)
  } finally {
    if (!request.signal.aborted) reading.value = false
  }
})

async function receive() {
  receiving.value = true
  actionError.value = ''
  actionNotice.value = ''
  try {
    await mailboxApi.refresh(props.alias.mailboxId)
    if (!active) return
    actionNotice.value = '已请求收取，列表会自动更新。'
    await load(1)
  } catch (cause) {
    if (active) actionError.value = mailboxError(cause)
  } finally {
    receiving.value = false
  }
}

async function confirmDeletion(accepted: boolean) {
  const selected = pendingDeletion.value
  pendingDeletion.value = undefined
  if (!accepted || !selected || deleting.value) return
  deleting.value = true
  actionError.value = ''
  actionNotice.value = ''
  try {
    await mailboxApi.deleteMessages([selected.id])
    if (!active) return
    if (history.value?.items.some(item => item.id === selected.id)) {
      history.value = { ...history.value, total: history.value.total - 1,
        items: history.value.items.filter(item => item.id !== selected.id) }
    }
    if (activeId.value === selected.id) activeId.value = history.value?.items[0]?.id ?? ''
    await load()
    if (active) actionNotice.value = '工作台邮件已删除。'
  } catch (cause) {
    if (active) actionError.value = mailboxError(cause)
  } finally {
    deleting.value = false
  }
}

function confirmLink(accepted: boolean) {
  const link = pendingLink.value
  pendingLink.value = undefined
  if (accepted && link && verificationHost(link)) window.open(link, '_blank', 'noopener,noreferrer')
}

onMounted(() => {
  heading.value?.focus()
  void load()
  interval = setInterval(() => { if (!listRequest) void load() }, 3000)
})
onBeforeUnmount(() => {
  active = false
  clearInterval(interval)
  listRequest?.abort()
  previewRequest?.abort()
})
</script>

<template>
  <section class="alias-inbox" aria-label="匿名地址来信">
    <div class="alias-inbox-head">
      <AButton type="text" size="small" @click="emit('back')"><ArrowLeft :size="15" aria-hidden="true" />返回地址池</AButton>
      <h3 ref="heading" tabindex="-1">{{ alias.address }}</h3>
      <div class="alias-inbox-actions">
        <AButton size="small" @click="emit('copy', alias.address, '地址')"><Copy :size="14" aria-hidden="true" />复制地址</AButton>
        <AButton type="primary" class="mail-primary-button" size="small" :loading="receiving" @click="receive"><RefreshCw :size="14" aria-hidden="true" />收取来信</AButton>
      </div>
    </div>
    <p v-if="actionError || listError" class="alias-inbox-error" role="alert">{{ actionError || listError }}</p>
    <p v-else-if="actionNotice" class="alias-inbox-hint" role="status">{{ actionNotice }}</p>
    <p v-if="!history && !listError" class="alias-inbox-hint" role="status">正在读取来信…</p>
    <p v-else-if="history && !history.total" class="mail-card alias-inbox-empty">这个地址还没有来信。</p>
    <div v-else-if="history?.items.length" class="alias-inbox-grid">
      <div class="mail-card alias-inbox-list">
        <h4 class="alias-inbox-list-title"><List :size="15" aria-hidden="true" />收件记录</h4>
        <ul aria-label="该地址的来信">
          <li v-for="item in history.items" :key="item.id">
            <button type="button" :aria-pressed="item.id === activeId" @click="activeId = item.id">
              <span class="mail-row-mark"><Mail :size="15" aria-hidden="true" /></span>
              <span class="alias-inbox-row-label">
                <strong>{{ item.subject || '无主题' }}</strong>
                <span>{{ item.sender || '未知发件人' }}</span>
              </span>
            </button>
          </li>
        </ul>
        <AppPagination v-if="pages > 1" :page="history.page" :pages="pages" :page-size="pageSize" :total="history.total"
          show-page-summary @update:page="load" />
      </div>
      <article v-if="message" class="mail-card alias-inbox-preview" aria-label="邮件预览">
        <header class="alias-inbox-preview-head">
          <h4>{{ message.subject || '无主题' }}</h4>
          <AButton type="text" danger size="small" :loading="deleting" @click="pendingDeletion = message">
            <Trash2 :size="14" aria-hidden="true" />删除邮件
          </AButton>
        </header>
        <p class="alias-inbox-hint alias-inbox-meta">
          <time :datetime="message.receivedAt">{{ time.format(new Date(message.receivedAt)) }}</time>
          <span class="mail-folder-badge" :class="{ 'is-spam': message.sourceFolder === 'spam' }">{{ mailFolderLabel(message.sourceFolder, message.remoteFolder) }}</span>
        </p>
        <div v-if="message.code || links.length" class="alias-inbox-copy">
          <output v-if="message.code" class="mail-code-digits alias-inbox-digits" aria-label="邮件验证码">
            <span v-for="(digit, index) in message.code" :key="index">{{ digit }}</span>
          </output>
          <AButton v-if="message.code" type="primary" class="mail-primary-button" size="small" @click="emit('copy', message.code, '验证码')">复制验证码</AButton>
          <div v-for="(link, index) in links" :key="link" class="alias-inbox-actions alias-inbox-link-actions">
            <AButton size="small" @click="emit('copy', link, '链接')">
              {{ links.length > 1 ? `复制验证链接 ${index + 1}` : '复制验证链接' }}
            </AButton>
            <AButton size="small" @click="pendingLink = link">
              <ExternalLink :size="14" aria-hidden="true" />{{ links.length > 1 ? `打开验证链接 ${index + 1}` : '打开验证链接' }}
            </AButton>
          </div>
        </div>
        <p v-if="reading" class="alias-inbox-hint" role="status">正在读取邮件…</p>
        <p v-else-if="previewError" class="alias-inbox-error" role="alert">{{ previewError }}</p>
        <p v-else-if="preview?.body" class="alias-inbox-body">{{ preview.body }}</p>
        <p v-else-if="preview" class="alias-inbox-hint">暂无可显示的正文。</p>
      </article>
    </div>
  </section>
  <ConfirmDialog v-if="pendingDeletion" title="删除邮件" confirm-label="确认删除"
    :message="`将删除工作台中的「${pendingDeletion.subject || '无主题'}」。原邮箱里的邮件会保留。`"
    @answer="confirmDeletion" />
  <ConfirmDialog v-if="pendingLinkHost" title="确认打开验证链接" confirm-label="确认打开"
    :message="`将在新标签页打开 ${pendingLinkHost}。`" @answer="confirmLink" />
</template>

<style scoped>
.alias-inbox { display: grid; gap: 8px; min-width: 0; }
.alias-inbox-head { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; padding: 8px 10px; border: 1px solid var(--mail-code-border); border-radius: 12px; background: var(--mail-blue-tint); }
.alias-inbox-head h3 { margin: 0; font-size: 14px; font-weight: 650; overflow-wrap: anywhere; }
.alias-inbox-head > button { color: var(--mail-blue-hover); }
.alias-inbox-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 7px; }
.alias-inbox-head .alias-inbox-actions { margin-inline-start: auto; }
.alias-inbox-hint, .alias-inbox-error { margin: 0; color: var(--mail-muted); font-size: 13px; }
.alias-inbox-error { color: var(--ant-error-color, #a61d24); }
.alias-inbox-empty { margin: 0; padding: 24px 12px; text-align: center; color: var(--mail-muted); }
.alias-inbox-grid { display: grid; grid-template-columns: minmax(170px, 2fr) minmax(0, 3fr); gap: 8px; align-items: start; }
.alias-inbox-list { display: grid; align-content: start; overflow: hidden; }
.alias-inbox-list-title { display: flex; align-items: center; gap: 6px; margin: 0; padding: 11px 12px; font-size: 15px; }
.alias-inbox-list-title svg { color: var(--mail-blue); }
.alias-inbox-list ul { list-style: none; margin: 0; padding: 0; }
.alias-inbox-list button { display: flex; align-items: center; gap: 8px; width: 100%; min-height: 43px; text-align: start; padding: 5px 10px; border: 0; border-top: 1px solid var(--mail-border); background: transparent; cursor: pointer; color: var(--mail-ink); }
.alias-inbox-list button:focus-visible { outline-offset: -3px; }
.alias-inbox-list button:hover { background: var(--mail-row-hover); }
.alias-inbox-list button[aria-pressed='true'] { background: var(--mail-blue-tint); box-shadow: inset 3px 0 var(--mail-blue); }
.alias-inbox-row-label { display: grid; gap: 2px; min-width: 0; }
.alias-inbox-row-label > * { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.alias-inbox-row-label > span { color: var(--mail-muted); font-size: 12px; }
.alias-inbox-preview { display: grid; align-content: start; gap: 9px; padding: 12px 14px; overflow-wrap: anywhere; }
.alias-inbox-preview-head { display: flex; align-items: start; justify-content: space-between; gap: 8px; }
.alias-inbox-preview-head > button { flex-shrink: 0; }
.alias-inbox-preview h4 { margin: 0; font-size: 16px; }
.alias-inbox-meta { display: flex; align-items: center; flex-wrap: wrap; gap: 6px; }
.alias-inbox-copy { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 8px; padding: 8px; border-radius: 10px; border: 1px solid var(--mail-code-border); background: var(--mail-code-background); }
.alias-inbox-link-actions { flex-basis: 100%; }
.alias-inbox-link-actions > button:last-child { color: var(--mail-blue-hover); }
.alias-inbox-digits { --mail-code-digit-size: 1.35rem; --mail-code-digit-radius: 8px; max-width: 260px; gap: 5px; margin: 0; }
.alias-inbox-body { max-height: min(24rem, 42dvh); overflow: auto; margin: 0; padding: 8px 0; border-top: 1px solid var(--mail-border); white-space: pre-wrap; font-size: 13px; }
@media (max-width: 620px) {
  .alias-inbox-grid { grid-template-columns: minmax(0, 1fr); }
  .alias-inbox-list ul { max-block-size: 9rem; overflow-y: auto; }
  .alias-inbox-head .alias-inbox-actions { width: 100%; margin-inline-start: 0; }
}
</style>
