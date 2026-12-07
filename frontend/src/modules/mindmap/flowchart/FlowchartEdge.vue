<script setup lang="ts">
import { BaseEdge, EdgeLabelRenderer } from '@xyflow/vue'
import { computed, shallowRef } from 'vue'
import { routeArrow } from './routing'
import { clampFlowCoordinate, type FlowPort, type FlowRoute } from './types'

defineOptions({ inheritAttrs: false })
const props = defineProps<{
  id: string
  sourceX: number
  sourceY: number
  targetX: number
  targetY: number
  sourcePosition?: FlowPort
  targetPosition?: FlowPort
  markerEnd?: string
  selected?: boolean
  data?: { label: string; route?: FlowRoute }
  locked: boolean
}>()
const emit = defineEmits<{ routeChange: [id: string, route: FlowRoute] }>()
const preview = shallowRef<FlowRoute>()
let drag: { pointerId: number; route: FlowRoute; origin: number; inverse: DOMMatrix } | undefined
const drawing = computed(() => routeArrow(
  { x: props.sourceX, y: props.sourceY }, props.sourcePosition ?? 'bottom',
  { x: props.targetX, y: props.targetY }, props.targetPosition ?? 'top',
  preview.value ?? props.data?.route, props.selected ? 18 : 8,
))

function startDrag(event: PointerEvent) {
  if (props.locked || drag || event.button !== 0 || !(event.currentTarget instanceof SVGElement)) return
  const matrix = event.currentTarget instanceof SVGGraphicsElement ? event.currentTarget.getScreenCTM() : null
  if (!matrix) return
  const inverse = matrix.inverse()
  const route = drawing.value.route
  const origin = new DOMPoint(event.clientX, event.clientY).matrixTransform(inverse)[route.axis]
  drag = { route, origin, inverse, pointerId: event.pointerId }
  event.currentTarget.setPointerCapture(event.pointerId)
  event.preventDefault()
}

function moveDrag(event: PointerEvent) {
  if (!drag || drag.pointerId !== event.pointerId || props.locked) return
  const { route, inverse, origin } = drag
  const coordinate = new DOMPoint(event.clientX, event.clientY).matrixTransform(inverse)[route.axis]
  preview.value = { axis: route.axis, coordinate: clampFlowCoordinate(route.coordinate + coordinate - origin) }
}

function cancelDrag(event: PointerEvent) {
  if (drag?.pointerId !== event.pointerId) return
  drag = undefined
  preview.value = undefined
}

function endDrag(event: PointerEvent) {
  if (!drag || drag.pointerId !== event.pointerId) return
  moveDrag(event)
  const before = drag.route.coordinate
  const candidate = preview.value
  cancelDrag(event)
  if (!props.locked && candidate && candidate.coordinate !== before) emit('routeChange', props.id, candidate)
}

function nudge(event: KeyboardEvent) {
  const { axis, coordinate } = drawing.value.route
  const previous = axis === 'x' ? 'ArrowLeft' : 'ArrowUp'
  const next = axis === 'x' ? 'ArrowRight' : 'ArrowDown'
  if (props.locked || (event.key !== previous && event.key !== next)) return
  event.preventDefault()
  event.stopPropagation()
  emit('routeChange', props.id, { axis, coordinate: clampFlowCoordinate(coordinate + (event.key === next ? 8 : -8)) })
}
</script>

<template>
  <BaseEdge :id="id" :path="drawing.path" :marker-end="markerEnd" :interaction-width="20"
    :style="{ stroke: selected ? 'var(--color-primary)' : '#64748b', strokeWidth: selected ? 2.5 : 1.8 }" />
  <EdgeLabelRenderer v-if="data?.label">
    <div class="flow-edge-label" :class="{ 'flow-edge-label-selected': selected }"
      :style="{ transform: `translate(-50%, -50%) translate(${drawing.center.x}px, ${drawing.center.y - 14}px)` }"
      :title="data.label">{{ data.label }}</div>
  </EdgeLabelRenderer>
  <g v-if="selected && !locked" class="nodrag nopan flow-route-control"
    :class="drawing.route.axis === 'x' ? 'move-x' : 'move-y'"
    @pointerdown.stop="startDrag" @pointermove.stop="moveDrag" @pointerup.stop="endDrag"
    @pointercancel.stop="cancelDrag" @lostpointercapture="cancelDrag" @click.stop>
    <path :d="drawing.middle" class="flow-route-segment" :data-route-axis="drawing.route.axis" />
    <circle :cx="drawing.center.x" :cy="drawing.center.y" r="7" tabindex="0" role="button"
      aria-label="拖动箭头中段，或用方向键移动" class="flow-route-grip" @keydown="nudge" />
  </g>
</template>

<style scoped>
.flow-route-control{touch-action:none}
.move-x{cursor:ew-resize}.move-y{cursor:ns-resize}
.flow-route-segment{fill:none;stroke:transparent;stroke-width:18;pointer-events:stroke}
.flow-route-grip{fill:var(--color-surface);stroke:var(--color-primary);stroke-width:2;pointer-events:all}
.flow-route-grip:focus-visible{stroke-width:4}
.flow-edge-label{position:absolute;max-width:190px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap;
  padding:2px 7px;border:1px solid var(--color-border);border-radius:6px;color:var(--color-text);
  background:var(--color-surface);font-size:12px;pointer-events:none}
.flow-edge-label-selected{border-color:var(--color-primary)}
</style>
