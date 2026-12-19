import type {
  JournalDetail, JournalDirectory, JournalFilterMode, JournalSort, JournalSummary, JournalYearStats,
} from "../types"

export function PipelineBar({ journal }: { journal: Pick<JournalSummary, "totalPapers" | "publishedCount" | "readyCount" | "unprocessedCount" | "failedCount" | "unsupportedCount"> }) {
  const total = Math.max(journal.totalPapers, 1)
  const segments = [
    { key: "published", count: journal.publishedCount, cls: "seg-published", label: "已发布全文" },
    { key: "ready", count: journal.readyCount, cls: "seg-ready", label: "历史待发布" },
    { key: "unprocessed", count: journal.unprocessedCount, cls: "seg-unprocessed", label: "待解析" },
    { key: "failed", count: journal.failedCount, cls: "seg-failed", label: "处理失败" },
    { key: "unsupported", count: journal.unsupportedCount, cls: "seg-unsupported", label: "暂不支持" },
  ].filter((segment) => segment.count > 0)
  const summary = segments.map((s) => `${s.label} ${s.count}`).join(" · ")
  return <div className="pipeline-bar" role="img" aria-label={summary || "暂无数据"} title={summary}>
    {segments.map((segment) => (
      <span key={segment.key} className={"pipeline-seg " + segment.cls}
        style={{ width: `${(segment.count / total) * 100}%` }} />
    ))}
  </div>
}

export function CausalPipelineBar({ journal }: {
  journal: Pick<JournalSummary, "totalPapers" | "causalExtractedCount" | "causalNoCausalCount" | "causalPendingReviewCount" | "causalExtractingCount" | "causalFailedCount" | "causalNotExtractedCount">
}) {
  const total = Math.max(journal.totalPapers, 1)
  const segments = [
    { key: "extracted", count: journal.causalExtractedCount, cls: "seg-causal-extracted", label: "已抽取（有因果）" },
    { key: "noCausal", count: journal.causalNoCausalCount, cls: "seg-causal-none", label: "已抽取（无因果）" },
    { key: "pendingReview", count: journal.causalPendingReviewCount, cls: "seg-ready", label: "待审核" },
    { key: "extracting", count: journal.causalExtractingCount, cls: "seg-matched", label: "抽取中" },
    { key: "failed", count: journal.causalFailedCount, cls: "seg-failed", label: "抽取失败" },
    { key: "notExtracted", count: journal.causalNotExtractedCount, cls: "seg-unprocessed", label: "未抽取（可抽取）" },
  ].filter((segment) => segment.count > 0)
  const summary = segments.map((s) => `${s.label} ${s.count}`).join(" · ")
  return <div className="pipeline-bar" role="img" aria-label={summary || "暂无因果抽取数据"} title={summary || "前置未完成"}>
    {segments.map((segment) => (
      <span key={segment.key} className={"pipeline-seg " + segment.cls}
        style={{ width: `${(segment.count / total) * 100}%` }} />
    ))}
  </div>
}

export function pct(part: number, total: number) {
  return total > 0 ? Math.round((part / total) * 100) : 0
}
