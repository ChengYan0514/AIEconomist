import { ArrowLeft, CheckSquare, Radio, RotateCcw, Square } from "lucide-react"
import { lazy, Suspense, useState } from "react"
import { api, dateLabel, errorMessage, useQuery } from "../api"
import { Loading, Notice, useTableDensity } from "../components/shared"
import { Button } from "../components/ui/button"
import { SectionHeader } from "../components/workspace"
import { usePermissions } from "../permissions"
import { getRunReview, publishRunReview } from "./extraction-api"
import { useExtractionEvents } from "./extraction-events"
import { BatchStatusChip } from "./extraction-list"
import { ExtractionRuns } from "./extraction-runs"
import type { CausalBatchDetail, RunReviewDraft } from "./types"

const ReviewWorkbenchModal = lazy(() => import("./review-workbench").then((m) => ({ default: m.ReviewWorkbenchModal })))

export function CausalExtractionDetailPage({ batchId }: { batchId: string }) {
  const { can } = usePermissions()
  const canExtract = can("CAUSAL_EXTRACT")
  const [statusFilter, setStatusFilter] = useState("")
  const [page, setPage] = useState(0)
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  const [expandedRun, setExpandedRun] = useState<string | null>(null)
  const [reviewDrafts, setReviewDrafts] = useState<RunReviewDraft[] | null>(null)
  const [isBatchReview, setIsBatchReview] = useState(false)
  const [density] = useTableDensity()
  const size = 20

  const query = `/causal/extractions/${encodeURIComponent(batchId)}?page=${page}&size=${size}`
    + (statusFilter ? `&status=${statusFilter}` : "")
  const res = useQuery<CausalBatchDetail>(query)
  const reload = res.reload
  const batch = res.data?.batch

  const liveConnected = useExtractionEvents(batchId, reload)

  async function act(action: "cancel" | "retry") {
    setBusy(true); setError("")
    try {
      await api(`/causal/extractions/${encodeURIComponent(batchId)}/${action}`, { method: "POST" })
      reload()
    } catch (err) {
      setError(errorMessage(err))
    } finally {
      setBusy(false)
    }
  }

  async function openBatchReview() {
    setBusy(true); setError("")
    try {
      const drafts = await api<RunReviewDraft[]>(`/causal/extractions/${encodeURIComponent(batchId)}/review`)
      setReviewDrafts(drafts)
      setIsBatchReview(true)
    } catch (err) {
      setError(errorMessage(err))
    } finally {
      setBusy(false)
    }
  }

  async function openSingleReview(runId: string) {
    setBusy(true); setError("")
    try {
      const draft = await getRunReview(runId)
      setReviewDrafts([draft])
      setIsBatchReview(false)
    } catch (err) {
      setError(errorMessage(err))
    } finally {
      setBusy(false)
    }
  }

  async function submitReviewData(updatedDrafts: RunReviewDraft[]) {
    if (isBatchReview) {
      await api(`/causal/extractions/${encodeURIComponent(batchId)}/review`, {
        method: "POST",
        body: JSON.stringify({ runs: updatedDrafts }),
      })
    } else if (updatedDrafts[0]) {
      await publishRunReview(updatedDrafts[0].runId, updatedDrafts[0].claims)
    }
    reload()
  }

  return <>
    <SectionHeader
      title="因果抽取任务"
      description={batch ? `任务 ${batch.batchId} · 创建于 ${dateLabel(batch.createdAt)}` : batchId}
      back={<a href="/causal-extraction" className="back-link"><ArrowLeft size={14} aria-hidden="true" />返回任务列表</a>}
      actions={<>
        <span className={"causal-sse-pill" + (liveConnected ? " is-live" : "")}>
          <Radio size={13} aria-hidden="true" />{liveConnected ? "实时推送已连接" : "静态视图"}
        </span>
        {canExtract && (batch?.pendingReview ?? 0) > 0 && <Button type="button" onClick={openBatchReview} disabled={busy}>
          <CheckSquare size={14} aria-hidden="true" />人工审核 ({batch?.pendingReview} 篇待审核)
        </Button>}
        {canExtract && batch?.canCancel && <Button type="button" variant="outline" disabled={busy} onClick={() => act("cancel")}>
          <Square size={14} aria-hidden="true" />取消任务
        </Button>}
        {canExtract && batch?.canRetry && <Button type="button" disabled={busy} onClick={() => act("retry")}>
          <RotateCcw size={14} aria-hidden="true" />重试失败项
        </Button>}
      </>}
    />
    {error && <div className="mb-4"><Notice error>{error}</Notice></div>}
    {res.error ? <Notice error>{res.error.message}</Notice> : !res.data || !batch ? <Loading label="正在加载任务详情…" /> : <>
      <section className="panel causal-kpi-strip causal-kpi-six mb-4">
        <div className="causal-kpi-cell"><span>状态</span><div><BatchStatusChip status={batch.status} zeroClaimPapers={batch.zeroClaimPapers} total={batch.total} /></div></div>
        <div className="causal-kpi-cell"><span>入库模式</span><strong>{batch.ingestionMode === "RAW" ? "原始变量（默认）" : "标准变量"}</strong></div>
        <div className="causal-kpi-cell"><span>完成 / 总计</span><strong>{batch.succeeded} / {batch.total}</strong></div>
        <div className="causal-kpi-cell"><span>因果关系</span><strong>{batch.totalClaims.toLocaleString()}</strong></div>
        <div className="causal-kpi-cell"><span>失败 / 跳过</span><strong>{batch.failed} / {batch.skipped}</strong></div>
        <div className="causal-kpi-cell"><span>模型调用</span><strong>{batch.callsUsed.toLocaleString()}</strong></div>
      </section>

      {batch.zeroClaimPapers > 0 && <div className="mb-4"><Notice>
        {batch.zeroClaimPapers} 篇论文已完成处理，但模型未抽到因果关系。完成状态表示流程正常结束，不保证有关系产出。可展开论文行下载 <code>stage1_raw_responses.jsonl</code>，查看模型原始响应。
      </Notice></div>}

      <ExtractionRuns detail={res.data} statusFilter={statusFilter} setStatusFilter={setStatusFilter}
        page={page} size={size} setPage={setPage} canExtract={canExtract} onReview={openSingleReview}
        density={density} expandedRun={expandedRun} setExpandedRun={setExpandedRun} />
    </>}
    {reviewDrafts && (
      <Suspense fallback={null}>
        <ReviewWorkbenchModal
          drafts={reviewDrafts}
          isBatch={isBatchReview}
          onClose={() => setReviewDrafts(null)}
          onSubmit={submitReviewData}
        />
      </Suspense>
    )}
  </>
}
