<script setup lang="ts">
import { ref } from 'vue'
import { Alert as AAlert, Button as AButton, Checkbox as ACheckbox, Input as AInput, InputPassword as AInputPassword, Select as ASelect, Textarea as ATextarea } from 'ant-design-vue'
import AppDialog from '../../shared/AppDialog.vue'
import { mailboxApi, mailboxError, providers, type MailboxAccount, type MailProvider } from './mailbox-api'

const props = defineProps<{ account?: MailboxAccount }>()
const emit = defineEmits<{ close: []; saved: [] }>()

const provider = ref<MailProvider>(props.account?.provider ?? 'alibaba')
const email = ref(props.account?.email ?? '')
const aliases = ref(props.account?.aliases.join('\n') ?? '')
const credential = ref('')
const watchSpam = ref(props.account?.watchSpam ?? true)
const providerOptions = (Object.keys(providers) as MailProvider[]).map(value => ({ value, label: providers[value].label }))
const saving = ref(false)
const error = ref('')

async function save() {
  if (saving.value) return
  error.value = ''
  const addresses = aliases.value.split(/[\n,，;；]+/u).map(value => value.trim()).filter(Boolean)
  if (!props.account && (!email.value.trim() || !credential.value.trim())) {
    error.value = '请填写邮箱地址和专用凭据。'
    return
  }
  if (addresses.length > 20) {
    error.value = '每个账号最多可填写 20 个收件别名。'
    return
  }
  saving.value = true
  try {
    if (props.account) {
      await mailboxApi.edit(props.account.id, { aliases: addresses, credential: credential.value || undefined, watchSpam: watchSpam.value })
    } else {
      await mailboxApi.add({ provider: provider.value, email: email.value.trim(), aliases: addresses, credential: credential.value, watchSpam: watchSpam.value })
    }
    credential.value = ''
    emit('saved')
  } catch (cause) {
    error.value = mailboxError(cause)
  } finally {
    saving.value = false
  }
}
</script>

<template>
  <AppDialog :label="account ? '编辑邮箱账号' : '添加邮箱账号'">
    <form class="mail-account-form" @submit.prevent="save">
      <h2>{{ account ? '编辑邮箱账号' : '添加邮箱账号' }}</h2>
      <label for="mail-provider">邮箱服务商</label>
      <ASelect id="mail-provider" v-model:value="provider" :options="providerOptions" :disabled="!!account || saving" />
      <label for="mail-address">邮箱地址</label>
      <AInput id="mail-address" v-model:value="email" :disabled="!!account || saving" :maxlength="254"
        type="email" inputmode="email" placeholder="输入用于登录邮箱的地址" />
      <label for="mail-credential">{{ providers[provider].credential }}</label>
      <AInputPassword id="mail-credential" v-model:value="credential" :disabled="saving" :maxlength="1024"
        autocomplete="new-password" :placeholder="account ? '留空则继续使用已保存的凭据' : '输入服务商提供的专用凭据'" />
      <label for="mail-aliases">收件别名 <span>可选</span></label>
      <ATextarea id="mail-aliases" v-model:value="aliases" :disabled="saving" :rows="3" :maxlength="5100"
        placeholder="每行一个地址，登录邮箱会自动加入" />
      <ACheckbox v-model:checked="watchSpam" :disabled="saving">同时监听垃圾邮件</ACheckbox>
      <AAlert v-if="error" :message="error" type="error" show-icon />
      <footer>
        <AButton :disabled="saving" @click="emit('close')">取消</AButton>
        <AButton html-type="submit" type="primary" :loading="saving">{{ account ? '保存' : '测试并添加' }}</AButton>
      </footer>
    </form>
  </AppDialog>
</template>

<style scoped>
.mail-account-form { display: grid; gap: 8px; }
.mail-account-form h2 { margin: 0 0 7px; }
.mail-account-form label { font-weight: 600; margin-top: 5px; }
.mail-account-form label span { margin-left: 5px; color: var(--app-muted, #676767); font-size: .88em; font-weight: 400; }
.mail-account-form footer { display: flex; justify-content: flex-end; gap: 8px; margin-top: 12px; }
</style>
