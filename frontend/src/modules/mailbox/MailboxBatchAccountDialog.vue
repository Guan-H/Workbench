<script setup lang="ts">
import { computed, onBeforeUnmount, reactive, ref } from 'vue'
import { Alert as AAlert, Button as AButton, Checkbox as ACheckbox, Select as ASelect, Tag as ATag, Textarea as ATextarea } from 'ant-design-vue'
import { ListPlus } from 'lucide-vue-next'
import AppDialog from '../../shared/AppDialog.vue'
import { ApiError } from '../../shared/api/client'
import { mailboxApi, providers, type MailboxAccount, type MailProvider } from './mailbox-api'

const props = defineProps<{ accounts: readonly MailboxAccount[] }>()
const emit = defineEmits<{ close: []; finished: [] }>()

const maxAccounts = 20
const provider = ref<MailProvider>('alibaba')
const providerOptions = (Object.keys(providers) as MailProvider[]).map(value => ({ value, label: providers[value].label }))
const watchSpam = ref(true)
const includeHistory = ref(true)
const syncAllFolders = ref(true)
const pasted = ref('')
const error = ref('')
const running = ref(false)
const stopRequested = ref(false)
let mounted = true

type ImportState = 'pending' | 'testing' | 'added' | 'skipped' | 'failed' | 'unknown'
type ImportResult = { line: number; email: string; state: ImportState; detail?: string }
const results = ref<ImportResult[]>([])
const states: Record<ImportState, { label: string; color?: string }> = {
  pending: { label: '未处理' },
  testing: { label: '测试连接中', color: 'processing' },
  added: { label: '已添加', color: 'success' },
  skipped: { label: '已跳过' },
  failed: { label: '失败', color: 'error' },
  unknown: { label: '待确认', color: 'warning' },
}

const added = computed(() => results.value.filter(result => result.state === 'added').length)
const skipped = computed(() => results.value.filter(result => result.state === 'skipped').length)
const failed = computed(() => results.value.filter(result => result.state === 'failed').length)
const unknown = computed(() => results.value.filter(result => result.state === 'unknown').length)
const pending = computed(() => results.value.filter(result => result.state === 'pending' || result.state === 'testing').length)
const remaining = computed(() => results.value.filter(result => result.state === 'pending' || result.state === 'failed' || result.state === 'unknown'))

function parseAccounts(value: string) {
  if (value.length > maxAccounts * 1300) return `粘贴的内容过长，请将账号分成每批最多 ${maxAccounts} 个。`
  const lines = value.split(/\r\n|\n|\r/u)
  const accounts = []
  for (const [index, row] of lines.entries()) {
    if (!row.trim()) continue
    if (accounts.length === maxAccounts) return `每批最多导入 ${maxAccounts} 个账号。`
    const separator = row.search(/[\t,，]/u)
    const email = separator < 0 ? '' : row.slice(0, separator).trim()
    const credential = separator < 0 ? '' : row.slice(separator + 1).trim()
    if (!/^[^\s@]+@[^\s@]+$/u.test(email) || email.length > 254 || !credential || credential.length > 1024 || /[\u0000-\u001f\u007f-\u009f]/u.test(credential)) {
      return `第 ${index + 1} 行格式有误，请填写一列邮箱地址和一列专用凭据。`
    }
    accounts.push({ line: index + 1, email, credential })
  }
  return accounts.length ? accounts : '请粘贴要导入的邮箱账号。'
}

async function start() {
  if (running.value || results.value.length) return
  error.value = ''
  const entries = parseAccounts(pasted.value)
  if (typeof entries === 'string') {
    error.value = entries
    return
  }

  const selectedProvider = provider.value
  const includeSpam = watchSpam.value
  const syncHistory = includeHistory.value
  const allFolders = syncAllFolders.value
  const existing = new Set(props.accounts.filter(account => account.provider === selectedProvider).map(account => account.email))
  const seen = new Set<string>()
  const jobs = entries.map(({ line, email, credential }) => ({
    credential,
    result: reactive<ImportResult>({ line, email, state: 'pending' }),
  }))
  results.value = jobs.map(job => job.result)
  pasted.value = ''
  stopRequested.value = false
  running.value = true
  try {
    for (const job of jobs) {
      if (stopRequested.value) break
      const { result } = job
      const address = result.email.toLowerCase()
      if (existing.has(address) || seen.has(address)) {
        result.state = 'skipped'
        result.detail = existing.has(address) ? '这个邮箱账号已添加。' : '本批已有相同地址。'
        continue
      }
      seen.add(address)
      result.state = 'testing'
      try {
        await mailboxApi.add({ provider: selectedProvider, email: result.email, credential: job.credential,
          aliases: [], watchSpam: includeSpam, includeHistory: syncHistory, syncAllFolders: allFolders })
        result.state = 'added'
      } catch (cause) {
        if (cause instanceof ApiError && cause.code === 'MAIL_ACCOUNT_DUPLICATE') {
          result.state = 'skipped'
          result.detail = cause.message
        } else if (cause instanceof ApiError && cause.status < 500) {
          result.state = 'failed'
          result.detail = cause.message
          if (cause.status === 401) stopRequested.value = true
        } else {
          result.state = 'unknown'
          result.detail = '未收到服务器确认，请先核对账号列表。'
          stopRequested.value = true
        }
      } finally {
        job.credential = ''
      }
    }
  } finally {
    for (const job of jobs) job.credential = ''
    running.value = false
    if (mounted) emit('finished')
  }
}

function returnToForm(retry: boolean) {
  pasted.value = retry ? [...new Set(remaining.value.map(result => result.email.toLowerCase()))].map(email => `${email},`).join('\n') : ''
  results.value = []
  error.value = ''
}

onBeforeUnmount(() => {
  mounted = false
  stopRequested.value = true
})
</script>

<template>
  <AppDialog label="批量导入邮箱账号" :width="600">
    <form class="mail-account-form" @submit.prevent="start">
      <header class="mail-account-header">
        <span class="mail-account-icon"><ListPlus :size="20" aria-hidden="true" /></span>
        <h2>批量导入邮箱账号</h2>
      </header>
      <div v-if="!results.length" class="mail-account-fields">
        <div class="mail-account-field">
          <label for="mail-batch-provider">邮箱服务商</label>
          <ASelect id="mail-batch-provider" v-model:value="provider" :options="providerOptions" />
        </div>
        <div class="mail-account-field">
          <label for="mail-batch-input">邮箱账号与{{ providers[provider].credential }}</label>
          <p id="mail-batch-hint" class="mail-batch-hint">每行一个，邮箱与凭据用逗号或 Tab 分隔。可直接粘贴表格的两列，每批最多 {{ maxAccounts }} 个。</p>
          <ATextarea id="mail-batch-input" v-model:value="pasted" :rows="6" aria-describedby="mail-batch-hint"
            autocomplete="off" autocapitalize="off" :spellcheck="false" placeholder="name@example.com,专用凭据" />
        </div>
        <div class="mail-account-options">
          <ACheckbox v-model:checked="syncAllFolders">同步全部文件夹</ACheckbox>
          <ACheckbox v-if="!syncAllFolders" v-model:checked="watchSpam">同时监听垃圾邮件</ACheckbox>
          <ACheckbox v-model:checked="includeHistory">同步已有邮件</ACheckbox>
        </div>
        <p class="mail-batch-hint">已有邮件会从所选文件夹分批同步，导入账号后可在收件记录中查看。</p>
      </div>
      <div v-else class="mail-account-fields">
        <p class="mail-batch-summary" role="status">
          已添加 {{ added }} · 跳过 {{ skipped }} · 失败 {{ failed }} · 待确认 {{ unknown }} · 未完成 {{ pending }}
        </p>
        <ol class="mail-batch-results" aria-label="导入结果">
          <li v-for="result in results" :key="result.line">
            <div>
              <strong>{{ result.email }}</strong>
              <p v-if="result.detail" class="mail-batch-hint">{{ result.detail }}</p>
            </div>
            <ATag :color="states[result.state].color">{{ states[result.state].label }}</ATag>
          </li>
        </ol>
      </div>
      <footer class="mail-account-footer">
        <AAlert v-if="error" class="mail-account-error" :message="error" type="error" show-icon />
        <div v-if="!results.length" class="mail-account-actions">
          <AButton @click="emit('close')">取消</AButton>
          <AButton html-type="submit" type="primary" :disabled="!pasted.trim()">开始导入</AButton>
        </div>
        <div v-else class="mail-account-actions">
          <AButton v-if="running" :disabled="stopRequested" @click="stopRequested = true">
            {{ stopRequested ? '正在结束当前项…' : '完成当前项后停止' }}
          </AButton>
          <template v-else>
            <AButton @click="emit('close')">关闭</AButton>
            <AButton type="primary" @click="returnToForm(remaining.length > 0)">
              {{ remaining.length ? '修改未导入项' : '继续导入' }}
            </AButton>
          </template>
        </div>
      </footer>
    </form>
  </AppDialog>
</template>

<style scoped src="./mailbox-account-dialog.css"></style>
<style scoped>
.mail-batch-hint { margin: 0; color: var(--color-text-muted); font-size: 13px; }
.mail-batch-summary { margin: 0; font-variant-numeric: tabular-nums; }
.mail-batch-results { display: grid; gap: 8px; margin: 0; padding: 0; list-style: none; }
.mail-batch-results li {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 10px;
  padding: 10px 12px;
  border: 1px solid var(--color-border);
  border-radius: 8px;
  overflow-wrap: anywhere;
}
.mail-batch-results li > div { min-width: 0; }
.mail-batch-results strong { font-weight: 600; }
.mail-batch-results .ant-tag { flex-shrink: 0; margin-inline-end: 0; }
</style>
