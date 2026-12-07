<script setup lang="ts">
import { Handle, Position } from '@xyflow/vue'
import { flowPorts, flowShapes, type FlowShape } from './types'

defineProps<{ data: { shape: FlowShape; label: string }; selected?: boolean }>()
const positions = { top: Position.Top, right: Position.Right, bottom: Position.Bottom, left: Position.Left }
const sides = { top: '上', right: '右', bottom: '下', left: '左' }
</script>

<template>
  <div class="flow-node" :class="[`flow-node-${data.shape}`, { 'flow-node-selected': selected }]">
    <svg v-if="data.shape === 'decision'" viewBox="0 0 152 76" preserveAspectRatio="none" aria-hidden="true">
      <path d="M76 1 151 38 76 75 1 38Z" />
    </svg>
    <span :title="data.label">{{ data.label || flowShapes[data.shape] }}</span>
    <Handle v-for="port in flowPorts" :id="port" :key="port" type="source" :position="positions[port]"
      :data-flow-port="port" :aria-label="`${sides[port]}连接点`" />
  </div>
</template>

<style scoped>
.flow-node{box-sizing:border-box;position:relative;width:152px;height:76px;display:grid;place-items:center;
  border:1px solid var(--color-border);border-radius:9px;background:var(--color-surface);color:var(--color-text);
  box-shadow:0 3px 8px rgb(20 33 58 / 8%);cursor:grab}
.flow-node:hover,.flow-node-selected{border-color:var(--color-primary)}
.flow-node-start,.flow-node-end{border-radius:38px}
.flow-node-start{background:#e1eee9;color:#214d3e;border-color:#abd0c1}
.flow-node-end{background:#ebedf4;color:#354365;border-color:#bdc8de}
.flow-node-decision{border:0;background:transparent;box-shadow:none}
.flow-node-decision svg{position:absolute;width:100%;height:100%;pointer-events:none;overflow:visible}
.flow-node-decision path{fill:#fbefda;stroke:#cfa46a;stroke-width:1.5;vector-effect:non-scaling-stroke}
.flow-node-decision.flow-node-selected path,.flow-node-decision:hover path{stroke:var(--color-primary);stroke-width:2}
.flow-node-selected:not(.flow-node-decision){outline:2px solid var(--color-primary);outline-offset:2px}
.flow-node span{position:relative;max-width:125px;min-width:0;text-align:center;font-size:13px;font-weight:600;
  line-height:1.35;overflow-wrap:anywhere;white-space:pre-wrap;display:-webkit-box;-webkit-box-orient:vertical;
  -webkit-line-clamp:3;overflow:hidden;pointer-events:none}
.flow-node-decision span{max-width:91px;-webkit-line-clamp:2;color:#593d1f}
.flow-node :deep(.vue-flow__handle){width:12px;height:12px;background:var(--color-surface);border:2px solid var(--color-primary)}
@media(pointer:coarse){.flow-node :deep(.vue-flow__handle){width:20px;height:20px}}
</style>
