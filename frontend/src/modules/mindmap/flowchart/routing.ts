import { clampFlowCoordinate, flowNodeSize, type FlowAxis, type FlowPoint, type FlowPort, type FlowRoute } from './types'

const clearance = 28
const outward: Record<FlowPort, FlowPoint> = {
  top: { x: 0, y: -1 }, right: { x: 1, y: 0 }, bottom: { x: 0, y: 1 }, left: { x: -1, y: 0 },
}

function lead(point: FlowPoint, port: FlowPort) {
  return { x: point.x + outward[port].x * clearance, y: point.y + outward[port].y * clearance }
}

function bounds(point: FlowPoint, port: FlowPort) {
  const { width, height } = flowNodeSize
  const left = point.x - (1 + outward[port].x) * width / 2
  const top = point.y - (1 + outward[port].y) * height / 2
  return { left, top, right: left + width, bottom: top + height }
}

function bridge(start: FlowPoint, end: FlowPoint, route: FlowRoute) {
  return [{ ...start, [route.axis]: route.coordinate }, { ...end, [route.axis]: route.coordinate }] as const
}

function crossesInterior(a: FlowPoint, b: FlowPoint, box: ReturnType<typeof bounds>) {
  if (a.x === b.x) {
    return a.x > box.left && a.x < box.right && Math.max(a.y, b.y) > box.top && Math.min(a.y, b.y) < box.bottom
  }
  return a.y > box.top && a.y < box.bottom && Math.max(a.x, b.x) > box.left && Math.min(a.x, b.x) < box.right
}

function distance(a: FlowPoint, b: FlowPoint) {
  return Math.abs(a.x - b.x) + Math.abs(a.y - b.y)
}

/** Explicit port leads keep arrowheads aligned after dragging and reconnecting nodes. */
export function routeArrow(source: FlowPoint, sourcePort: FlowPort, target: FlowPoint, targetPort: FlowPort, manual?: FlowRoute, arrowGap = 8) {
  const start = lead(source, sourcePort)
  const end = lead(target, targetPort)
  const boxes = [bounds(source, sourcePort), bounds(target, targetPort)]
  const preferred: FlowAxis = Math.abs(start.x - end.x) >= Math.abs(start.y - end.y) ? 'y' : 'x'

  function score(route: FlowRoute) {
    const [a, b] = bridge(start, end, route)
    const segments = [[source, start], [start, a], [a, b], [b, end], [end, target]] as const
    const intersections = segments.reduce((count, [from, to]) =>
      count + boxes.filter(box => distance(from, to) && crossesInterior(from, to, box)).length, 0)
    const length = segments.reduce((sum, [from, to]) => sum + distance(from, to), 0)
    return intersections * 1e6 + length + (route.axis === preferred ? 0 : 12) + (distance(a, b) < 20 ? 24 : 0)
  }

  function auto() {
    let best: FlowRoute | undefined
    let lowest = Infinity
    for (const axis of ['x', 'y'] as const) {
      const before = Math.min(...boxes.map(box => axis === 'x' ? box.left : box.top)) - clearance
      const after = Math.max(...boxes.map(box => axis === 'x' ? box.right : box.bottom)) + clearance
      for (const value of [(start[axis] + end[axis]) / 2, before, after, start[axis], end[axis]]) {
        const candidate = { axis, coordinate: clampFlowCoordinate(value) }
        const rank = score(candidate)
        if (rank < lowest) {
          best = candidate
          lowest = rank
        }
      }
    }
    return best!
  }

  const route = manual ?? auto()
  const [a, b] = bridge(start, end, route)
  // Leave the arrowhead outside the target handle and the selected reconnect control.
  const tip = { x: target.x + outward[targetPort].x * arrowGap, y: target.y + outward[targetPort].y * arrowGap }
  const points = [source, start, a, b, end, tip]
  const path = points.map(({ x, y }, index) => `${index === 0 ? 'M' : 'L'} ${x} ${y}`).join(' ')
  return { route, path, middle: `M ${a.x} ${a.y} L ${b.x} ${b.y}`,
    center: { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 } }
}
