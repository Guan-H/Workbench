<script setup lang="ts">
import { Button as AButton, Input as AInput } from 'ant-design-vue'
import { ArrowDownRight, Circle, Diamond, Maximize, Minus, Plus, Redo2, Square, Trash2, Undo2, X } from 'lucide-vue-next'
import { computed, nextTick, ref, shallowRef, watch } from 'vue'
import { Background, ConnectionLineType, ConnectionMode, MarkerType, VueFlow, setupVueFlow,
  type Connection, type Edge, type EdgeReconnectEvent, type FitViewOptions, type Node, type NodeDragEvent } from '@xyflow/vue'
import '@xyflow/vue/style.css'
import { mapId } from '../types'
import FlowchartNodeView from './FlowchartNode.vue'
import FlowchartArrow from './FlowchartEdge.vue'
import {
  clampFlowCoordinate, flowCoordinateLimit, flowEdgeLimit, flowNodeLimit, flowNodeSize, flowShapes, isFlowPort,
  parseFlowchart, type FlowchartDocument, type FlowchartEdge, type FlowchartNode, type FlowRoute, type FlowShape,
} from './types'

type FlowNodeData = { shape: FlowShape; label: string }
type FlowEdgeData = { label: string; route?: FlowRoute }
type CanvasNode = Node<FlowNodeData, 'flow-node'>
type CanvasEdge = Edge<FlowEdgeData, 'flow-arrow'>
type Selection = { kind: 'node' | 'edge'; id: string }
const props = defineProps<{ document: FlowchartDocument; disabled: boolean }>()
const emit = defineEmits<{ change: [document: FlowchartDocument]; error: [message: string] }>()
const stage = ref<HTMLElement>()
const editor = ref<{ focus: () => void }>()
const current = shallowRef(props.document)
const selection = shallowRef<Selection>()
const past = shallowRef<FlowchartDocument[]>([])
const future = shallowRef<FlowchartDocument[]>([])
const inspector = ref(false)
const labelInput = ref('')
const nodeExtent: [[number, number], [number, number]] = [
  [-flowCoordinateLimit, -flowCoordinateLimit], [flowCoordinateLimit, flowCoordinateLimit],
]
const fitOptions = { padding: '24px', maxZoom: 1 } satisfies FitViewOptions
const shapeIcons = { start: Circle, step: Square, decision: Diamond, end: Circle }
const canvas = setupVueFlow<CanvasNode, CanvasEdge>()
const canvasNodes = shallowRef<CanvasNode[]>([])
const selectedNode = computed(() => selection.value?.kind === 'node'
  ? current.value.nodes.find(node => node.id === selection.value?.id) : undefined)
const selectedEdge = computed(() => selection.value?.kind === 'edge'
  ? current.value.edges.find(edge => edge.id === selection.value?.id) : undefined)
const selected = computed(() => selectedNode.value ?? selectedEdge.value)

const edges = computed<CanvasEdge[]>(() => current.value.edges.map(edge => ({
  id: edge.id, type: 'flow-arrow', source: edge.source, target: edge.target,
  sourceHandle: edge.sourcePort, targetHandle: edge.targetPort,
  selected: selectedEdge.value?.id === edge.id,
  reconnectable: !props.disabled && selectedEdge.value?.id === edge.id,
  label: edge.label,
  ariaLabel: edge.label || '流程箭头',
  data: { label: edge.label, route: edge.route },
  markerEnd: { type: MarkerType.ArrowClosed, width: 15, height: 15, color: selectedEdge.value?.id === edge.id ? '#3e6792' : '#64748b' },
})))

function rebuildNodes() {
  canvasNodes.value = current.value.nodes.map(node => ({
    id: node.id, type: 'flow-node', position: { x: node.x, y: node.y },
    data: { shape: node.shape, label: node.label }, ariaLabel: node.label || flowShapes[node.shape],
    selected: selectedNode.value?.id === node.id,
  }))
}

watch(() => props.document, (value) => {
  if (value === current.value || JSON.stringify(value) === JSON.stringify(current.value)) return
  current.value = value
  past.value = []
  future.value = []
  select()
  rebuildNodes()
})
rebuildNodes()

function publish(value: FlowchartDocument) {
  current.value = value
  if (!selected.value) {
    selection.value = undefined
    inspector.value = false
  }
  rebuildNodes()
  emit('change', value)
}

function commit(value: FlowchartDocument) {
  if (props.disabled) return
  const content = parseFlowchart(value)
  if (JSON.stringify(current.value) === JSON.stringify(content)) return
  past.value = [...past.value.slice(-59), current.value]
  future.value = []
  publish(content)
}

function travel(direction: 'undo' | 'redo') {
  const from = direction === 'undo' ? past : future
  const to = direction === 'undo' ? future : past
  const value = from.value.at(-1)
  if (props.disabled || !value) return
  from.value = from.value.slice(0, -1)
  to.value = [...to.value, current.value]
  inspector.value = false
  publish(value)
}

function select(value?: Selection) {
  if (selection.value?.id === value?.id && selection.value?.kind === value?.kind) return
  inspector.value = false
  selection.value = value
  canvasNodes.value = canvasNodes.value.map(node => {
    const active = value?.kind === 'node' && value.id === node.id
    return active === node.selected ? node : { ...node, selected: active }
  })
}

function addNode(shape: FlowShape) {
  const { nodes } = current.value
  if (nodes.length >= flowNodeLimit) return emit('error', `流程图最多 ${flowNodeLimit} 个节点。`)
  const frame = stage.value?.getBoundingClientRect()
  if (!frame) return
  const point = canvas.screenToFlowPosition({ x: frame.left + frame.width / 2, y: frame.top + frame.height / 2 })
  let x = clampFlowCoordinate(point.x - flowNodeSize.width / 2)
  let y = clampFlowCoordinate(point.y - flowNodeSize.height / 2)
  // Leave each inserted node independently draggable even after repeated clicks on the palette.
  for (let offset = 1; nodes.some(node => Math.abs(node.x - x) < 32 && Math.abs(node.y - y) < 32) && offset <= nodes.length; offset++) {
    const distance = offset * 38 * (point.y > 0 ? -1 : 1)
    x = clampFlowCoordinate(point.x - flowNodeSize.width / 2 + distance)
    y = clampFlowCoordinate(point.y - flowNodeSize.height / 2 + distance)
  }
  const id = mapId()
  commit({ ...current.value, nodes: [...nodes, { id, shape, label: flowShapes[shape], x, y }] })
  select({ kind: 'node', id })
}

function moved({ node }: NodeDragEvent<CanvasNode>) {
  const { x, y } = node.position
  select({ kind: 'node', id: node.id })
  updateNode(node.id, { x: clampFlowCoordinate(x), y: clampFlowCoordinate(y) })
}

function updateNode(id: string, values: Partial<FlowchartNode>) {
  commit({ ...current.value, nodes: current.value.nodes.map(node => node.id === id ? { ...node, ...values } : node) })
}

function updateEdge(id: string, values: Partial<FlowchartEdge>) {
  commit({ ...current.value, edges: current.value.edges.map(edge => edge.id === id ? { ...edge, ...values } : edge) })
}

function endpoints(connection: Connection) {
  const { source, sourceHandle, target, targetHandle } = connection
  if (!source || !target || source === target || !isFlowPort(sourceHandle) || !isFlowPort(targetHandle)) return
  return { source, sourcePort: sourceHandle, target, targetPort: targetHandle }
}

function connect(connection: Connection) {
  const links = endpoints(connection)
  if (!links || props.disabled) return
  if (current.value.edges.length >= flowEdgeLimit) return emit('error', `流程图最多 ${flowEdgeLimit} 条箭头。`)
  const id = mapId()
  commit({ ...current.value, edges: [...current.value.edges, { id, label: '', ...links }] })
  select({ kind: 'edge', id })
}

function reconnect({ edge, connection }: EdgeReconnectEvent<CanvasEdge>) {
  const links = endpoints(connection)
  if (links) updateEdge(edge.id, links)
}

function routeChanged(id: string, route: FlowRoute) {
  updateEdge(id, { route })
}

function resetRoute() {
  const edge = selectedEdge.value
  if (!edge?.route) return
  const { route, ...automatic } = edge
  commit({ ...current.value, edges: current.value.edges.map(item => item.id === edge.id ? automatic : item) })
}

function editLabel() {
  if (!selected.value || props.disabled) return
  labelInput.value = selected.value.label
  inspector.value = true
  void nextTick(() => editor.value?.focus())
}

function saveLabel() {
  if (!inspector.value) return
  if (selectedNode.value) updateNode(selectedNode.value.id, { label: labelInput.value })
  else if (selectedEdge.value) updateEdge(selectedEdge.value.id, { label: labelInput.value })
}

function deleteSelection() {
  if (!selection.value || props.disabled) return
  const { id, kind } = selection.value
  const nodes = kind === 'node' ? current.value.nodes.filter(node => node.id !== id) : current.value.nodes
  const edges = kind === 'node' ? current.value.edges.filter(edge => edge.source !== id && edge.target !== id)
    : current.value.edges.filter(edge => edge.id !== id)
  commit({ ...current.value, nodes, edges })
}

function shortcuts(event: KeyboardEvent) {
  if (event.target instanceof HTMLElement && event.target.closest('input, textarea, [contenteditable]')) return
  if ((event.ctrlKey || event.metaKey) && ['z', 'y'].includes(event.key.toLowerCase())) {
    event.preventDefault()
    event.stopPropagation()
    travel(event.shiftKey || event.key.toLowerCase() === 'y' ? 'redo' : 'undo')
  } else if (event.key === 'Delete' && selection.value) {
    event.preventDefault()
    deleteSelection()
  }
}
</script>

<template>
  <section class="flowchart-editor" aria-label="流程图画布" @keydown="shortcuts">
    <div class="flowchart-toolbar">
      <div class="flowchart-toolgroup" aria-label="添加节点工具">
        <AButton v-for="(name, shape) in flowShapes" :key="shape" size="small" :disabled="disabled"
          :aria-label="`添加${name}节点`" @click="addNode(shape)">
          <component :is="shapeIcons[shape]" :size="14" aria-hidden="true" />{{ name }}
        </AButton>
      </div>
      <div class="flowchart-toolgroup" aria-label="编辑与历史">
        <AButton title="撤销" aria-label="撤销" :disabled="disabled || !past.length" size="small" @click="travel('undo')"><Undo2 :size="15" /></AButton>
        <AButton title="重做" aria-label="重做" :disabled="disabled || !future.length" size="small" @click="travel('redo')"><Redo2 :size="15" /></AButton>
        <AButton :disabled="disabled || !selected" size="small" @click="editLabel">编辑文字</AButton>
        <AButton title="删除选中项" aria-label="删除选中项" :disabled="disabled || !selected" size="small" @click="deleteSelection"><Trash2 :size="15" /></AButton>
      </div>
    </div>
    <div ref="stage" class="flowchart-stage">
      <VueFlow v-model:nodes="canvasNodes" :edges="edges" :node-extent="nodeExtent" :delete-key-code="null"
        :connection-mode="ConnectionMode.Loose" :connection-line-type="ConnectionLineType.SmoothStep"
        :nodes-connectable="!disabled" :nodes-draggable="!disabled" :edges-reconnectable="!disabled"
        :connect-on-click="true" :reconnect-radius="10" :min-zoom="0.25" :max-zoom="2"
        :fit-view="document.nodes.length > 0" :fit-view-options="fitOptions"
        @node-click="select({ kind: 'node', id: $event.node.id })"
        @node-double-click="select({ kind: 'node', id: $event.node.id }); editLabel()"
        @edge-click="select({ kind: 'edge', id: $event.edge.id })"
        @edge-double-click="select({ kind: 'edge', id: $event.edge.id }); editLabel()"
        @pane-click="select()" @node-drag-stop="moved" @connect="connect" @reconnect="reconnect">
        <Background :gap="20" :size="1" pattern-color="#9eabbc" />
        <template #node-flow-node="node"><FlowchartNodeView :data="node.data!" :selected="node.selected" /></template>
        <template #edge-flow-arrow="edge"><FlowchartArrow v-bind="edge" :locked="disabled" @route-change="routeChanged" /></template>
      </VueFlow>
      <p v-if="!current.nodes.length" class="flowchart-blank">从工具栏添加节点，然后拖动连接点画出箭头。</p>
      <p v-else-if="selectedEdge" class="flowchart-edge-help">
        <ArrowDownRight :size="15" aria-hidden="true" /> 拖动两端改接，拖动中段调整走线
      </p>
      <form v-if="inspector && selected" class="flowchart-inspector" @submit.prevent="saveLabel(); inspector = false">
        <header><strong>{{ selectedEdge ? '箭头文字' : '节点文字' }}</strong><AButton type="text" size="small" aria-label="关闭属性" @click="saveLabel(); inspector = false"><X :size="16" /></AButton></header>
        <AInput ref="editor" v-model:value="labelInput" :aria-label="selectedEdge ? '箭头文字' : '节点文字'"
          :disabled="disabled" :maxlength="selectedEdge ? 120 : 300" @blur="saveLabel" />
        <div>
          <AButton v-if="selectedEdge?.route" size="small" :disabled="disabled" @click="resetRoute">恢复自动走线</AButton>
          <AButton html-type="submit" type="primary" size="small" :disabled="disabled">完成</AButton>
        </div>
      </form>
      <div class="flowchart-zoom">
        <AButton title="缩小" aria-label="缩小流程图" size="small" @click="canvas.zoomOut()"><Minus :size="16" /></AButton>
        <AButton title="适应画布" aria-label="适应流程图画布" size="small" :disabled="!current.nodes.length" @click="canvas.fitView(fitOptions)"><Maximize :size="15" /></AButton>
        <AButton title="放大" aria-label="放大流程图" size="small" @click="canvas.zoomIn()"><Plus :size="16" /></AButton>
      </div>
    </div>
  </section>
</template>

<style scoped>
.flowchart-editor{display:flex;flex:1;min-height:0;min-width:0;flex-direction:column}
.flowchart-toolbar{display:flex;flex-wrap:wrap;justify-content:space-between;gap:7px;padding:9px 12px;
  border-bottom:1px solid var(--color-border);background:var(--color-surface)}
.flowchart-toolgroup,.flowchart-zoom{display:flex;gap:5px;align-items:center;flex-wrap:wrap}
.flowchart-toolgroup :deep(.ant-btn),.flowchart-zoom :deep(.ant-btn){display:inline-flex;align-items:center;justify-content:center;gap:5px;min-height:30px}
.flowchart-stage{position:relative;flex:1;min-height:0;overflow:hidden;background:color-mix(in srgb,var(--color-surface) 92%,#aebcd1)}
.flowchart-stage :deep(.vue-flow__edgeupdater){r:6;fill:var(--color-surface);stroke:var(--color-primary);stroke-width:2}
.flowchart-stage :deep(.vue-flow__edgeupdater:hover){fill:var(--color-selection);stroke-width:3}
.flowchart-blank{position:absolute;left:50%;top:50%;width:min(230px,80%);transform:translate(-50%,-50%);
  margin:0;text-align:center;line-height:1.7;color:var(--color-text-muted);pointer-events:none}
.flowchart-edge-help{position:absolute;top:10px;left:12px;max-width:calc(100% - 24px);display:flex;gap:6px;align-items:center;
  padding:5px 8px;margin:0;border-radius:6px;background:var(--color-surface);color:var(--color-text-muted);font-size:12px;pointer-events:none}
.flowchart-inspector{position:absolute;z-index:7;top:42px;right:12px;width:min(250px,calc(100% - 24px));
  display:grid;gap:10px;padding:12px;border:1px solid var(--color-border);border-radius:10px;
  box-shadow:0 8px 25px rgb(30 41 59 / 12%);background:var(--color-surface)}
.flowchart-inspector header,.flowchart-inspector>div{display:flex;justify-content:space-between;align-items:center;gap:7px}
.flowchart-inspector>div{justify-content:flex-end}
.flowchart-zoom{position:absolute;bottom:12px;right:12px;padding:4px;border:1px solid var(--color-border);
  border-radius:8px;background:var(--color-surface)}
@media (pointer:coarse){.flowchart-toolgroup :deep(.ant-btn),.flowchart-zoom :deep(.ant-btn){min-height:42px;min-width:40px}}
</style>
