<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { Alert as AAlert, Button as AButton, Input as AInput, InputNumber as AInputNumber, InputPassword as AInputPassword, Select as ASelect, Tag as ATag } from 'ant-design-vue'
import { MailPlus } from 'lucide-vue-next'
import AppDialog from '../../shared/AppDialog.vue'
import AppPagination from '../../shared/AppPagination.vue'
import { mailboxApi, mailboxError, type HiddenMailAddress, type HiddenMailStatus, type MailboxAccount } from './mailbox-api'

const props = defineProps<{ accounts: MailboxAccount[] }>()
const emit = defineEmits<{ close: []; filter: [HiddenMailAddress] }>()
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
const pages = computed(() => Math.max(1, Math.ceil((status.value?.total ?? 0) / 15)))
const accountOptions = computed(() => props.accounts.map(account => ({ label: account.email, value: account.id })))
const connectedEmail = computed(() => props.accounts.find(account => account.id === status.value?.mailboxId)?.email)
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
let active = true
let interval: ReturnType<typeof setInterval> | undefined
let request: AbortController | undefined

async function refresh(requestedPage = page.value) {
  request?.abort()
  const current = new AbortController()
  request = current
  try {
    const value = await mailboxApi.hiddenStatus(requestedPage, current.signal)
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
  const quantity = count.value
  if (quantity == null || !Number.isInteger(quantity) || quantity < 1 || quantity > 20 || !label.value.trim()) return
  void submit(() => mailboxApi.generateHidden({ label: label.value.trim(), count: quantity }))
}

async function copy(address: string) {
  try {
    await navigator.clipboard.writeText(address)
    notice.value = '地址已复制'
  } catch {
    error.value = '无法写入剪贴板，请手动复制地址。'
  }
}

onMounted(() => {
  void refresh()
  interval = setInterval(() => { if (pending.value && !request && !saving.value) void refresh() }, 2500)
})
onBeforeUnmount(() => {
  active = false
  request?.abort()
  clearInterval(interval)
  cookie.value = ''
})
</script>

<template>
  <AppDialog label="iCloud 隐藏邮件地址" :width="650">
    <section class="mail-account-form">
      <header class="mail-account-header">
        <span class="mail-account-icon"><MailPlus :size="20" aria-hidden="true" /></span>
        <h2>iCloud 隐藏邮件地址</h2>
      </header>
      <div class="mail-account-fields">
        <AAlert v-if="status && !status.available" type="info" message="当前工作台尚未启用 iCloud 地址生成。" show-icon />
        <template v-if="status?.available">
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
              <AButton html-type="submit" type="primary" :loading="saving" :disabled="!mailboxId || !region || !cookie.trim()">验证并连接</AButton>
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
                  <AInputNumber id="hme-count" v-model:value="count" :min="1" :max="20" :precision="0" :disabled="saving" />
                </div>
              </div>
              <div class="mail-account-actions">
                <AButton html-type="submit" type="primary" :loading="saving" :disabled="!label.trim() || count == null">批量生成</AButton>
              </div>
            </form>
          </template>
          <div v-if="job" class="hme-status" role="status">
            <div><ATag :color="job.state === 'complete' ? 'success' : job.state === 'failed' ? 'error' : 'processing'">{{ stateNames[job.state] }}</ATag>
              <strong>{{ job.completedCount }} / {{ job.requestedCount }}</strong>
            </div>
            <p v-if="job.error === 'rate_limited'" class="hme-hint">Apple 暂时限制创建。预计 {{ new Date(job.nextAttemptAt).toLocaleString('zh-CN') }} 后继续。</p>
            <p v-else-if="job.state === 'waiting'" class="hme-hint">暂时无法完成，后台稍后会重试。</p>
            <p v-else-if="job.state === 'failed'" class="hme-hint">已生成的地址仍可使用。可重试剩余部分。</p>
            <AButton v-if="job.state === 'failed' && connectedEmail && !status.needsAuth" size="small" :loading="saving"
              @click="submit(mailboxApi.retryHidden)">重试剩余任务</AButton>
          </div>
          <ul v-if="status.total" class="hme-addresses" aria-label="已创建的地址">
            <li v-for="item in status.addresses" :key="item.address">
              <span>{{ item.address }}</span>
              <div>
                <AButton size="small" @click="copy(item.address)">复制</AButton>
                <AButton v-if="accounts.some(account => account.id === item.mailboxId)" size="small"
                  @click="emit('filter', item)">查看来信</AButton>
              </div>
            </li>
          </ul>
          <AppPagination v-if="pages > 1" :page="page" :pages="pages" @update:page="refresh" />
        </template>
        <p v-if="notice" class="hme-hint" role="status">{{ notice }}</p>
        <AAlert v-if="error" type="error" :message="error" show-icon />
      </div>
      <footer class="mail-account-footer">
        <div class="mail-account-actions"><AButton @click="emit('close')">关闭</AButton></div>
      </footer>
    </section>
  </AppDialog>
</template>

<style scoped src="./mailbox-account-dialog.css"></style>
<style scoped>
.hme-form, .hme-status { display: grid; gap: 10px; }
.hme-connection, .hme-addresses li { display: flex; flex-wrap: wrap; align-items: center; justify-content: space-between; gap: 8px; }
.hme-connection strong, .hme-addresses span { overflow-wrap: anywhere; }
.hme-generate-fields { display: grid; grid-template-columns: minmax(0, 1fr) 100px; gap: 12px; }
.hme-hint { margin: 0; color: var(--color-text-muted); font-size: 13px; }
.hme-status { border: 1px solid var(--color-border); border-radius: 8px; padding: 10px; }
.hme-status .ant-btn { justify-self: start; }
.hme-addresses { list-style: none; padding: 0; margin: 0; display: grid; gap: 6px; }
.hme-addresses li { padding: 6px 0; border-bottom: 1px solid var(--color-border); }
.hme-addresses li div { display: flex; gap: 6px; }
</style>
