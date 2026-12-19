import { Layers, Palette, Split } from "lucide-react"
import { useEffect, useMemo, useRef, useState, type ComponentType } from "react"
import { useTheme } from "../components/theme"
import { navigate } from "../router"
import { relationPath, variablePath, type CausalGraphData, type SignCategory } from "./types"

import { SIGN_META, signColor } from "./sign"

type ForceGraphComponent = ComponentType<Record<string, unknown>>

function shortLabel(value: string, max = 26) {
  return value.length > max ? value.slice(0, max - 1) + "…" : value
}

export function CausalForceGraph({
  data, height = 560, highlightNode,
}: {
  data: CausalGraphData
  height?: number
  highlightNode?: string
}) {
  const { resolved: theme } = useTheme()
  const isDark = theme === "dark"
  const boxRef = useRef<HTMLDivElement>(null)
  const graphRef = useRef<any>(null)
  const measureCacheRef = useRef<Map<string, number>>(new Map())
  const dprRef = useRef<number>(typeof window === "undefined" ? 1 : window.devicePixelRatio || 1)
  const [width, setWidth] = useState(880)
  const [Graph, setGraph] = useState<ForceGraphComponent>()
  const [legendOpen, setLegendOpen] = useState(true)

  useEffect(() => {
    measureCacheRef.current.clear()
  }, [theme])

  useEffect(() => {
    const fonts = document.fonts
    if (!fonts) return
    const clear = () => measureCacheRef.current.clear()
    fonts.ready?.then(clear).catch(() => {})
    fonts.addEventListener?.("loadingdone", clear)
    return () => { fonts.removeEventListener?.("loadingdone", clear) }
  }, [])

  useEffect(() => {
    let alive = true
    import("react-force-graph-2d").then((mod) => {
      if (alive) setGraph(() => mod.default as ForceGraphComponent)
    })
    return () => { alive = false }
  }, [])

  useEffect(() => {
    if (!boxRef.current) return
    let rafId = 0
    const observer = new ResizeObserver((entries) => {
      const entry = entries[0]
      if (!entry) return
      const next = Math.max(300, Math.floor(entry.contentRect.width))
      if (rafId) window.cancelAnimationFrame(rafId)
      rafId = window.requestAnimationFrame(() => setWidth(next))
    })
    observer.observe(boxRef.current)
    return () => {
      if (rafId) window.cancelAnimationFrame(rafId)
      observer.disconnect()
    }
  }, [])

  useEffect(() => {
    if (!graphRef.current) return
    graphRef.current.d3Force("charge")?.strength(-230)
    graphRef.current.d3Force("link")?.distance((link: any) => Math.max(82, 168 - Number(link.width) * 10))
    graphRef.current.d3VelocityDecay?.(0.35)
  }, [Graph, data])

  const graphData = useMemo(() => ({
    nodes: data.nodes.map((node) => ({
      id: node.id,
      label: node.label,
      val: Math.min(22, Math.max(5, Math.sqrt(node.occurrences || 1) * 0.78)),
      subfield: node.dominantSubfield,
    })),
    links: data.edges.map((edge) => ({
      source: edge.source,
      target: edge.target,
      claimId: edge.claimId,
      width: Math.max(1.5, Math.log(1 + edge.recordCount) * 1.25),
      color: signColor(edge.dominantSignCategory, theme),
      dashed: edge.disagreement > 0.4,
    })),
  }), [data, theme])

  const canvasBg = isDark ? "#151920" : "#F8FAFC"
  const nodeColor = isDark ? "#4E7AC7" : "#243B53"
  const nodeHighlight = isDark ? "#BB4249" : "#A12830"
  const nodeRing = isDark ? "#181D25" : "#FFFFFF"
  const pillBg = isDark ? "rgba(24, 29, 37, 0.92)" : "rgba(255, 255, 255, 0.94)"
  const pillBorder = isDark ? "#303744" : "#E2E5E9"
  const labelInk = isDark ? "#E5EAF2" : "#182230"

  return <div ref={boxRef} className="panel causal-graph-stage" style={{ height }}>
    {Graph ? <Graph
      ref={graphRef}
      graphData={graphData}
      width={width}
      height={height}
      backgroundColor={canvasBg}
      nodeRelSize={5}
      nodeLabel={(node: any) => `${node.label}${node.subfield && node.subfield !== "未标注" ? ` · ${node.subfield}` : ""}`}
      nodeCanvasObject={(node: any, ctx: CanvasRenderingContext2D, globalScale: number) => {
        const radius = node.val * 1.12
        const active = node.id === highlightNode
        const dpr = window.devicePixelRatio || 1
        if (dpr !== dprRef.current) {
          dprRef.current = dpr
          measureCacheRef.current.clear()
        }
        const fontSize = Math.round(Math.max(9, Math.min(13.5, 11.5 / Math.max(globalScale, 0.9))) * 2) / 2
        const text = shortLabel(node.label, Math.max(12, Math.floor(24 / Math.max(globalScale, 0.9))))
        ctx.beginPath()
        ctx.arc(node.x, node.y, radius, 0, 2 * Math.PI)
        ctx.fillStyle = active ? nodeHighlight : nodeColor
        ctx.fill()
        if (active) {
          ctx.lineWidth = 2.5
          ctx.strokeStyle = nodeRing
          ctx.stroke()
        }
        const font = `600 ${fontSize}px Inter, "Noto Sans SC", "PingFang SC", sans-serif`
        ctx.font = font
        ctx.textAlign = "center"
        ctx.textBaseline = "middle"
        const cacheKey = `${font}|${text}`
        let tw = measureCacheRef.current.get(cacheKey)
        if (tw === undefined) {
          if (measureCacheRef.current.size >= 1024) measureCacheRef.current.clear()
          tw = ctx.measureText(text).width
          measureCacheRef.current.set(cacheKey, tw)
        }
        const ly = node.y - radius - fontSize * 0.95
        const rx = node.x - tw / 2 - 5
        const ry = ly - fontSize / 2 - 2.5
        const rw = tw + 10
        const rh = fontSize + 5
        ctx.fillStyle = pillBg
        ctx.fillRect(rx, ry, rw, rh)
        ctx.strokeStyle = pillBorder
        ctx.lineWidth = 0.75 / Math.max(globalScale, 0.6)
        ctx.strokeRect(rx, ry, rw, rh)
        ctx.fillStyle = labelInk
        ctx.fillText(text, node.x, ly)
      }}
      linkColor={(link: any) => link.color}
      linkWidth={(link: any) => link.width}
      linkLineDash={(link: any) => (link.dashed ? [6, 4] : null)}
      linkDirectionalArrowLength={8}
      linkDirectionalArrowRelPos={0.88}
      linkDirectionalArrowColor={(link: any) => link.color}
      cooldownTicks={140}
      onNodeClick={(node: any) => navigate(variablePath(String(node.id)))}
      onLinkClick={(link: any) => {
        const s = String(link.source.id ?? link.source)
        const t = String(link.target.id ?? link.target)
        navigate(relationPath(s, t))
      }}
    /> : <div className="causal-graph-loading">正在渲染因果网络画布…</div>}
    <aside className="causal-legend" aria-label="线色图例">
      <button type="button" className="causal-legend-toggle" aria-expanded={legendOpen}
        onClick={() => setLegendOpen((v) => !v)}>
        <Palette size={14} aria-hidden="true" />
        <strong>线色图例</strong>
        <span className="muted text-xs ml-auto">{legendOpen ? "点击隐藏" : "点击显示"}</span>
      </button>
      {legendOpen && <div className="causal-legend-body">
        <div className="causal-legend-grid">
          {(Object.entries(SIGN_META) as [SignCategory, typeof SIGN_META.positive][]).map(([key, item]) => (
            <div key={key} className="causal-legend-item">
              <span className="causal-legend-line" style={{ background: isDark ? item.darkColor : item.lightColor }} />
              <span>{item.legend}</span>
            </div>
          ))}
        </div>
        <div className="causal-legend-notes">
          <span><Split size={12} aria-hidden="true" />虚线表示主张的因果影响方向分歧超过 40%</span>
          <span><Layers size={12} aria-hidden="true" />边的粗细代表主张在数据库中的重复验证程度</span>
        </div>
      </div>}
    </aside>
  </div>
}
