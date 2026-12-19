import { BookMarked } from "lucide-react"
import { useState } from "react"
import { params } from "../api"
import type {
  JournalDetail, JournalDirectory, JournalFilterMode, JournalSort, JournalSummary, JournalYearStats,
} from "../types"

export function YearHistogram({ sourceId, years, onSelectYear }: { sourceId: string; years: JournalYearStats[]; onSelectYear: () => void }) {
  const [hovered, setHovered] = useState<JournalYearStats | null>(null)
  if (years.length === 0) {
    return <div className="info-box"><BookMarked size={15} aria-hidden="true" /><span>该期刊暂无带年份登记的论文。</span></div>
  }
  const maxTotal = Math.max(...years.map((y) => y.total), 1)
  const focus = hovered ?? years[years.length - 1]

  return <div className="year-chart-box">
    <div className="year-chart-readout">
      <strong className="tabular-nums">{focus.year} 年</strong>
      <span className="tabular-nums">
        共 {focus.total} 篇 · 已发布 {focus.published} · 待处理 {focus.ready + focus.unprocessed}
        {focus.failed > 0 && <> · <span className="text-danger">失败 {focus.failed}</span></>} · OpenAlex 关联 {focus.matched}
      </span>
    </div>
    <div className="year-chart-bars" role="list" aria-label="按发表年份分布">
      {years.map((item) => {
        const totalHeight = Math.max(8, Math.round((item.total / maxTotal) * 100))
        const pubPct = (item.published / Math.max(item.total, 1)) * 100
        const readyPct = (item.ready / Math.max(item.total, 1)) * 100
        const failedPct = (item.failed / Math.max(item.total, 1)) * 100
        const restPct = Math.max(0, 100 - pubPct - readyPct - failedPct)
        const isActive = focus.year === item.year
        return <a
          key={item.year}
          role="listitem"
          href={"/papers" + params({ sourceId, yearFrom: item.year, yearTo: item.year })}
          className={"year-bar-col" + (isActive ? " is-active" : "")}
          aria-label={`${item.year} 年共 ${item.total} 篇，已发布 ${item.published} 篇`}
          onMouseEnter={() => setHovered(item)}
          onFocus={() => setHovered(item)}
          onClick={onSelectYear}
        >
          <span className="year-bar-track">
            <span className="year-bar-stack" style={{ height: totalHeight + "%" }}>
              {failedPct > 0 && <span className="pipeline-seg seg-failed" style={{ height: failedPct + "%" }} />}
              {restPct > 0 && <span className="pipeline-seg seg-unprocessed" style={{ height: restPct + "%" }} />}
              {readyPct > 0 && <span className="pipeline-seg seg-ready" style={{ height: readyPct + "%" }} />}
              {pubPct > 0 && <span className="pipeline-seg seg-published" style={{ height: pubPct + "%" }} />}
            </span>
          </span>
          <span className="year-bar-label">{String(item.year).slice(-2)}</span>
        </a>
      })}
    </div>
  </div>
}
