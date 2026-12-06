<script setup lang="ts">
import alibaba from '../../assets/mail-providers/alibaba.png'
import gmail from '../../assets/mail-providers/gmail.png'
import qq from '../../assets/mail-providers/qq.png'
import icloud from '../../assets/mail-providers/icloud.png'
import type { MailProvider } from './mailbox-api'

withDefaults(defineProps<{ provider: MailProvider; size?: number }>(), { size: 27 })
const icons = { alibaba, gmail, qq, icloud } satisfies Record<MailProvider, string>
</script>

<template>
  <img class="mail-provider-icon" :data-provider="provider" :src="icons[provider]" alt="" :width="size" :height="size" />
</template>

<style scoped>
.mail-provider-icon { flex: none; border-radius: 6px; object-fit: contain; box-shadow: 0 0 0 1px rgb(27 45 80 / 8%); }
</style>
