<script setup lang="ts">
import { nextTick, ref, useId } from 'vue'
import MindmapView from './MindmapView.vue'
import type { DiagramKind } from './types'

defineProps<{ username: string }>()
const kinds = { mindmap: '思维导图', flowchart: '流程图' } as const
const sheet = useId()
const active = ref<DiagramKind>('mindmap')
const busy = ref(false)
const view = ref<InstanceType<typeof MindmapView>>()

async function open(kind: DiagramKind, focus = false) {
  if (busy.value || kind === active.value) return
  busy.value = true
  try {
    if (view.value && !await view.value.prepareLeave()) return
    active.value = kind
    if (focus) {
      await nextTick()
      document.getElementById(sheet + '-' + kind)?.focus()
    }
  } finally { busy.value = false }
}

function tabKeys(event: KeyboardEvent) {
  if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return
  event.preventDefault()
  const kind = event.key === 'Home' ? 'mindmap' : event.key === 'End' ? 'flowchart'
    : active.value === 'mindmap' ? 'flowchart' : 'mindmap'
  void open(kind, true)
}

defineExpose({
  persistDraft: () => view.value?.persistDraft() ?? true,
  save: async () => { await view.value?.save() },
  prepareLeave: async () => await view.value?.prepareLeave() ?? true,
})
</script>

<template>
  <div class="diagram-workspace">
    <div class="diagram-tabs" role="tablist" aria-label="图表类型" :aria-busy="busy" @keydown="tabKeys">
      <button v-for="(name, kind) in kinds" :id="sheet + '-' + kind" :key="kind" type="button"
        role="tab" :aria-selected="active === kind" :aria-controls="sheet + '-panel'"
        :tabindex="active === kind ? 0 : -1" :aria-disabled="busy || undefined" @click="open(kind)">
        {{ name }}
      </button>
    </div>
    <div :id="sheet + '-panel'" class="diagram-panel" role="tabpanel" :aria-labelledby="sheet + '-' + active">
      <MindmapView :key="active" ref="view" :kind="active" :username="username" />
    </div>
  </div>
</template>

<style scoped>
.diagram-workspace,.diagram-panel{display:flex;flex-direction:column;flex:1;min-width:0;min-height:0;overflow:hidden}
.diagram-tabs{display:flex;gap:5px;padding:8px 20px;border-bottom:1px solid var(--color-border)}
.diagram-tabs button{padding:6px 16px;min-height:36px;border:1px solid transparent;border-radius:7px;
  background:transparent;color:var(--color-text-muted);cursor:pointer;font:inherit}
.diagram-tabs button[aria-selected=true]{color:var(--color-primary);background:var(--color-selection);border-color:var(--color-border);font-weight:600}
.diagram-tabs button:hover{color:var(--color-primary)}
.diagram-tabs button:focus-visible{outline:2px solid var(--color-primary);outline-offset:2px}
@media (pointer:coarse){.diagram-tabs button{min-height:44px}}
</style>
