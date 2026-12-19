import { Calculator, Play, Sparkles } from "lucide-react"
import { useEffect, useMemo, useState } from "react"
import { api, errorMessage } from "../api"
import { Notice, SourceField } from "../components/shared"
import { Button } from "../components/ui/button"
import { createExtraction } from "./extraction-api"
import { navigate, useLocation } from "../router"
import {
  extractionBatchPath,
  type CausalEstimate,
  type CausalIngestionMode,
  type CausalReviewPolicy,
  type CausalTargetMode,
  type CausalTargetSpec,
} from "./types"

const SKIP_LABELS: Record<string, string> = {
  ARCHIVED: "已归档",
  UNMATCHED: "未关联 OpenAlex",
  NOT_PUBLISHED: "未发布全文",
  ACTIVE_EXTRACTION: "已有活跃抽取",
}

function parsePrefill(search: string) {
  const sp = new URLSearchParams(search)
  const rawMode = sp.get("mode")
  const mode: CausalTargetMode = rawMode === "WORK_IDS" || rawMode === "SOURCE_IDS" || rawMode === "FILTER" ? rawMode : "PAPER_IDS"
  const ids = (sp.get("ids") ?? "").split(",").map((s) => s.trim()).filter(Boolean)
  const sourceId = sp.get("sourceId") ?? ""
  return {
    mode: sourceId && !rawMode ? "SOURCE_IDS" as CausalTargetMode : mode,
    idsText: (sourceId && !ids.length && mode !== "FILTER" ? [sourceId] : ids).join("\n"),
    sourceId,
    q: sp.get("q") ?? "",
    yearFrom: sp.get("yearFrom") ?? "",
    yearTo: sp.get("yearTo") ?? "",
  }
}

export function CreateExtraction() {
  const loc = useLocation()
  const prefill = useMemo(() => parsePrefill(loc.search), [loc.search])

  const [mode, setMode] = useState<CausalTargetMode>(prefill.mode)
  const [idsText, setIdsText] = useState(prefill.idsText)
  const [q, setQ] = useState(prefill.q)
  const [sourceId, setSourceId] = useState(prefill.sourceId)
  const [yearFrom, setYearFrom] = useState(prefill.yearFrom)
  const [yearTo, setYearTo] = useState(prefill.yearTo)
  const [ingestionMode, setIngestionMode] = useState<CausalIngestionMode>("RAW")
  const [reviewPolicy, setReviewPolicy] = useState<CausalReviewPolicy>("MANUAL_REVIEW")
  const [estimate, setEstimate] = useState<CausalEstimate>()
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  useEffect(() => {
    setMode(prefill.mode)
    setIdsText(prefill.idsText)
    setSourceId(prefill.sourceId)
    setQ(prefill.q)
    setYearFrom(prefill.yearFrom)
    setYearTo(prefill.yearTo)
    setEstimate(undefined)
  }, [prefill])

  const target = useMemo<CausalTargetSpec>(() => {
    const ids = idsText.split(/[\s,;]+/).map((s) => s.trim()).filter(Boolean)
    if (mode === "FILTER") {
      return {
        mode,
        filters: {
          q: q.trim() || undefined,
          sourceId: sourceId.trim() || undefined,
          yearFrom: yearFrom ? Number(yearFrom) : undefined,
          yearTo: yearTo ? Number(yearTo) : undefined,
        },
      }
    }
    if (mode === "SOURCE_IDS") return { mode, sourceIds: sourceId.trim() ? [sourceId.trim(), ...ids.filter((x) => x !== sourceId.trim())] : ids }
    return mode === "PAPER_IDS" ? { mode, paperIds: ids } : { mode, workIds: ids }
  }, [mode, idsText, q, sourceId, yearFrom, yearTo])

  useEffect(() => { setEstimate(undefined) }, [target, ingestionMode])

  async function runEstimate() {
    setBusy(true); setError("")
    try {
      setEstimate(await api<CausalEstimate>("/causal/extractions/estimate", {
        method: "POST", body: JSON.stringify({ target, ingestionMode }),
      }))
    } catch (err) {
      setError(errorMessage(err))
    } finally {
      setBusy(false)
    }
  }

  async function createBatch() {
    setBusy(true); setError("")
    try {
      const created = await createExtraction(target, ingestionMode, reviewPolicy)
      navigate(extractionBatchPath(created.batchId))
    } catch (err) {
      setError(errorMessage(err))
    } finally {
      setBusy(false)
    }
  }

  return <>
    {error && <div className="mb-4"><Notice error>{error}</Notice></div>}

    <section className="panel causal-create-panel mb-5">
      <div className="panel-bar">
        <div className="panel-title"><Sparkles size={16} strokeWidth={1.7} aria-hidden="true" /><strong>创建因果抽取任务</strong></div>
        <span className="muted text-sm">单任务上限 500 篇 · 先预估确认可执行论文数</span>
      </div>
      <div className="causal-create-body">
        <div className="causal-create-row is-three">
          <label>
            <span>目标范围</span>
            <select className="field" aria-label="目标范围" value={mode} onChange={(e) => setMode(e.target.value as CausalTargetMode)}>
              <option value="PAPER_IDS">指定论文</option>
              <option value="WORK_IDS">指定 Work</option>
              <option value="SOURCE_IDS">指定 Source</option>
              <option value="FILTER">筛选结果</option>
            </select>
          </label>
          <label>
            <span>入库模式</span>
            <select className="field" aria-label="入库模式" value={ingestionMode} onChange={(e) => setIngestionMode(e.target.value as CausalIngestionMode)}>
              <option value="RAW">原始变量入库（默认）</option>
              <option value="STANDARDIZED">标准变量入库</option>
            </select>
          </label>
          <label>
            <span>入库策略</span>
            <select className="field" aria-label="入库策略" value={reviewPolicy} onChange={(e) => setReviewPolicy(e.target.value as CausalReviewPolicy)}>
              <option value="MANUAL_REVIEW">人工审核后入库（默认）</option>
              <option value="AUTO_PUBLISH">抽取完成自动入库</option>
            </select>
          </label>
        </div>

        {mode === "FILTER" ? <div className="causal-filter-grid">
          <label><span>论文搜索</span><input className="field" placeholder="标题、作者或论文 ID" value={q} onChange={(e) => setQ(e.target.value)} /></label>
          <label><span>Source ID</span><SourceField value={sourceId} change={setSourceId} placeholder="搜索出版来源" /></label>
          <label><span>起始年份</span><input className="field" type="number" min={1000} max={9999} placeholder="起始年份" value={yearFrom} onChange={(e) => setYearFrom(e.target.value)} /></label>
          <label><span>结束年份</span><input className="field" type="number" min={1000} max={9999} placeholder="结束年份" value={yearTo} onChange={(e) => setYearTo(e.target.value)} /></label>
        </div> : mode === "SOURCE_IDS" ? <div className="causal-create-row">
          <label><span>选择出版来源</span><SourceField value={sourceId} change={setSourceId} placeholder="搜索并选择出版来源" /></label>
          <label><span>或追加多个 Source ID（可选，换行分隔）</span><textarea className="field" rows={2} placeholder="S123456" value={idsText} onChange={(e) => setIdsText(e.target.value)} /></label>
        </div> : <label>
          <span>{mode === "PAPER_IDS" ? "目标 ID（每行一个，最多 500 篇）" : "目标 Work ID（每行一个，如 W123456）"}</span>
          <textarea className="field mono" rows={3} placeholder="每行一个 ID，最多 500 篇" value={idsText} onChange={(e) => setIdsText(e.target.value)} />
        </label>}

        <div className="causal-filter-actions">
          <Button type="button" variant="outline" disabled={busy} onClick={runEstimate}>
            <Calculator size={14} aria-hidden="true" />预估目标
          </Button>
          <Button type="button" disabled={busy || !estimate?.enabled || !estimate.executableCount} onClick={createBatch}>
            <Play size={14} aria-hidden="true" />创建任务
          </Button>
        </div>

        {estimate && <div className={"causal-estimate-box" + (estimate.enabled ? "" : " is-warn")}>
          {estimate.enabled ? <>
            <strong>目标 {estimate.targetTotal} 篇，可执行 {estimate.executableCount} 篇</strong>
            <span className="muted text-sm">
              配置版本 {estimate.engineVersion} · 入库模式 {estimate.ingestionMode === "RAW" ? "原始变量（默认）" : "标准变量"} · 任务调用上限 {estimate.maxCalls} 次
            </span>
          </> : <>
            <strong>因果抽取尚未开启，请完成模型与引擎配置</strong>
            <span className="muted text-sm">请前往 <a className="inline-link" href="/service-settings">系统管理 → 服务配置</a> 配置大模型并启用因果抽取。</span>
          </>}
          {Object.keys(estimate.skipReasons).length > 0 && <div className="causal-skip-pills">
            {Object.entries(estimate.skipReasons).map(([code, count]) => (
              <span key={code} className="role-pill">{SKIP_LABELS[code] ?? code}：{count} 篇</span>
            ))}
          </div>}
        </div>}
      </div>
    </section>
  </>
}
