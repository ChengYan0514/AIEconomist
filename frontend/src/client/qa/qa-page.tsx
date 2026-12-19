import {
  BookOpen,
  Clock,
  Layers,
  MessageSquareText,
  PanelLeftClose,
  PanelLeftOpen,
  PanelRightClose,
  PanelRightOpen,
  SendHorizontal,
  Sparkles,
} from "lucide-react"
import { useState } from "react"
import { Button } from "../../components/ui/button"
import { JournalPicker } from "../journal-picker"
import type { ClientModule } from "../types"
import { QA_SCENARIOS } from "./scenarios"

export function QaPage({ moduleInfo }: { moduleInfo?: ClientModule }) {
  const [leftCollapsed, setLeftCollapsed] = useState(false)
  const [rightCollapsed, setRightCollapsed] = useState(false)
  const [activeId, setActiveId] = useState<string>(QA_SCENARIOS[0].id)
  const [highlightedMarker, setHighlightedMarker] = useState<number | null>(1)
  const [sourceIds, setSourceIds] = useState<string[]>([])
  const [yearMin, setYearMin] = useState("2015")
  const [yearMax, setYearMax] = useState("2025")
  const [onlyPublished, setOnlyPublished] = useState(true)
  const [draftQuestion, setDraftQuestion] = useState("")

  const scenario = QA_SCENARIOS.find((s) => s.id === activeId) ?? QA_SCENARIOS[0]
  const comingSoon = !moduleInfo || moduleInfo.status === "COMING_SOON" || moduleInfo.status === "UNAVAILABLE"

  return <div className={"qa-layout" + (leftCollapsed ? " is-left-collapsed" : "") + (rightCollapsed ? " is-right-collapsed" : "")}>
    <aside className={"qa-sessions" + (leftCollapsed ? " is-collapsed" : "")} aria-label="问答历史示例">
      {leftCollapsed ? (
        <Button type="button" variant="ghost" size="icon" onClick={() => setLeftCollapsed(false)} aria-label="展开历史会话">
          <PanelLeftOpen size={16} />
        </Button>
      ) : <>
        <div className="cit-history-head">
          <div className="cit-history-title"><Clock size={14} aria-hidden="true" /><strong>问答会话</strong></div>
          <Button type="button" variant="ghost" size="icon" onClick={() => setLeftCollapsed(true)} aria-label="收起历史会话">
            <PanelLeftClose size={15} />
          </Button>
        </div>
        <div className="qa-session-list">
          {QA_SCENARIOS.map((item) => (
            <button key={item.id} type="button"
              className={"qa-session-item" + (item.id === activeId ? " is-active" : "")}
              onClick={() => { setActiveId(item.id); setHighlightedMarker(1) }}>
              <div className="qa-session-top">
                <span className="cit-style-tag">{item.tag}</span>
                <span className="qa-demo-tag">示例</span>
              </div>
              <strong>{item.title}</strong>
            </button>
          ))}
        </div>
      </>}
    </aside>

    <section className="qa-stage" aria-label="学科知识问答主区">
      <div className="qa-status-banner" role="status">
        <div className="qa-status-copy">
          <Sparkles size={15} aria-hidden="true" />
          <div>
            <strong>学科知识问答 · {comingSoon ? "能力引擎待接入" : "已连接"}</strong>
            <span>当前展示标准科研问答与原文溯源交互原型；独立问答引擎项目按约定接入后将自动启用实时检索与多轮对话。</span>
          </div>
        </div>
        {rightCollapsed && (
          <Button type="button" variant="outline" size="sm" onClick={() => setRightCollapsed(false)}>
            <PanelRightOpen size={14} aria-hidden="true" />展开溯源与范围
          </Button>
        )}
      </div>

      <div className="qa-thread">
        <div className="qa-prompt-grid" role="group" aria-label="经济学示例研究问题">
          {QA_SCENARIOS.map((item) => (
            <button key={item.id} type="button"
              className={"qa-prompt-card" + (item.id === activeId ? " is-active" : "")}
              onClick={() => { setActiveId(item.id); setHighlightedMarker(1) }}>
              <span className="qa-prompt-tag">{item.tag}</span>
              <strong>{item.title}</strong>
            </button>
          ))}
        </div>

        <article className="qa-bubble is-user">
          <span className="qa-bubble-role">研究问题（示例）</span>
          <p>{scenario.question}</p>
        </article>

        <article className="qa-bubble is-assistant">
          <div className="qa-assistant-head">
            <span className="qa-bubble-role"><MessageSquareText size={14} aria-hidden="true" />AI Economist 文献综合回答（示例结构）</span>
            <span className="muted text-xs">点击文内角标可在右侧定位溯源证据</span>
          </div>
          <p className="qa-summary-lead">{scenario.summary}</p>
          {scenario.paragraphs.map((p, idx) => (
            <p key={idx} className="qa-answer-para">
              {p.text}
              {p.markers.map((marker) => (
                <button key={marker} type="button"
                  className={"qa-cite-marker" + (highlightedMarker === marker ? " is-active" : "")}
                  onClick={() => { setHighlightedMarker(marker); setRightCollapsed(false) }}>
                  [{marker}]
                </button>
              ))}
            </p>
          ))}
          <div className="qa-method-box">
            <Layers size={14} aria-hidden="true" />
            <span>{scenario.methodNote}</span>
          </div>
        </article>
      </div>

      <div className="qa-composer-wrap">
        <div className="qa-scope-chips">
          <span className="cit-tag">{sourceIds.length ? `限定 ${sourceIds.length} 种期刊` : "全部本地期刊"}</span>
          <span className="cit-tag tabular-nums">年份 {yearMin || "不限"}–{yearMax || "不限"}</span>
          {onlyPublished && <span className="cit-tag is-local">仅基于已入库全文</span>}
        </div>
        <div className="qa-composer">
          <textarea className="qa-composer-input" rows={2} value={draftQuestion}
            placeholder="输入经济学研究问题、因果机制或文献综述检索需求（问答引擎接入后可用）…"
            onChange={(e) => setDraftQuestion(e.target.value)} />
          <Button type="button" disabled title="学科知识问答引擎待接入">
            <SendHorizontal size={15} aria-hidden="true" />发送（待接入）
          </Button>
        </div>
      </div>
    </section>

    <aside className={"qa-inspector" + (rightCollapsed ? " is-collapsed" : "")} aria-label="检索范围与引用溯源">
      {!rightCollapsed && <>
        <div className="cit-evidence-head qa-inspector-head">
          <strong>知识范围与引用溯源</strong>
          <Button type="button" variant="ghost" size="icon" onClick={() => setRightCollapsed(true)} aria-label="收起溯源面板">
            <PanelRightClose size={15} />
          </Button>
        </div>

        <div className="qa-inspector-body">
          <section className="qa-scope-card">
            <h3>语料检索范围（复用本地期刊目录）</h3>
            <JournalPicker selectedIds={sourceIds} onChange={setSourceIds} compact label="目标期刊" />
            <div className="cit-year-inputs mt-2">
              <input className="field tabular-nums" type="number" value={yearMin} aria-label="问答起始年份"
                placeholder="起始年" onChange={(e) => setYearMin(e.target.value)} />
              <span className="muted">—</span>
              <input className="field tabular-nums" type="number" value={yearMax} aria-label="问答结束年份"
                placeholder="结束年" onChange={(e) => setYearMax(e.target.value)} />
            </div>
            <label className="qa-checkbox-row">
              <input type="checkbox" checked={onlyPublished} onChange={(e) => setOnlyPublished(e.target.checked)} />
              <span>仅检索已完成全文发布的结构化论文语料</span>
            </label>
          </section>

          <section className="qa-trace-section">
            <h3><BookOpen size={14} aria-hidden="true" />示例引用溯源（{scenario.sources.length}）</h3>
            <div className="qa-trace-list">
              {scenario.sources.map((src) => (
                <div key={src.marker}
                  className={"qa-trace-card" + (highlightedMarker === src.marker ? " is-active" : "")}
                  onClick={() => setHighlightedMarker(src.marker)}>
                  <div className="qa-trace-top">
                    <span className="qa-trace-num">[{src.marker}]</span>
                    <strong>{src.title}</strong>
                  </div>
                  <p className="muted qa-trace-meta">{src.authors} · {src.venue} ({src.year})</p>
                  <span className="cit-tag">{src.method}</span>
                  <blockquote>{src.excerpt}</blockquote>
                </div>
              ))}
            </div>
          </section>
        </div>
      </>}
    </aside>
  </div>
}
