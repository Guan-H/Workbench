export const flowShapes = {
  start: '开始', step: '步骤', decision: '判断', end: '结束',
} as const
export const flowPorts = ['top', 'right', 'bottom', 'left'] as const
export type FlowShape = keyof typeof flowShapes
export type FlowPort = typeof flowPorts[number]
export type FlowAxis = 'x' | 'y'
export interface FlowPoint { x: number; y: number }
export interface FlowRoute { axis: FlowAxis; coordinate: number }
export interface FlowchartNode extends FlowPoint { id: string; shape: FlowShape; label: string }
export interface FlowchartEdge {
  id: string
  source: string
  sourcePort: FlowPort
  target: string
  targetPort: FlowPort
  label: string
  route?: FlowRoute
}
export interface FlowchartDocument {
  format: 'workbench-flowchart'
  schemaVersion: 1
  nodes: FlowchartNode[]
  edges: FlowchartEdge[]
}
export const flowNodeLimit = 300
export const flowEdgeLimit = 600
export const flowCoordinateLimit = 20000
export const flowNodeSize = { width: 152, height: 76 } as const
const flowId = /^[A-Za-z0-9_-]{1,64}$/

export function clampFlowCoordinate(value: number) {
  return Math.max(-flowCoordinateLimit, Math.min(flowCoordinateLimit, Math.round(value)))
}

export function isFlowPort(value: unknown): value is FlowPort {
  return flowPorts.some(port => port === value)
}

export function blankFlowchart(): FlowchartDocument {
  return { format: 'workbench-flowchart', schemaVersion: 1, nodes: [], edges: [] }
}

function invalid(): never {
  throw new Error('请选择有效的 Workbench 流程图 JSON。请检查节点、箭头端点和走线位置。')
}

function fields(value: unknown, allowed: string[]) {
  if (!value || typeof value !== 'object' || Array.isArray(value)
      || Object.keys(value).some(key => !allowed.includes(key))) invalid()
  return value as Record<string, unknown>
}

function coordinate(value: unknown): value is number {
  return typeof value === 'number' && Number.isInteger(value) && Math.abs(value) <= flowCoordinateLimit
}

function id(value: unknown): value is string {
  return typeof value === 'string' && flowId.test(value)
}

export function parseFlowchart(value: unknown): FlowchartDocument {
  const root = fields(value, ['format', 'schemaVersion', 'nodes', 'edges'])
  if (root.format !== 'workbench-flowchart' || root.schemaVersion !== 1 || !Array.isArray(root.nodes)
      || root.nodes.length > flowNodeLimit || !Array.isArray(root.edges) || root.edges.length > flowEdgeLimit) invalid()
  if (new TextEncoder().encode(JSON.stringify(root)).length > 1024 * 1024) {
    throw new Error('流程图 JSON 最多 1 MiB。')
  }
  const nodeIds = new Set<string>()
  const nodes = root.nodes.map((raw): FlowchartNode => {
    const { id: nodeId, shape, label, x, y } = fields(raw, ['id', 'shape', 'label', 'x', 'y'])
    if (!id(nodeId) || nodeIds.has(nodeId) || typeof shape !== 'string' || !Object.hasOwn(flowShapes, shape)
        || typeof label !== 'string' || label.length > 300 || !coordinate(x) || !coordinate(y)) invalid()
    nodeIds.add(nodeId)
    return { id: nodeId, shape: shape as FlowShape, label, x, y }
  })
  const edgeIds = new Set<string>()
  const edges = root.edges.map((raw): FlowchartEdge => {
    const { id: edgeId, source, sourcePort, target, targetPort, label, route } =
      fields(raw, ['id', 'source', 'sourcePort', 'target', 'targetPort', 'label', 'route'])
    if (!id(edgeId) || edgeIds.has(edgeId) || !id(source) || !nodeIds.has(source)
        || !id(target) || !nodeIds.has(target) || source === target || !isFlowPort(sourcePort)
        || !isFlowPort(targetPort) || typeof label !== 'string' || label.length > 120) invalid()
    edgeIds.add(edgeId)
    const edge = { id: edgeId, source, sourcePort, target, targetPort, label }
    if (route === undefined) return edge
    const { axis, coordinate: lane } = fields(route, ['axis', 'coordinate'])
    if ((axis !== 'x' && axis !== 'y') || !coordinate(lane)) invalid()
    return { ...edge, route: { axis, coordinate: lane } }
  })
  return { format: 'workbench-flowchart', schemaVersion: 1, nodes, edges }
}
