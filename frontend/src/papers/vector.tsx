import { Database, RefreshCw, Search, Trash2 } from "lucide-react"
import { useState, type FormEvent } from "react"
import { api, dateLabel, errorMessage, jobPath, paperPath, useQuery } from "../api"
import { Empty, Loading, Modal, Notice, SourceField, StatusBadge } from "../components/shared"
import { Button } from "../components/ui/button"
import { usePermissions } from "../permissions"
import { navigate } from "../router"
import type { Job, Paper } from "../types"

export const vectorLabels = {
  VECTORIZING: ["向量化中", "processing"],
  STALE: ["向量已过期", "warning"],
  PREREQUISITE_MISSING: ["前置未完成", "neutral"],
  INDEXED: ["已向量化", "success"],
  FAILED: ["向量化失败", "error"],
  UNINDEXED: ["未向量化", "neutral"],
} as const

export type VectorStatus = keyof typeof vectorLabels
type Detail = {
  vectorStatus: VectorStatus
  source: "PLATFORM" | "LEGACY" | null
  vectorChunkCount: number
  collectionName: string
  modelName: string | null
  dimension: number
  vectorizedAt: string | null
  lastError: string | null
  cleanupPending: boolean
}
type Overview = {
  counts: Record<VectorStatus, number>
  collectionName: string
  collectionChunkCount: number | null
}
type SearchResult = {
  candidateLimitReached: boolean
  hits: {
    paperId: string; title: string | null; authors: string | null; sectionTitle: string; text: string
    startBlockSeq: number; endBlockSeq: number; score: number
  }[]
}

export function VectorBadge({ status, count }: { status?: VectorStatus | null; count?: number | null }) {
  if (!status) return <span className="muted">—</span>
  const [label, tone] = vectorLabels[status]
  return <StatusBadge tone={tone} label={count ? label + " · " + count : label} pulse={status === "VECTORIZING"} />
}

export function PaperVectorPanel({ paper, changed }: { paper: Paper; changed: () => void }) {
  const path = paperPath(paper.paperId) + "/vector"
  const result = useQuery<Detail>(path)
  const { canJob } = usePermissions()
  const [action, setAction] = useState<"force" | "remove" | null>(null)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  const detail = result.data
  const active = !paper.archived && paper.status === "PUBLISHED" && detail?.vectorStatus !== "VECTORIZING"

  async function submit(type: "start" | "force" | "remove") {
    setBusy(true)
    setError("")
    try {
      if (type === "remove") {
        await api(path, { method: "DELETE" })
        result.reload()
        changed()
        setAction(null)
      } else {
        const job = await api<Job>("/jobs", {
          method: "POST",
          body: JSON.stringify({ kind: "VECTORIZE", paperIds: [paper.paperId], force: type === "force" }),
        })
        navigate(jobPath(job.jobId))
      }
    } catch (reason) {
      setError(errorMessage(reason))
    } finally {
      setBusy(false)
    }
  }

  return <section className="panel detail-card">
    <div className="panel-title"><Database size={16} aria-hidden="true" /><strong>全文向量</strong></div>
    {result.error && <Notice error>{result.error.message}</Notice>}
    {error && !action && <Notice error>{error}</Notice>}
    {detail ? <>
      <div className="mt-3"><VectorBadge status={detail.vectorStatus} count={detail.vectorChunkCount} /></div>
      <dl className="grid gap-1 text-sm mt-3">
        <div><dt className="muted inline">集合　</dt><dd className="inline mono">{detail.collectionName}</dd></div>
        <div><dt className="muted inline">模型　</dt><dd className="inline">{detail.modelName ?? "—"} · {detail.dimension} 维</dd></div>
        {detail.source && <div><dt className="muted inline">来源　</dt><dd className="inline">{detail.source === "LEGACY" ? "历史存量" : "平台写入"}</dd></div>}
        {detail.vectorizedAt && <div><dt className="muted inline">向量化时间　</dt><dd className="inline">{dateLabel(detail.vectorizedAt)}</dd></div>}
      </dl>
      {detail.lastError && <div className="mt-3"><Notice error>{detail.lastError}</Notice></div>}
      {detail.cleanupPending && <p className="mt-2 text-sm muted">旧切片等待清理</p>}
      {canJob("VECTORIZE") && <div className="card-actions flex-wrap">
        {active && !detail.source && <Button size="sm" disabled={busy} onClick={() => submit("start")}>开始向量化</Button>}
        {active && detail.source && <Button size="sm" variant="outline" onClick={() => { setError(""); setAction("force") }}>
          <RefreshCw size={14} aria-hidden="true" />强制重算
        </Button>}
        {(detail.source || detail.vectorStatus === "VECTORIZING" || detail.vectorStatus === "FAILED") &&
          <Button size="sm" variant="outline" onClick={() => { setError(""); setAction("remove") }}>
            <Trash2 size={14} aria-hidden="true" />移除向量
          </Button>}
      </div>}
    </> : result.loading && <Loading />}
    {action && <Modal title={action === "force" ? "强制重算全文向量" : "移除论文向量"}
      description={action === "force" ? "重算成功后将切换到新的切片。" :
        detail?.source === "LEGACY" ? "历史切片仅取消 Paperflow 检索资格，仍保存在 Milvus。" : "立即取消检索资格，平台切片随后清理。"}
      onClose={() => { if (!busy) setAction(null) }}>
      <div className="modal-body">
        {error && <Notice error>{error}</Notice>}
        <div className="modal-actions">
          <Button variant="outline" disabled={busy} onClick={() => setAction(null)}>取消</Button>
          <Button disabled={busy} onClick={() => submit(action)}>{busy ? "正在提交…" : "确认"}</Button>
        </div>
      </div>
    </Modal>}
  </section>
}

export function VectorOverview({ canSync = false }: { canSync?: boolean }) {
  const query = useQuery<Overview>("/vector/overview")
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  async function sync() {
    setBusy(true)
    setError("")
    try {
      const { jobId } = await api<{ jobId: string }>("/vector/sync", { method: "POST" })
      navigate(jobPath(jobId))
    } catch (reason) {
      setError(errorMessage(reason))
    } finally {
      setBusy(false)
    }
  }
  return <section className="panel">
    <div className="panel-bar">
      <div className="panel-title"><Database size={16} aria-hidden="true" /><strong>向量概览</strong></div>
      <div className="flex flex-wrap gap-2">
        <Button size="sm" variant="outline" onClick={query.reload} disabled={query.loading}>刷新</Button>
        {canSync && <Button size="sm" onClick={sync} disabled={busy}>{busy ? "正在提交…" : "对账存量切片"}</Button>}
      </div>
    </div>
    <div className="p-4">
      {error && <Notice error>{error}</Notice>}
      {query.error && <Notice error>{query.error.message}</Notice>}
      {query.loading && !query.data && <Loading />}
      {query.data && <>
        <dl className="grid grid-cols-2 gap-3 sm:grid-cols-3">
          {Object.entries(vectorLabels).map(([status, [label]]) => <div key={status}>
            <dt className="text-sm muted">{label}</dt>
            <dd className="tabular-nums">{query.data!.counts[status as VectorStatus].toLocaleString("zh-CN")}</dd>
          </div>)}
        </dl>
        <p className="mt-4 text-sm muted">{query.data.collectionName} · {query.data.collectionChunkCount?.toLocaleString("zh-CN") ?? "切片统计暂不可用"}
          {query.data.collectionChunkCount != null && " 个切片"}</p>
      </>}
    </div>
  </section>
}

export function VectorSearch() {
  const [sourceId, setSourceId] = useState("")
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  const [result, setResult] = useState<SearchResult | null>(null)

  async function search(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const fields = new FormData(event.currentTarget)
    const number = (key: string) => fields.get(key) ? Number(fields.get(key)) : undefined
    setError("")
    setBusy(true)
    setResult(null)
    try {
      setResult(await api<SearchResult>("/vector/search", {
        method: "POST",
        body: JSON.stringify({ query: fields.get("query"), topK: number("topK"), sourceId: sourceId || undefined,
          yearFrom: number("yearFrom"), yearTo: number("yearTo") }),
      }))
    } catch (reason) {
      setError(errorMessage(reason))
    } finally {
      setBusy(false)
    }
  }

  return <div className="modal-body form-stack">
    <form className="form-stack" onSubmit={search}>
      <label>搜索词<textarea className="field" name="query" rows={3} maxLength={2000} required /></label>
      <label>出版来源<SourceField value={sourceId} change={setSourceId} /></label>
      <div className="field-grid">
        <label>起始年份<input className="field" name="yearFrom" type="number" min={1000} max={9999} /></label>
        <label>结束年份<input className="field" name="yearTo" type="number" min={1000} max={9999} /></label>
        <label>返回条数<input className="field" name="topK" type="number" min={1} max={50} defaultValue={10} /></label>
      </div>
      <div><Button disabled={busy}><Search size={15} aria-hidden="true" />{busy ? "正在搜索…" : "试搜正文"}</Button></div>
    </form>
    {error && <Notice error>{error}</Notice>}
    {result?.candidateLimitReached && <Notice>已达到候选上限，返回符合条件的切片。</Notice>}
    {result && !result.hits.length && <Empty title="没有符合条件的切片" />}
    {result?.hits.map((hit, index) => <article className="panel p-4" key={hit.paperId + "-" + index}>
      <h3><a className="inline-link" href={paperPath(hit.paperId)}>{hit.title || hit.paperId}</a></h3>
      {hit.authors && <p className="text-sm muted">{hit.authors.replaceAll(";", " · ")}</p>}
      <p className="text-sm muted">{[hit.sectionTitle, "块 " + hit.startBlockSeq + "–" + hit.endBlockSeq,
        "融合分数 " + hit.score.toFixed(4)].filter(Boolean).join(" · ")}</p>
      <p className="mt-2 whitespace-pre-wrap">{hit.text}</p>
    </article>)}
  </div>
}
