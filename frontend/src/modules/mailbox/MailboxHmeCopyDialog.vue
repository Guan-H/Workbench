<script setup lang="ts">
import { computed, onBeforeUnmount, ref } from 'vue'
import { Alert as AAlert, Button as AButton } from 'ant-design-vue'
import AppDialog from '../../shared/AppDialog.vue'
import { mailboxApi, mailboxError } from './mailbox-api'

const props = defineProps<{ addresses: string[]; clipboardWritten: boolean; poolAccountId?: string }>()
const emit = defineEmits<{ close: []; changed: [] }>()
const open = ref(true)
const marking = ref(false)
const clipboardWritten = ref(props.clipboardWritten)
const remaining = ref(props.addresses.length)
const marked = ref(0)
const markError = ref('')
const text = computed(() => props.addresses.join('\n'))
const markBatchSize = 1000
let active = true

async function copyAgain() {
  try {
    await navigator.clipboard.writeText(text.value)
    clipboardWritten.value = true
  } catch {
    clipboardWritten.value = false
  }
}

function close() {
  if (!marking.value) open.value = false
}

async function markCopiedAddresses() {
  if (marking.value || !remaining.value) return
  marking.value = true
  markError.value = ''
  try {
    while (active && remaining.value) {
      const offset = props.addresses.length - remaining.value
      const chunk = props.addresses.slice(offset, offset + markBatchSize)
      const result = await mailboxApi.markCopiedHiddenAddressesUsed(chunk, props.poolAccountId)
      marked.value += result.marked
      remaining.value -= chunk.length
    }
  } catch (cause) {
    markError.value = mailboxError(cause)
  } finally {
    if (active) emit('changed')
    marking.value = false
  }
}

onBeforeUnmount(() => { active = false })
</script>

<template>
  <AppDialog label="复制可用邮箱" :width="600" :open="open" :after-close="() => emit('close')" keyboard
    transition-name="hme-modal-fade" mask-transition-name="hme-modal-fade" @cancel="close">
    <section class="mail-account-form mailbox-surface hme-copy-dialog">
      <header class="mail-account-header hme-copy-header"><h2>复制可用邮箱</h2></header>
      <div class="mail-account-fields hme-copy-content">
        <p class="hme-copy-note" role="status">
          {{ clipboardWritten ? `已复制 ${addresses.length} 个地址` : `可手动复制以下 ${addresses.length} 个地址` }}
        </p>
        <textarea readonly aria-label="复制的邮箱地址" :rows="Math.min(10, Math.max(3, addresses.length))"
          :value="text" spellcheck="false" />
        <p v-if="!remaining" class="hme-copy-note" role="status">
          已确认标记 {{ marked }} 个地址为已使用。<template v-if="marked < addresses.length"> 其余地址已离开可使用范围。</template>
        </p>
        <AAlert v-if="markError" type="error" show-icon
          :message="`${markError} 已确认标记 ${marked} 个地址，可以重试剩余地址。`" />
      </div>
      <footer class="mail-account-actions hme-copy-actions">
        <AButton @click="copyAgain">重新复制</AButton>
        <AButton :disabled="marking" @click="close">关闭</AButton>
        <AButton type="primary" class="mail-primary-button" :loading="marking" :disabled="!remaining" @click="markCopiedAddresses">
          {{ markError ? '重试标记' : '标记为已使用' }}
        </AButton>
      </footer>
    </section>
  </AppDialog>
</template>

<style scoped src="./mailbox-account-dialog.css"></style>
<style scoped>
.hme-copy-dialog { border-radius: var(--mail-card-radius); }
.hme-copy-header { border-color: var(--mail-border); background: var(--mail-account-heading); }
.hme-copy-content { gap: 10px; }
.hme-copy-content textarea {
  inline-size: 100%;
  min-block-size: 80px;
  max-block-size: 40dvh;
  padding: 8px 10px;
  border: 1px solid var(--mail-border);
  border-radius: 8px;
  background: var(--color-surface);
  color: var(--mail-ink);
  font: 0.875rem/1.55 ui-monospace, monospace;
  resize: none;
}
.hme-copy-content textarea:focus-visible { outline: 2px solid var(--mail-blue); outline-offset: 2px; }
.hme-copy-note { margin: 0; color: var(--mail-muted); }
.hme-copy-actions { flex-shrink: 0; padding: 12px 24px; border-top: 1px solid var(--mail-border); }
@media (max-width: 560px) {
  .hme-copy-actions { padding-inline: 16px; }
}
</style>
