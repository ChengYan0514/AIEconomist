import { ArrowUpRight, Sparkles } from "lucide-react"
import { params } from "../api"
import type {
  JournalDetail, JournalDirectory, JournalFilterMode, JournalSort, JournalSummary, JournalYearStats,
} from "../types"

import { CausalPipelineBar, PipelineBar, pct } from "./pipeline-bars"

export function JournalCard({ journal, selected, onOpen }: { journal: JournalSummary; selected: boolean; onOpen: () => void }) {
  const pubPct = pct(journal.publishedCount, journal.totalPapers)
  const matchPct = pct(journal.matchedCount, journal.totalPapers)
  const causalDone = journal.causalExtractedCount + journal.causalNoCausalCount
  const causalPctVal = pct(causalDone, journal.totalPapers)
  const pending = journal.readyCount + journal.unprocessedCount
  const causalActive = journal.causalExtractingCount + journal.causalPendingReviewCount

  return <article className={"panel journal-card" + (selected ? " is-selected" : "")}>
    <div className="journal-card-head">
      <div className="min-w-0">
        <h2 className="journal-card-title">
          <button type="button" onClick={onOpen}>{journal.name}</button>
        </h2>
        <div className="journal-card-meta">
          <span className="mono">{journal.sourceId}</span>
          <span aria-hidden="true">·</span>
          <span className="tabular-nums">{yearLabel(journal.yearMin, journal.yearMax)}</span>
        </div>
      </div>
      <div className="journal-card-total">
        <strong>{journal.totalPapers.toLocaleString()}</strong>
        <span>篇</span>
      </div>
    </div>

    <div className="journal-progress-stack">
      <div className="journal-card-bars">
        <div className="journal-metric-row">
          <span>全文发布进度</span>
          <strong className="tabular-nums">{pubPct}%</strong>
        </div>
        <PipelineBar journal={journal} />
        <div className="journal-stage-tags">
          <span className="stage-dot-label is-green">已发布 {journal.publishedCount.toLocaleString()}</span>
          {journal.readyCount > 0 && <span className="stage-dot-label is-amber">历史待发布 {journal.readyCount.toLocaleString()}</span>}
          {journal.unprocessedCount > 0 && <span className="stage-dot-label is-neutral">待解析 {journal.unprocessedCount.toLocaleString()}</span>}
          {journal.failedCount > 0 && <span className="stage-dot-label is-red">失败 {journal.failedCount.toLocaleString()}</span>}
          {pending === 0 && journal.failedCount === 0 && journal.publishedCount === journal.totalPapers &&
            <span className="stage-dot-label is-green">全部就绪</span>}
        </div>
      </div>

      <div className="journal-card-bars">
        <div className="journal-metric-row">
          <span>OpenAlex 关联进度</span>
          <strong className="tabular-nums">{matchPct}% <span className="muted font-normal">({journal.matchedCount.toLocaleString()}/{journal.totalPapers.toLocaleString()})</span></strong>
        </div>
        <div className="pipeline-bar" role="img" aria-label={`OpenAlex 已关联 ${journal.matchedCount} / ${journal.totalPapers} 篇`}>
          {journal.matchedCount > 0 && <span className="pipeline-seg seg-matched" style={{ width: `${(journal.matchedCount / Math.max(journal.totalPapers, 1)) * 100}%` }} />}
        </div>
      </div>

      <div className="journal-card-bars">
        <div className="journal-metric-row">
          <span>因果抽取进度</span>
          <strong className="tabular-nums">{causalPctVal}%</strong>
        </div>
        <CausalPipelineBar journal={journal} />
        <div className="journal-stage-tags">
          <span className="stage-dot-label is-teal">有因果 {journal.causalExtractedCount.toLocaleString()}</span>
          {journal.causalNoCausalCount > 0 && <span className="stage-dot-label is-slate">无因果 {journal.causalNoCausalCount.toLocaleString()}</span>}
          {journal.causalPendingReviewCount > 0 && <span className="stage-dot-label is-amber">待审核 {journal.causalPendingReviewCount.toLocaleString()}</span>}
          {journal.causalExtractingCount > 0 && <span className="stage-dot-label is-blue">抽取中 {journal.causalExtractingCount.toLocaleString()}</span>}
          {journal.causalFailedCount > 0 && <span className="stage-dot-label is-red">失败 {journal.causalFailedCount.toLocaleString()}</span>}
          {journal.causalNotExtractedCount > 0 && <span className="stage-dot-label is-neutral">待抽取 {journal.causalNotExtractedCount.toLocaleString()}</span>}
          {causalDone === 0 && causalActive === 0 && journal.causalFailedCount === 0 && journal.causalNotExtractedCount === 0 &&
            <span className="stage-dot-label is-neutral">前置未完成</span>}
        </div>
      </div>
    </div>

    <div className="journal-card-footer">
      <div className="journal-openalex-stat">
        <Sparkles size={13} aria-hidden="true" />
        <span>因果主张 <strong className="tabular-nums">{journal.causalClaimCount.toLocaleString()}</strong> 条</span>
      </div>
      <div className="journal-card-links">
        <button type="button" className="inline-link text-sm" onClick={onOpen}>数据详情</button>
        <a className="inline-link text-sm" href={"/papers" + params({ sourceId: journal.sourceId })}>
          论文<ArrowUpRight size={13} aria-hidden="true" />
        </a>
      </div>
    </div>
  </article>
}

export function yearLabel(min: number | null, max: number | null) {
  if (!min && !max) return "—"
  if (min === max) return String(min)
  return `${min ?? "?"}–${max ?? "?"}`
}
