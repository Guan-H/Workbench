<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { Alert as AAlert, Button as AButton, Spin as ASpin } from 'ant-design-vue'
import { Copy, ExternalLink, X } from 'lucide-vue-next'
import AppDialog from '../../shared/AppDialog.vue'
import { mailboxApi, mailboxError, mailFolderLabels, verificationHost, type MailDetail, type MailSummary } from './mailbox-api'

const props = defineProps<{ message: MailSummary; formatTime: (date: string) => string }>()
const emit = defineEmits<{ close: []; copy: [value: string, kind: '验证码' | '链接'] }>()
const request = new AbortController()
const detail = ref<MailDetail>()
const tab = ref<'body' | 'raw'>('body')
const loading = ref(true)
const error = ref('')
const pending = ref<string>()
const cancelButton = ref<{ $el: HTMLButtonElement }>()
let previous: HTMLElement | undefined
const links = computed(() => detail.value?.verificationLinks.filter(link => verificationHost(link)) ?? [])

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
</script>

<template>
  <AppDialog :label="pending ? '确认打开验证链接' : '邮件详情'" :width="pending ? 470 : 760">
    <section v-if="pending" class="mail-link-confirm" @keydown.esc.stop.prevent="dismissConfirmation">
      <h2>打开验证链接</h2>
      <p>将在浏览器新标签页打开以下域名。</p>
      <strong>{{ verificationHost(pending) }}</strong>
      <p>验证结果请以官方页面为准。</p>
      <footer>
        <AButton ref="cancelButton" @click="dismissConfirmation">取消</AButton>
        <AButton type="primary" @click="openLink">确认打开</AButton>
      </footer>
    </section>
    <section v-else class="mail-detail">
      <header>
        <h2>{{ message.subject || '无主题' }}</h2>
        <AButton type="text" class="icon-button" aria-label="关闭邮件详情" title="关闭邮件详情" @click="emit('close')"><X :size="18" /></AButton>
      </header>
      <dl>
        <dt>发件人</dt><dd>{{ message.sender || '未知发件人' }}</dd>
        <dt>收件人</dt><dd>{{ message.recipients.join('、') }}</dd>
        <dt>收件时间</dt><dd>{{ formatTime(message.receivedAt) }}</dd>
        <dt>来源</dt><dd>{{ mailFolderLabels[message.sourceFolder] }}</dd>
      </dl>
      <AButton v-if="message.code" size="small" class="detail-copy" @click="emit('copy', message.code, '验证码')">
        <Copy :size="14" />复制验证码
      </AButton>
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
        <div class="mail-detail-tabs" aria-label="邮件内容视图">
          <AButton :type="tab === 'body' ? 'primary' : 'default'" size="small" :aria-pressed="tab === 'body'" @click="tab = 'body'">正文</AButton>
          <AButton :type="tab === 'raw' ? 'primary' : 'default'" size="small" :aria-pressed="tab === 'raw'" @click="tab = 'raw'">原文</AButton>
        </div>
        <AAlert v-if="detail.detailStatus === 'too-large'" type="warning" show-icon message="邮件超过 8 MiB，请到原邮箱查看正文和原文。" />
        <AAlert v-else-if="detail.detailStatus === 'decode-failed' && tab === 'body'" type="warning" show-icon message="正文解码失败，可以切换到原文查看。" />
        <pre v-else class="mail-content" tabindex="0">{{ tab === 'body' ? detail.body || '邮件没有文本正文。' : detail.raw || '原文不可用。' }}</pre>
      </template>
    </section>
  </AppDialog>
</template>

<style scoped>
.mail-detail header { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; }
.mail-detail h2, .mail-link-confirm h2 { margin: 0 0 12px; overflow-wrap: anywhere; }
.mail-detail dl { display: grid; grid-template-columns: auto 1fr; gap: 5px 12px; margin: 0 0 12px; font-size: 13px; }
.mail-detail dt { color: var(--color-text-muted); }
.mail-detail dd { margin: 0; overflow-wrap: anywhere; }
.detail-copy { margin-bottom: 12px; }
.mail-detail-state { display: flex; align-items: center; justify-content: center; gap: 10px; padding: 30px 0; }
.mail-links { display: grid; gap: 8px; padding: 12px; border: 1px solid var(--color-border); border-radius: 10px; background: var(--color-accent-soft); }
.mail-link-row { display: flex; flex-wrap: wrap; align-items: center; gap: 6px; }
.mail-link-row > span { flex: 1 0 max-content; }
.mail-detail-tabs { display: flex; gap: 7px; margin: 14px 0 8px; }
.mail-content { max-height: min(42dvh, 390px); margin: 0; padding: 12px; overflow: auto; white-space: pre-wrap; overflow-wrap: anywhere; font-size: 13px; border: 1px solid var(--color-border); border-radius: 8px; }
.mail-link-confirm strong { display: block; padding: 12px; margin-bottom: 12px; border-radius: 8px; background: var(--color-accent-soft); }
.mail-link-confirm footer { display: flex; justify-content: flex-end; gap: 8px; margin-top: 18px; }
</style>
