import {
  ArrowRight,
  BookCheck,
  CheckCircle2,
  FileText,
  GitCompareArrows,
  ListTree,
  PanelLeftClose,
  PanelLeftOpen,
  PenTool,
  SendHorizontal,
  Sparkles,
} from "lucide-react"
import { useState } from "react"
import { Notice } from "../../components/shared"
import { Button } from "../../components/ui/button"
import { navigate } from "../../router"
import { clientCitationPath, type ClientModule, type WritingDraftHandoff } from "../types"

import { stageWritingHandoff } from "../writing-handoff"
import { useWritingDraft } from "./draft"
import { COPILOT_MODES, type CopilotMode } from "./examples"

export function WritingPage({ moduleInfo, username }: { moduleInfo?: ClientModule; username?: string }) {
  const [outlineCollapsed, setOutlineCollapsed] = useState(false)
  const { docTitle, setDocTitle, sections, setSections, storageWarning, setStorageWarning, flushDraft } = useWritingDraft(username)
  const [activeId, setActiveId] = useState<string>("intro")
  const [copilotMode, setCopilotMode] = useState<CopilotMode>("expand")
  const [instruction, setInstruction] = useState("")

  const activeSection = sections.find((s) => s.id === activeId) ?? sections[0]
  const activeCopilot = COPILOT_MODES.find((m) => m.id === copilotMode) ?? COPILOT_MODES[0]
  const totalChars = sections.reduce((sum, s) => sum + s.body.length, 0)
  const comingSoon = !moduleInfo || moduleInfo.status === "COMING_SOON" || moduleInfo.status === "UNAVAILABLE"

  function updateBody(nextBody: string) {
    setSections((prev) => prev.map((s) => (s.id === activeSection.id ? { ...s, body: nextBody } : s)))
  }

  function sendToCitations() {
    const text = activeSection.body.trim()
    if (!text) return
    flushDraft()
    const payload: WritingDraftHandoff = {
      title: `${docTitle.slice(0, 36)} · ${activeSection.title}`,
      text,
      createdAt: Date.now(),
    }
    try {
      stageWritingHandoff(payload, username)
    } catch {
      setStorageWarning("浏览器本地存储空间不足，无法暂存草稿交接数据。")
      return
    }
    navigate(clientCitationPath())
  }

  return <div className={"writing-layout" + (outlineCollapsed ? " is-outline-collapsed" : "")}>
    <aside className={"writing-outline" + (outlineCollapsed ? " is-collapsed" : "")} aria-label="论文大纲与章节树">
      {outlineCollapsed ? (
        <Button type="button" variant="ghost" size="icon" onClick={() => setOutlineCollapsed(false)} aria-label="展开论文大纲">
          <PanelLeftOpen size={16} />
        </Button>
      ) : <>
        <div className="cit-history-head">
          <div className="cit-history-title"><ListTree size={14} aria-hidden="true" /><strong>文稿大纲</strong></div>
          <Button type="button" variant="ghost" size="icon" onClick={() => setOutlineCollapsed(true)} aria-label="收起论文大纲">
            <PanelLeftClose size={15} />
          </Button>
        </div>

        <nav className="writing-tree" aria-label="论文章节">
          {sections.map((sec) => {
            const active = sec.id === activeSection.id
            return <button key={sec.id} type="button"
              className={"writing-tree-item" + (active ? " is-active" : "")}
              onClick={() => setActiveId(sec.id)}>
              <FileText size={14} aria-hidden="true" />
              <span className="writing-tree-name">{sec.title}</span>
              <span className="mono muted tabular-nums">{sec.body.length}</span>
            </button>
          })}
        </nav>

        <div className="writing-outline-foot muted tabular-nums">
          <span>全文累计 {totalChars.toLocaleString()} 字符</span>
          <span>自动暂存至本机浏览器</span>
        </div>
      </>}
    </aside>

    <section className="writing-canvas-pane" aria-label="学术文稿编辑画布">
      <div className="writing-toolbar">
        <div className="writing-toolbar-left">
          <span className="cit-style-tag">{activeSection.title}</span>
          <span className="muted tabular-nums text-xs">本节 {activeSection.body.length.toLocaleString()} 字符</span>
        </div>
        <div className="writing-toolbar-actions">
          <Button type="button" size="sm" disabled={!activeSection.body.trim()} onClick={sendToCitations}>
            <BookCheck size={14} aria-hidden="true" />送入参考文献自动标注
            <ArrowRight size={13} aria-hidden="true" />
          </Button>
        </div>
      </div>

      <div className="writing-paper-scroll">
        <div className="writing-paper">
          {storageWarning && <div className="mb-3"><Notice error>{storageWarning}</Notice></div>}
          <label className="block">
            <span className="sr-only">论文标题</span>
            <input className="writing-doc-title" value={docTitle} onChange={(e) => setDocTitle(e.target.value)}
              placeholder="输入论文题目…" />
          </label>
          <div className="writing-section-heading">
            <h2>{activeSection.title}</h2>
            <p className="muted">{activeSection.hint}</p>
          </div>
          <label className="block">
            <span className="sr-only">{activeSection.title}正文编辑</span>
            <textarea className="writing-editor" rows={16} value={activeSection.body}
              onChange={(e) => updateBody(e.target.value)}
              placeholder="在此撰写或粘贴学术正文草稿；点击右上角「送入参考文献自动标注」即可一键为本节匹配真实参考文献……" />
          </label>
        </div>
      </div>
    </section>

    <aside className="writing-copilot" aria-label="论文写作智能体协作面板">
      <div className="cit-evidence-head">
        <div>
          <strong><PenTool size={14} aria-hidden="true" className="inline mr-1.5" />写作智能体协作</strong>
          <p className="muted">{comingSoon ? "能力引擎待接入 · 预留多步骤写作 Agent 协议" : "写作引擎已连接"}</p>
        </div>
      </div>

      <div className="writing-copilot-body">
        <div className="writing-mode-tabs" role="tablist" aria-label="写作协作模式">
          {COPILOT_MODES.map((m) => (
            <button key={m.id} type="button" role="tab" aria-selected={copilotMode === m.id}
              className={"writing-mode-tab" + (copilotMode === m.id ? " is-active" : "")}
              onClick={() => setCopilotMode(m.id)}>
              {m.label}
            </button>
          ))}
        </div>

        <section className="writing-plan-card">
          <h3><Sparkles size={14} aria-hidden="true" />Agent 执行流程（{activeCopilot.label}）</h3>
          <ol className="writing-plan-steps">
            {activeCopilot.plan.map((step, idx) => (
              <li key={idx}><CheckCircle2 size={14} aria-hidden="true" /><span>{step}</span></li>
            ))}
          </ol>
        </section>

        <section className="writing-diff-card">
          <h3><GitCompareArrows size={14} aria-hidden="true" />{activeCopilot.previewTitle}</h3>
          <div className="writing-diff-block is-removed">
            <span>原文</span>
            <p>{activeCopilot.previewDiff.removed}</p>
          </div>
          <div className="writing-diff-block is-added">
            <span>建议修订</span>
            <p>{activeCopilot.previewDiff.added}</p>
          </div>
        </section>

        <div className="writing-copilot-tip">
          提示：你现在就可以在中间画布直接编辑草稿，并点击右上角<strong>「送入参考文献自动标注」</strong>，立即体验跨模块的真实引文标注与审阅工作流。
        </div>
      </div>

      <div className="writing-copilot-input">
        <textarea className="field" rows={2} value={instruction}
          placeholder={`向「${activeCopilot.label}」下达写作指令（写作 Agent 接入后可用）…`}
          onChange={(e) => setInstruction(e.target.value)} />
        <Button type="button" className="w-full mt-2" disabled title="论文写作智能体后端引擎待接入">
          <SendHorizontal size={14} aria-hidden="true" />执行协作指令（待接入）
        </Button>
      </div>
    </aside>
  </div>
}
