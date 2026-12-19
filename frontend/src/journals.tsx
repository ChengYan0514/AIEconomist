import { ArrowRight, LayoutGrid, List, Search } from "lucide-react"
import { useEffect, useState, type FormEvent } from "react"
import { params, useQuery } from "./api"
import { Empty, Loading, Notice, Pagination, TableDensityControl, useTableDensity } from "./components/shared"
import { Button } from "./components/ui/button"
import { SectionHeader } from "./components/workspace"
import { navigate, useLocation } from "./router"
import type {
  JournalDetail, JournalDirectory, JournalFilterMode, JournalSort, JournalSummary, JournalYearStats,
} from "./types"

import { JournalCard, yearLabel } from "./journals/journal-card"
import { JournalDrawer } from "./journals/journal-drawer"
import { CausalPipelineBar, PipelineBar, pct } from "./journals/pipeline-bars"

const size = 18

const filterOptions: { value: JournalFilterMode; label: string }[] = [
  { value: "ALL", label: "全部期刊" },
  { value: "HAS_FAILED", label: "存在失败" },
  { value: "HAS_PENDING", label: "有待处理" },
  { value: "ALL_PUBLISHED", label: "已全部发布" },
]

const sortOptions: { value: JournalSort; label: string }[] = [
  { value: "PAPERS_DESC", label: "按论文数从高到低" },
  { value: "PUBLISHED_RATE_DESC", label: "按全文发布率最高" },
  { value: "CAUSAL_RATE_DESC", label: "按因果抽取率最高" },
  { value: "FAILED_DESC", label: "按失败数优先" },
  { value: "PENDING_DESC", label: "按待处理积压优先" },
  { value: "UPDATED_DESC", label: "按最近更新" },
  { value: "NAME_ASC", label: "按期刊名称 A–Z" },
]

export function Journals() {
  const loc = useLocation()
  const [draft, setDraft] = useState("")
  const [q, setQ] = useState("")
  const [mode, setMode] = useState<JournalFilterMode>("ALL")
  const [sort, setSort] = useState<JournalSort>("PAPERS_DESC")
  const [view, setView] = useState<"cards" | "table">("cards")
  const [density, setDensity] = useTableDensity()
  const [page, setPage] = useState(0)
  const [inspecting, setInspecting] = useState<string | null>(() => new URLSearchParams(loc.search).get("journal"))

  useEffect(() => {
    const fromUrl = new URLSearchParams(loc.search).get("journal")
    if (fromUrl) setInspecting(fromUrl)
  }, [loc.search])

  const query = "/journals" + params({ q, filter: mode === "ALL" ? undefined : mode, sort, page, size })
  const result = useQuery<JournalDirectory>(query)
  const items = result.data?.items ?? []
  const summary = result.data?.summary

  function submitSearch(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setQ(draft.trim())
    setPage(0)
  }

  function openInspector(sourceId: string) {
    setInspecting(sourceId)
    const next = new URLSearchParams(window.location.search)
    next.set("journal", sourceId)
    navigate("/journals?" + next.toString(), { replace: true })
  }

  function closeInspector() {
    setInspecting(null)
    const next = new URLSearchParams(window.location.search)
    next.delete("journal")
    navigate("/journals" + (next.size ? "?" + next.toString() : ""), { replace: true })
  }

  const publishedPct = summary ? pct(summary.publishedPapers, summary.totalPapers) : 0
  const matchedPct = summary ? pct(summary.matchedPapers, summary.totalPapers) : 0
  const causalCompleted = summary ? summary.causalExtractedPapers + summary.causalNoCausalPapers : 0
  const causalPct = summary ? pct(causalCompleted, summary.totalPapers) : 0
  const yearSpan = summary?.yearMin && summary?.yearMax
    ? (summary.yearMin === summary.yearMax ? `${summary.yearMin} 年` : `${summary.yearMin}–${summary.yearMax} 年`)
    : "年份未登记"

  return <>
    <SectionHeader
      title="期刊目录"
      description="按出版来源总览论文库收录范围、年度覆盖、全文发布完成度、OpenAlex 关联与因果知识抽取进度。"
      actions={<Button asChild variant="outline"><a href="/papers">进入全部论文库<ArrowRight size={15} aria-hidden="true" /></a></Button>}
    />

    {summary && <section className="panel journal-overview-strip" aria-label="全库期刊统计概览">
      <div className="journal-kpi">
        <span className="journal-kpi-label">已收录期刊</span>
        <strong className="journal-kpi-value">{summary.totalJournals.toLocaleString()}</strong>
        <span className="journal-kpi-sub">{yearSpan}</span>
      </div>
      <div className="journal-kpi">
        <span className="journal-kpi-label">未归档论文</span>
        <strong className="journal-kpi-value">{summary.totalPapers.toLocaleString()}</strong>
        <span className="journal-kpi-sub" data-alert={summary.failedPapers > 0 ? "true" : undefined}>
          {summary.failedPapers > 0 ? `${summary.failedPapers.toLocaleString()} 篇处理失败` : "无处理失败积压"}
        </span>
      </div>
      <div className="journal-kpi">
        <span className="journal-kpi-label">全文发布率</span>
        <strong className="journal-kpi-value">{publishedPct}%</strong>
        <div className="mini-meter" aria-hidden="true"><span className="mini-meter-fill is-green" style={{ width: publishedPct + "%" }} /></div>
        <span className="journal-kpi-sub">{summary.publishedPapers.toLocaleString()} / {summary.totalPapers.toLocaleString()} 篇</span>
      </div>
      <div className="journal-kpi">
        <span className="journal-kpi-label">OpenAlex 覆盖率</span>
        <strong className="journal-kpi-value">{matchedPct}%</strong>
        <div className="mini-meter" aria-hidden="true"><span className="mini-meter-fill is-blue" style={{ width: matchedPct + "%" }} /></div>
        <span className="journal-kpi-sub">{summary.matchedPapers.toLocaleString()} / {summary.totalPapers.toLocaleString()} 篇</span>
      </div>
      <div className="journal-kpi">
        <span className="journal-kpi-label">因果抽取完成率</span>
        <strong className="journal-kpi-value">{causalPct}%</strong>
        <div className="mini-meter" aria-hidden="true"><span className="mini-meter-fill is-teal" style={{ width: causalPct + "%" }} /></div>
        <span className="journal-kpi-sub" data-alert={summary.causalFailedPapers > 0 ? "true" : undefined}>
          {causalCompleted.toLocaleString()} 篇完成 · {summary.causalClaims.toLocaleString()} 条主张
          {summary.causalPendingReviewPapers > 0 ? ` · ${summary.causalPendingReviewPapers} 待审` : ""}
          {summary.causalFailedPapers > 0 ? ` · ${summary.causalFailedPapers} 失败` : ""}
        </span>
      </div>
    </section>}

    <div className="panel filter-deck journal-controls">
      <form className="journal-search-row" onSubmit={submitSearch}>
        <label className="search-box">
          <Search size={16} aria-hidden="true" />
          <input className="field" type="search" value={draft} aria-label="搜索期刊"
            placeholder="搜索期刊名称或 OpenAlex 来源 ID（如 S23254222）"
            onChange={(event) => setDraft(event.target.value)} />
        </label>
        <select className="field journal-sort" aria-label="排序方式" value={sort}
          onChange={(event) => { setSort(event.target.value as JournalSort); setPage(0) }}>
          {sortOptions.map((option) => <option key={option.value} value={option.value}>{option.label}</option>)}
        </select>
        <Button type="submit" variant="outline">查询</Button>
        {q && <Button type="button" variant="ghost" onClick={() => { setDraft(""); setQ(""); setPage(0) }}>重置</Button>}
      </form>
      <div className="journal-subcontrols">
        <div className="pill-filter-group" role="group" aria-label="按健康度筛选期刊">
          {filterOptions.map((option) => (
            <button key={option.value} type="button" className="filter-pill" aria-pressed={mode === option.value}
              onClick={() => { setMode(option.value); setPage(0) }}>{option.label}</button>
          ))}
        </div>
        <div className="panel-bar-tools">
          {view === "table" && <TableDensityControl value={density} onChange={setDensity} />}
          <div className="panel-tabs" role="group" aria-label="期刊目录视图">
            <button type="button" aria-pressed={view === "cards"} onClick={() => setView("cards")}><LayoutGrid size={14} aria-hidden="true" />卡片</button>
            <button type="button" aria-pressed={view === "table"} onClick={() => setView("table")}><List size={14} aria-hidden="true" />列表</button>
          </div>
        </div>
      </div>
    </div>

    {result.error ? <section className="panel p-5">
      <Notice error>{result.error.message}</Notice>
      <Button className="mt-3" variant="outline" onClick={result.reload}>重新加载</Button>
    </section> : result.loading && !items.length ? <section className="panel"><Loading label="正在聚合期刊数据…" /></section> :
      items.length === 0 ? <section className="panel">
        <Empty title="没有符合条件的期刊">调整搜索词或筛选状态，或先向论文库导入文献原件。</Empty>
      </section> : view === "cards" ? <>
        <div className="journal-grid" role="region" aria-label="期刊目录卡片">
          {items.map((journal) => <JournalCard key={journal.sourceId} journal={journal}
            selected={inspecting === journal.sourceId} onOpen={() => openInspector(journal.sourceId)} />)}
        </div>
        {result.data && <div className="panel mt-4"><Pagination page={page} size={size} total={result.data.total} change={setPage} /></div>}
      </> : <section className="panel">
        <div className="table-scroll" tabIndex={0} role="region" aria-label="期刊目录表格">
          <table className="data-table journal-table" data-density={density}>
            <thead><tr>
              <th scope="col">出版来源</th><th scope="col">年份跨度</th><th scope="col">论文数</th>
              <th scope="col">全文发布进度</th><th scope="col">OpenAlex 关联</th><th scope="col">因果抽取进度</th><th scope="col">操作</th>
            </tr></thead>
            <tbody>{items.map((journal) => {
              const pubPct = pct(journal.publishedCount, journal.totalPapers)
              const matchPct = pct(journal.matchedCount, journal.totalPapers)
              const causalDone = journal.causalExtractedCount + journal.causalNoCausalCount
              const causalPctVal = pct(causalDone, journal.totalPapers)
              return <tr key={journal.sourceId} className={inspecting === journal.sourceId ? "row-selected" : ""}>
                <td className="title-cell">
                  <button type="button" className="journal-name-button" onClick={() => openInspector(journal.sourceId)}>{journal.name}</button>
                  <small className="mono">{journal.sourceId}</small>
                </td>
                <td className="year-cell">{yearLabel(journal.yearMin, journal.yearMax)}</td>
                <td className="tabular-nums font-medium">{journal.totalPapers.toLocaleString()}</td>
                <td className="journal-pipeline-cell">
                  <PipelineBar journal={journal} />
                  <small className="journal-bar-caption">
                    已发布 {pubPct}%{journal.failedCount > 0 && <> · <span className="text-danger">{journal.failedCount} 失败</span></>}
                    {journal.readyCount + journal.unprocessedCount > 0 && <> · {journal.readyCount + journal.unprocessedCount} 待处理</>}
                  </small>
                </td>
                <td className="journal-openalex-cell">
                  <div className="mini-meter" aria-hidden="true"><span className="mini-meter-fill is-blue" style={{ width: matchPct + "%" }} /></div>
                  <small className="journal-bar-caption tabular-nums">
                    {matchPct}% · {journal.matchedCount.toLocaleString()} / {journal.totalPapers.toLocaleString()}
                  </small>
                </td>
                <td className="journal-pipeline-cell">
                  <CausalPipelineBar journal={journal} />
                  <small className="journal-bar-caption tabular-nums">
                    已抽取 {causalPctVal}%（{journal.causalExtractedCount.toLocaleString()} 有因果）
                    {journal.causalPendingReviewCount > 0 && <> · {journal.causalPendingReviewCount} 待审</>}
                    {journal.causalFailedCount > 0 && <> · <span className="text-danger">{journal.causalFailedCount} 失败</span></>}
                  </small>
                </td>
                <td><div className="row-actions">
                  <Button type="button" variant="ghost" size="sm" onClick={() => openInspector(journal.sourceId)}>详情</Button>
                  <Button asChild variant="ghost" size="sm"><a href={"/papers" + params({ sourceId: journal.sourceId })}>论文</a></Button>
                </div></td>
              </tr>
            })}</tbody>
          </table>
        </div>
        {result.data && <Pagination page={page} size={size} total={result.data.total} change={setPage} />}
      </section>}

    {inspecting && <JournalDrawer sourceId={inspecting} onClose={closeInspector} />}
  </>
}
