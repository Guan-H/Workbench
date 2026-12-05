<script setup lang="ts">
import { ref } from 'vue'
import { Alert as AAlert, Button as AButton, Checkbox as ACheckbox, Input as AInput, InputPassword as AInputPassword, Select as ASelect, Textarea as ATextarea } from 'ant-design-vue'
import { Mail } from 'lucide-vue-next'
import AppDialog from '../../shared/AppDialog.vue'
import { mailboxApi, mailboxError, providers, type MailboxAccount, type MailProvider } from './mailbox-api'

const props = defineProps<{ account?: MailboxAccount }>()
const emit = defineEmits<{ close: []; saved: [] }>()

const provider = ref<MailProvider>(props.account?.provider ?? 'alibaba')
const email = ref(props.account?.email ?? '')
const aliases = ref(props.account?.aliases.join('\n') ?? '')
const credential = ref('')
const watchSpam = ref(props.account?.watchSpam ?? true)
const includeHistory = ref(true)
const syncAllFolders = ref(props.account ? props.account.syncAllFolders : true)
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
      await mailboxApi.edit(props.account.id, { aliases: addresses, credential: credential.value || undefined,
        watchSpam: watchSpam.value, syncAllFolders: syncAllFolders.value })
    } else {
      await mailboxApi.add({ provider: provider.value, email: email.value.trim(), aliases: addresses, credential: credential.value,
        watchSpam: watchSpam.value, includeHistory: includeHistory.value, syncAllFolders: syncAllFolders.value })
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
  <AppDialog :label="account ? '编辑邮箱账号' : '添加邮箱账号'" :width="540">
    <form class="mail-account-form" @submit.prevent="save">
      <header class="mail-account-header">
        <span class="mail-account-icon"><Mail :size="20" aria-hidden="true" /></span>
        <h2>{{ account ? '编辑邮箱账号' : '添加邮箱账号' }}</h2>
      </header>
      <div class="mail-account-fields">
        <div class="mail-account-identity">
          <div class="mail-account-field">
            <label for="mail-provider">邮箱服务商</label>
            <ASelect id="mail-provider" v-model:value="provider" :options="providerOptions" :disabled="!!account || saving" />
          </div>
          <div class="mail-account-field">
            <label for="mail-address">邮箱地址</label>
            <AInput id="mail-address" v-model:value="email" :disabled="!!account || saving" :maxlength="254"
              type="email" inputmode="email" placeholder="输入用于登录邮箱的地址" />
          </div>
        </div>
        <div class="mail-account-field">
          <label for="mail-credential">{{ providers[provider].credential }}</label>
          <AInputPassword id="mail-credential" v-model:value="credential" :disabled="saving" :maxlength="1024"
            autocomplete="new-password" :placeholder="account ? '留空则继续使用已保存的凭据' : '输入服务商提供的专用凭据'" />
        </div>
        <div class="mail-account-field">
          <label for="mail-aliases">收件别名 <span>可选</span></label>
          <ATextarea id="mail-aliases" v-model:value="aliases" :disabled="saving" :rows="3" :maxlength="5100"
            placeholder="每行一个地址，登录邮箱会自动加入" />
        </div>
        <div class="mail-account-options">
          <ACheckbox v-model:checked="syncAllFolders" :disabled="saving">同步全部文件夹</ACheckbox>
          <ACheckbox v-if="!syncAllFolders" v-model:checked="watchSpam" :disabled="saving">同时监听垃圾邮件</ACheckbox>
          <ACheckbox v-if="!account" v-model:checked="includeHistory" :disabled="saving">同步已有邮件</ACheckbox>
        </div>
      </div>
      <footer class="mail-account-footer">
        <AAlert v-if="error" class="mail-account-error" :message="error" type="error" show-icon />
        <div class="mail-account-actions">
          <AButton :disabled="saving" @click="emit('close')">取消</AButton>
          <AButton html-type="submit" type="primary" :loading="saving">{{ account ? '保存' : '测试并添加' }}</AButton>
        </div>
      </footer>
    </form>
  </AppDialog>
</template>

<style scoped src="./mailbox-account-dialog.css"></style>
