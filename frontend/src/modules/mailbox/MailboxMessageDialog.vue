<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { Alert as AAlert, Button as AButton, Spin as ASpin } from 'ant-design-vue'
import DOMPurify from 'dompurify'
import { ChevronDown, Copy, ExternalLink, X } from 'lucide-vue-next'
import AppDialog from '../../shared/AppDialog.vue'
import MailboxHiddenRecipient from './MailboxHiddenRecipient.vue'
import { mailboxApi, mailboxError, mailFolderLabel, verificationHost, type MailDetail, type MailSummary } from './mailbox-api'

const props = defineProps<{ message: MailSummary; formatTime: (date: string) => string }>()
const emit = defineEmits<{ close: []; copy: [value: string, kind: '验证码' | '链接'] }>()
const request = new AbortController()
const detail = ref<MailDetail>()
const tab = ref<'body' | 'raw'>('body')
const showMetadata = ref(false)
const loading = ref(true)
const error = ref('')
const pending = ref<string>()
const cancelButton = ref<{ $el: HTMLButtonElement }>()
const scrollArea = ref<HTMLElement>()
let previous: HTMLElement | undefined
const links = computed(() => detail.value?.verificationLinks.filter(link => verificationHost(link)) ?? [])
const subject = computed(() => props.message.subject || '无主题')
const sender = computed(() => props.message.sender || '未知发件人')
const folder = computed(() => mailFolderLabel(props.message.sourceFolder, props.message.remoteFolder))
const hiddenRecipient = computed(() => detail.value?.message.hiddenRecipient ?? props.message.hiddenRecipient)
const renderedBody = computed(() => detail.value?.bodyHtml ? DOMPurify.sanitize(detail.value.bodyHtml, {
  USE_PROFILES: { html: true },
  FORBID_TAGS: ['style', 'img', 'picture', 'source', 'video', 'audio', 'iframe', 'form', 'object', 'embed', 'link', 'meta'],
  FORBID_ATTR: ['style', 'src', 'srcset', 'href', 'background', 'poster', 'ping', 'action', 'formaction', 'srcdoc'],
}) : '')

onMounted(async () => {
  try {
    detail.value = await mailboxApi.detail(props.message.id, request.signal)
  } catch (cause) {
    if (!request.signal.aborted) error.value = mailboxError(cause)
  } finally {
    loading.value = false
  }
})
onBeforeUnmount(() => request.abort())

async function confirmLink(link: string) {
  if (!verificationHost(link)) return
  previous = document.activeElement as HTMLElement
  pending.value = link
  await nextTick()
  cancelButton.value?.$el.focus()
}

async function dismissConfirmation() {
  pending.value = undefined
  await nextTick()
  previous?.focus()
}

function openLink() {
  const link = pending.value
  if (link && verificationHost(link)) window.open(link, '_blank', 'noopener,noreferrer')
  void dismissConfirmation()
}

function selectTab(value: 'body' | 'raw') {
  if (tab.value === value) return
  tab.value = value
  if (scrollArea.value) scrollArea.value.scrollTop = 0
}

function toggleMetadata() {
  showMetadata.value = !showMetadata.value
  if (showMetadata.value && scrollArea.value) scrollArea.value.scrollTop = 0
}
</script>

<template>
  <AppDialog :label="pending ? '确认打开验证链接' : '邮件详情'" :width="pending ? 470 : 700">
    <section v-show="pending" class="mail-dialog-frame mail-link-confirm" @keydown.esc.stop.prevent="dismissConfirmation">
      <header class="mail-dialog-header"><h2>打开验证链接</h2></header>
      <div class="mail-dialog-scroll mail-link-description">
        <p>将在浏览器新标签页打开以下域名。</p>
        <strong v-if="pending">{{ verificationHost(pending) }}</strong>
        <p>验证结果请以官方页面为准。</p>
      </div>
      <footer class="mail-link-footer">
        <AButton ref="cancelButton" @click="dismissConfirmation">取消</AButton>
        <AButton type="primary" @click="openLink">确认打开</AButton>
      </footer>
    </section>
    <section v-show="!pending" class="mail-dialog-frame mail-reader" @keydown.esc.stop.prevent="emit('close')">
      <header class="mail-dialog-header mail-reader-header">
        <div class="mail-reader-heading">
          <h2 :title="subject">{{ subject }}</h2>
          <div class="mail-envelope">
            <span class="mail-envelope-sender" :title="sender">{{ sender }}</span>
            <time :datetime="message.receivedAt">{{ formatTime(message.receivedAt) }}</time>
            <span class="mail-folder" :title="folder">{{ folder }}</span>
          </div>
          <MailboxHiddenRecipient v-if="hiddenRecipient" class="mail-reader-recipient" :address="hiddenRecipient" />
        </div>
        <AButton type="text" class="icon-button" aria-label="关闭邮件详情" title="关闭邮件详情" @click="emit('close')"><X :size="18" /></AButton>
      </header>
      <div class="mail-reader-toolbar">
        <div class="mail-detail-tabs" role="group" aria-label="邮件内容视图">
          <button type="button" :aria-pressed="tab === 'body'" :disabled="!detail" @click="selectTab('body')">正文</button>
          <button type="button" :aria-pressed="tab === 'raw'" :disabled="!detail" @click="selectTab('raw')">原文</button>
        </div>
        <div class="mail-reader-actions">
          <AButton v-if="message.code" type="text" size="small" @click="emit('copy', message.code, '验证码')">
            <Copy :size="14" />复制验证码
          </AButton>
          <AButton type="text" size="small" :aria-expanded="showMetadata" aria-controls="mail-message-metadata" @click="toggleMetadata">
            邮件信息<ChevronDown :size="14" :class="{ 'is-open': showMetadata }" aria-hidden="true" />
          </AButton>
        </div>
      </div>
      <div ref="scrollArea" class="mail-dialog-scroll mail-detail-scroll">
        <dl v-show="showMetadata" id="mail-message-metadata" class="mail-meta">
          <dt>主题</dt><dd>{{ subject }}</dd>
          <dt>发件人</dt><dd>{{ sender }}</dd>
          <dt>收件人</dt><dd>{{ message.recipients.join('、') }}</dd>
          <dt>收件时间</dt><dd>{{ formatTime(message.receivedAt) }}</dd>
          <dt>来源</dt><dd>{{ folder }}</dd>
        </dl>
        <div v-if="loading" class="mail-detail-state" role="status"><ASpin />正在读取邮件</div>
        <AAlert v-else-if="error" type="error" show-icon :message="error" />
        <template v-else-if="detail">
          <div v-if="links.length" class="mail-links">
            <div v-for="(link, index) in links" :key="link" class="mail-link-row">
              <span>SheerID 验证链接<span v-if="links.length > 1"> {{ index + 1 }}</span></span>
              <AButton size="small" @click="emit('copy', link, '链接')"><Copy :size="14" />复制链接</AButton>
              <AButton size="small" @click="confirmLink(link)"><ExternalLink :size="14" />打开验证链接</AButton>
            </div>
          </div>
          <AAlert v-if="detail.detailStatus === 'too-large'" type="warning" show-icon message="邮件超过 8 MiB，请到原邮箱查看正文和原文。" />
          <AAlert v-else-if="detail.detailStatus === 'decode-failed' && tab === 'body'" type="warning" show-icon message="正文解码失败，可以切换到原文查看。" />
          <pre v-else-if="tab === 'raw'" class="mail-content mail-raw" tabindex="0">{{ detail.raw || '原文不可用。' }}</pre>
          <div v-else-if="renderedBody" class="mail-content mail-rich-body" v-html="renderedBody"></div>
          <div v-else class="mail-content mail-plain-body">{{ detail.body || '邮件没有文本正文。' }}</div>
        </template>
      </div>
    </section>
  </AppDialog>
</template>

<style scoped>
.mail-dialog-frame {
  display: flex;
  flex-direction: column;
  max-height: calc(100dvh - 40px);
  overflow: hidden;
  border-radius: 14px;
  color: var(--color-text);
  background: var(--color-surface);
}
.mail-dialog-header {
  display: flex;
  flex-shrink: 0;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  min-height: 60px;
  padding: 10px 24px;
  border-bottom: 1px solid var(--color-border);
}
.mail-dialog-header h2 { margin: 0; font-size: 18px; }
.mail-dialog-header .icon-button { flex-shrink: 0; width: 38px; height: 38px; }
.mail-dialog-scroll { min-height: 0; padding: 20px 24px 24px; overflow-y: auto; overscroll-behavior: contain; }
.mail-reader { max-height: min(610px, 76dvh); }
.mail-reader-header { min-height: 0; align-items: flex-start; padding: 16px 20px 12px 24px; border-bottom: 0; }
.mail-reader-heading { flex: 1; min-width: 0; }
.mail-reader-recipient { margin-top: 6px; }
.mail-reader-heading h2 {
  display: -webkit-box;
  overflow: hidden;
  overflow-wrap: anywhere;
  font-size: 20px;
  line-height: 1.35;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 2;
}
.mail-envelope { display: flex; flex-wrap: wrap; align-items: center; gap: 4px 10px; margin-top: 6px; color: var(--color-text-muted); font-size: 12px; }
.mail-envelope-sender, .mail-folder { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.mail-envelope-sender { max-width: 100%; }
.mail-envelope time { white-space: nowrap; }
.mail-folder { max-width: 10rem; padding: 1px 7px; border-radius: 5px; color: var(--color-primary); background: var(--color-accent-soft); }
.mail-reader-toolbar {
  display: flex;
  flex: 0 0 auto;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 5px 10px;
  padding: 6px 20px 7px 24px;
  border-block: 1px solid var(--color-border);
  background: var(--color-background);
}
.mail-detail-tabs { display: inline-flex; gap: 2px; padding: 2px; border: 1px solid var(--color-border); border-radius: 7px; background: var(--color-surface); }
.mail-detail-tabs button { padding: 3px 10px; border: 0; border-radius: 4px; color: var(--color-text-muted); background: transparent; font: inherit; font-size: 13px; cursor: pointer; }
.mail-detail-tabs button[aria-pressed='true'] { color: var(--color-primary); background: var(--color-accent-soft); font-weight: 600; }
.mail-detail-tabs button:disabled { opacity: 0.65; cursor: default; }
.mail-reader-actions { display: flex; align-items: center; flex-wrap: wrap; gap: 2px; }
.mail-reader-actions .ant-btn { padding-inline: 6px; }
.mail-reader-actions .is-open { transform: rotate(180deg); }
.mail-detail-scroll { padding: 14px 24px 20px; }
.mail-meta { display: grid; grid-template-columns: auto minmax(0, 1fr); gap: 5px 12px; margin: 0 0 12px; padding: 10px 12px; border-radius: 7px; background: var(--color-background); font-size: 13px; }
.mail-meta dt { color: var(--color-text-muted); }
.mail-meta dd { margin: 0; overflow-wrap: anywhere; }
.mail-detail-state { display: flex; align-items: center; justify-content: center; gap: 10px; padding: 30px 0; }
.mail-links { display: grid; gap: 6px; margin-bottom: 12px; padding-bottom: 10px; border-bottom: 1px solid var(--color-border); }
.mail-link-row { display: flex; flex-wrap: wrap; align-items: center; gap: 5px 6px; }
.mail-link-row > span { flex: 1 0 max-content; color: var(--color-text-muted); font-size: 13px; }
.mail-content { margin: 0; overflow-wrap: anywhere; line-height: 1.7; }
.mail-raw, .mail-plain-body { white-space: pre-wrap; }
.mail-raw { padding: 10px 12px; border-radius: 7px; background: var(--color-background); font-size: 13px; }
.mail-rich-body { overflow-x: auto; }
.mail-rich-body > :deep(:first-child) { margin-top: 0; }
.mail-rich-body :deep(p) { margin-block: 0 0.85em; }
.mail-rich-body :deep(:is(h1, h2, h3, h4, h5, h6)) { margin-block: 0.75em 0.35em; line-height: 1.35; }
.mail-rich-body :deep(:is(ul, ol)) { padding-inline-start: 1.6em; }
.mail-rich-body :deep(blockquote) { margin-inline: 0; padding-inline-start: 0.9em; border-inline-start: 3px solid var(--color-border); }
.mail-rich-body :deep(pre) { white-space: pre-wrap; overflow-wrap: anywhere; }
.mail-rich-body :deep(table) { max-width: 100%; margin-block: 0.75em 1em; border-collapse: collapse; }
.mail-rich-body :deep(:is(th, td)) { padding: 6px 10px; border-bottom: 1px solid var(--color-border); }
.mail-rich-body :deep(th) { background: var(--color-background); }
.mail-rich-body :deep(th:not([align])) { text-align: start; }
.mail-rich-body :deep(a:not([href])) { color: inherit; text-decoration: inherit; }
.mail-link-description p { margin: 0; }
.mail-link-description strong { display: block; margin-block: 10px; padding: 12px; overflow-wrap: anywhere; border-radius: 8px; background: var(--color-accent-soft); }
.mail-link-footer { display: flex; flex: 0 0 auto; flex-wrap: wrap; justify-content: flex-end; gap: 8px; padding: 12px 24px; border-top: 1px solid var(--color-border); }

@media (max-width: 560px) {
  .mail-dialog-frame { max-height: calc(100dvh - 24px); }
  .mail-reader { max-height: min(560px, calc(100dvh - 48px)); }
  .mail-dialog-header, .mail-dialog-scroll, .mail-link-footer, .mail-reader-toolbar { padding-inline: 14px; }
  .mail-dialog-header .icon-button, .mail-link-footer .ant-btn { min-height: 44px; }
  .mail-dialog-header .icon-button { width: 44px; }
  .mail-reader-heading h2 { font-size: 17px; }
  .mail-envelope { column-gap: 7px; }
  .mail-detail-tabs button, .mail-reader-actions .ant-btn { min-height: 34px; }
  .mail-link-row > span { flex: 0 0 100%; }
}
</style>
