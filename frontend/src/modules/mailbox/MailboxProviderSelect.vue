<script setup lang="ts">
import { Select as ASelect } from 'ant-design-vue'
import MailboxProviderIcon from './MailboxProviderIcon.vue'
import { providers, type MailProvider } from './mailbox-api'

const value = defineModel<MailProvider>('value', { required: true })
const options = (Object.keys(providers) as MailProvider[]).map(provider => ({ value: provider, label: providers[provider].label }))
</script>

<template>
  <ASelect v-model:value="value" class="mail-provider-select" :options="options" :virtual="false">
    <template #option="{ value: provider, label }">
      <span class="mail-provider-option"><MailboxProviderIcon :provider="provider" :size="18" />{{ label }}</span>
    </template>
    <template #optionLabel>
      <span class="mail-provider-option"><MailboxProviderIcon :provider="value" :size="18" />{{ providers[value].label }}</span>
    </template>
  </ASelect>
</template>

<style scoped>
.mail-provider-option { display: inline-flex; align-items: center; gap: 7px; min-width: 0; vertical-align: middle; }
</style>
