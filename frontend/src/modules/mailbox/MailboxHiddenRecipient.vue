<script setup lang="ts">
defineProps<{ address: string }>()
</script>

<template>
  <span class="mail-hidden-recipient" :title="address">
    <span class="mail-hidden-label">匿名收件</span>
    <span class="mail-hidden-address">{{ address }}</span>
  </span>
</template>

<style scoped>
.mail-hidden-recipient {
  display: flex;
  justify-self: start;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 0 7px;
  max-width: 100%;
  min-width: 0;
  width: fit-content;
  padding: 3px 8px;
  border: 1px solid color-mix(in srgb, #815ce3 52%, var(--color-surface));
  border-radius: 7px;
  background: color-mix(in srgb, #815ce3 13%, var(--color-surface));
  color: var(--color-text);
  font-size: 12px;
  line-height: 1.4;
}
.mail-hidden-label { font-weight: 700; white-space: nowrap; }
.mail-hidden-address { min-width: 0; overflow-wrap: anywhere; }
</style>
