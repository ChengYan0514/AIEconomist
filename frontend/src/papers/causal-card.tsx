import { createManualExtraction, getRunReview, publishRunReview } from "../causal/extraction-api"
import { Network, RotateCcw, Sparkles } from "lucide-react"
import { lazy, Suspense, useState } from "react"
import { errorMessage, useQuery } from "../api"
import { paperClaimsPath, type CausalPaperSummary, type PaperCausalStatusInfo, type RunReviewDraft } from "../causal/types"
import { Notice, StatusBadge } from "../components/shared"
import { Button } from "../components/ui/button"
import type { Job, JobKind, Page, Paper, PaperBlock, PaperJobRecord } from "../types"

const ReviewWorkbenchModal = lazy(() => import("../causal/review-workbench").then((m) => ({ default: m.ReviewWorkbenchModal })))

export function CausalPaperCard({ paper, canExtract }: { paper: Paper; canExtract: boolean }) {
  const workId = paper.matchedWorkId
  const summary = useQuery<CausalPaperSummary>(workId ? "/causal/papers/" + encodeURIComponent(workId) + "/summary" : null)
  const causalStatusRes = useQuery<PaperCausalStatusInfo>("/causal/papers/status/" + encodeURIComponent(paper.paperId))
  const cInfo = causalStatusRes.data
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")
  const [loadingReview, setLoadingReview] = useState(false)
  const [reviewDraft, setReviewDraft] = useState<RunReviewDraft | null>(null)

  const canStart = canExtract && !paper.archived && paper.status === "PUBLISHED" && Boolean(workId)

  async function openReview() {
    if (!cInfo?.activeRunId) return
    setLoadingReview(true)
    setError("")
    try {
      const draft = await getRunReview(cInfo.activeRunId)
      setReviewDraft(draft)
    } catch (e) {
      setError(errorMessage(e))
    } finally {
      setLoadingReview(false)
    }
  }

  async function handleDirectExtract() {
    setBusy(true)
    setError("")
    try {
      await createManualExtraction([paper.paperId])
      causalStatusRes.reload()
      summary.reload()
    } catch (e) {
      setError(errorMessage(e))
    } finally {
      setBusy(false)
    }
  }

  const status = cInfo?.status ?? (canStart ? "NOT_EXTRACTED" : "PREREQUISITE_MISSING")

  return <section className="panel detail-card">
    <div className="detail-card-title">
      <Network size={16} strokeWidth={1.7} aria-hidden="true" />
      <h2>因果声明 (04 LLM因果抽取)</h2>
    </div>

    {error && <Notice error>{error}</Notice>}

    {status === "PREREQUISITE_MISSING" && (
      <p className="muted text-sm leading-relaxed">
        前置未完成：需先关联 OpenAlex 作品并完成全文解析发布，方可进行因果声明抽取。
      </p>
    )}

    {status === "NOT_EXTRACTED" && (
      <div>
        <p className="muted text-sm leading-relaxed mb-3">
          该论文已完成全文发布与书目关联，尚未进行 LLM 因果声明抽取。
        </p>
        <div className="card-actions">
          {canExtract && (
            <Button type="button" disabled={busy} onClick={handleDirectExtract}>
              <Sparkles size={14} aria-hidden="true" />抽取
            </Button>
          )}
        </div>
      </div>
    )}

    {status === "EXTRACTING" && (
      <div>
        <div className="mb-2">
          <StatusBadge tone="processing" label="LLM 抽取因果知识中..." pulse />
        </div>
        <p className="muted text-sm leading-relaxed">
          正在调用大模型进行因果声明抽取与分析，请稍候...
        </p>
      </div>
    )}

    {status === "PENDING_REVIEW" && (
      <div>
        <div className="mb-2">
          <StatusBadge tone="warning" label="抽取完成待人工审核" />
        </div>
        <p className="muted text-sm leading-relaxed mb-3">
          模型已完成阶段抽取，等待人工审核确认后入库。
        </p>
        <div className="card-actions">
          {canExtract && cInfo?.activeRunId && (
            <Button type="button" disabled={loadingReview} onClick={openReview}>
              {loadingReview ? "正在加载审核草稿…" : "打开审核表单"}
            </Button>
          )}
        </div>
      </div>
    )}

    {status === "FAILED" && (
      <div>
        <div className="mb-2">
          <StatusBadge tone="error" label="抽取失败" />
        </div>
        {cInfo?.causalLog && (
          <div className="log-box is-error mb-3">
            {cInfo.causalLog}
          </div>
        )}
        <div className="card-actions">
          {canExtract && (
            <Button type="button" disabled={busy} onClick={handleDirectExtract}>
              <RotateCcw size={14} aria-hidden="true" />重新抽取
            </Button>
          )}
        </div>
      </div>
    )}

    {status === "EXTRACTED_NO_CAUSAL" && (
      <div>
        <div className="mb-2">
          <StatusBadge tone="neutral" label="已抽取（无因果）" />
        </div>
        <p className="muted text-sm leading-relaxed mb-3">
          模型已完成抽取分析，未从该论文中提取出有效的因果声明。
        </p>
        <div className="card-actions">
          {canExtract && (
            <Button type="button" variant="outline" disabled={busy} onClick={handleDirectExtract}>
              <RotateCcw size={14} aria-hidden="true" />重新抽取
            </Button>
          )}
        </div>
      </div>
    )}

    {status === "EXTRACTED" && (
      <div>
        <div className="small-facts mb-3">
          <div><span>声明记录</span><strong className="tabular-nums">{summary.data?.claimRecordCount ?? cInfo?.claimCount ?? 0}</strong></div>
          <div><span>标准关系</span><strong className="tabular-nums">{summary.data?.standardClaimCount ?? 0}</strong></div>
          <div><span>变量数</span><strong className="tabular-nums">{summary.data?.variableCount ?? 0}</strong></div>
        </div>
        <div className="card-actions">
          {workId && (
            <Button asChild variant="outline">
              <a href={paperClaimsPath(workId)}><Network size={14} aria-hidden="true" />查看论文因果声明</a>
            </Button>
          )}
          {canExtract && (
            <Button type="button" variant="outline" disabled={busy} onClick={handleDirectExtract}>
              <RotateCcw size={14} aria-hidden="true" />重新抽取
            </Button>
          )}
        </div>
      </div>
    )}

    {reviewDraft && cInfo?.activeRunId && (
      <Suspense fallback={null}>
        <ReviewWorkbenchModal
          drafts={[reviewDraft]}
          onClose={() => setReviewDraft(null)}
          onSubmit={async (drafts) => {
            if (drafts[0]) {
              await publishRunReview(drafts[0].runId, drafts[0].claims)
              causalStatusRes.reload()
              summary.reload()
            }
          }}
        />
      </Suspense>
    )}
  </section>
}
