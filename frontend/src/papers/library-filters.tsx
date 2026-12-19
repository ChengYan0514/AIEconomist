import { Search, SlidersHorizontal, X } from "lucide-react"
import { useEffect, useState, type FormEvent } from "react"
import { params } from "../api"
import { Notice, SourceField, paperLabels } from "../components/shared"
import { Button } from "../components/ui/button"
import { navigate, useLocation } from "../router"
import type { PaperStatus } from "../types"
import { CAUSAL_STATUS_LABELS } from "./causal-status"
import { vectorLabels, type VectorStatus } from "./vector"

const initial = { q: "", sourceId: "", yearFrom: "", yearTo: "", status: "", causalStatus: "", vectorStatus: "" }
type FilterState = typeof initial

function parseUrl(search: string): { filter: FilterState; archived: boolean } {
  const sp = new URLSearchParams(search)
  const rawStatus = sp.get("status") ?? ""
  const rawCausal = sp.get("causalStatus") ?? ""
  const rawVector = sp.get("vectorStatus") ?? ""
  return {
    filter: {
      q: sp.get("q") ?? "",
      sourceId: sp.get("sourceId") ?? "",
      yearFrom: sp.get("yearFrom") ?? "",
      yearTo: sp.get("yearTo") ?? "",
      status: Object.hasOwn(paperLabels, rawStatus) ? rawStatus : "",
      causalStatus: Object.hasOwn(CAUSAL_STATUS_LABELS, rawCausal) ? rawCausal : "",
      vectorStatus: Object.hasOwn(vectorLabels, rawVector) ? rawVector : "",
    },
    archived: sp.get("archived") === "true",
  }
}

export function useLibraryFilters(clearSelection: () => void) {
  const { search } = useLocation()
  const [initialState] = useState(() => parseUrl(search))
  const [filter, setFilter] = useState<FilterState>(initialState.filter)
  const [draft, setDraft] = useState<FilterState>(initialState.filter)
  const [archived, setArchived] = useState(initialState.archived)
  const [showMoreFilters, setShowMoreFilters] = useState(
    () => Boolean(initialState.filter.sourceId || initialState.filter.yearFrom || initialState.filter.yearTo),
  )
  const [page, setPage] = useState(0)

  useEffect(() => {
    const parsed = parseUrl(search)
    setFilter(parsed.filter)
    setDraft(parsed.filter)
    setArchived(parsed.archived)
    if (parsed.filter.sourceId || parsed.filter.yearFrom || parsed.filter.yearTo) {
      setShowMoreFilters(true)
    }
    setPage(0)
    clearSelection()
  }, [search, clearSelection])

  function syncUrl(nextFilter: FilterState, nextArchived: boolean) {
    const search = params({
      q: nextFilter.q || undefined,
      sourceId: nextFilter.sourceId || undefined,
      yearFrom: nextFilter.yearFrom || undefined,
      yearTo: nextFilter.yearTo || undefined,
      status: nextFilter.status || undefined,
      causalStatus: nextFilter.causalStatus || undefined,
      vectorStatus: nextFilter.vectorStatus || undefined,
      archived: nextArchived ? "true" : undefined,
    })
    const target = "/papers" + search
    if (target !== window.location.pathname + window.location.search) {
      navigate(target, { replace: true })
    }
  }

  function applyFilter(next: FilterState, nextArchived = archived) {
    syncUrl(next, nextArchived)
    setPage(0)
    clearSelection()
    setFilter(next)
    setDraft(next)
    setArchived(nextArchived)
  }

  function switchArchive(value: boolean) {
    syncUrl(filter, value)
    setArchived(value)
    setPage(0)
    clearSelection()
  }

  function update(key: keyof FilterState, value: string) {
    setDraft((old) => ({ ...old, [key]: value }))
  }


  return { filter, draft, archived, page, showMoreFilters, setPage, setShowMoreFilters, applyFilter, switchArchive, update }
}

export function LibraryFilters({ state }: { state: ReturnType<typeof useLibraryFilters> }) {
  const { filter, draft, archived, showMoreFilters, setShowMoreFilters, applyFilter, switchArchive, update } = state
  function apply(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    applyFilter(draft)
  }

  const secondaryCount = Number(Boolean(draft.sourceId)) + Number(Boolean(draft.yearFrom || draft.yearTo))

  const activeChips: { key: string; label: string; clear: () => void }[] = []
  if (filter.q) activeChips.push({ key: "q", label: `关键词：${filter.q}`, clear: () => applyFilter({ ...filter, q: "" }) })
  if (filter.sourceId) activeChips.push({ key: "source", label: `出版来源：${filter.sourceId}`, clear: () => applyFilter({ ...filter, sourceId: "" }) })
  if (filter.yearFrom || filter.yearTo) {
    const label = filter.yearFrom && filter.yearTo ? `年份：${filter.yearFrom}–${filter.yearTo}` :
      filter.yearFrom ? `年份：${filter.yearFrom} 起` : `年份：截至 ${filter.yearTo}`
    activeChips.push({ key: "year", label, clear: () => applyFilter({ ...filter, yearFrom: "", yearTo: "" }) })
  }
  if (filter.status) {
    const statusLabel = paperLabels[filter.status as PaperStatus]?.[0] ?? filter.status
    activeChips.push({ key: "status", label: `状态：${statusLabel}`, clear: () => applyFilter({ ...filter, status: "" }) })
  }
  if (filter.causalStatus) {
    const causalLabel = CAUSAL_STATUS_LABELS[filter.causalStatus]?.[0] ?? filter.causalStatus
    activeChips.push({ key: "causalStatus", label: `因果抽取状态：${causalLabel}`, clear: () => applyFilter({ ...filter, causalStatus: "" }) })
  }

  if (filter.vectorStatus) activeChips.push({ key: "vectorStatus",
    label: `向量状态：${vectorLabels[filter.vectorStatus as VectorStatus][0]}`,
    clear: () => applyFilter({ ...filter, vectorStatus: "" }) })


  return <>
    <form className="panel filter-deck" onSubmit={apply}>
      <div className="filter-bar">
        <label className="search-box">
          <Search size={15} aria-hidden="true" />
          <input className="field" type="search" value={draft.q} placeholder="搜索标题、作者、DOI 或论文 ID" aria-label="搜索论文" onChange={(e) => update("q", e.target.value)} />
        </label>
        <select className="field" aria-label="处理状态" value={draft.status} onChange={(e) => update("status", e.target.value)}>
          <option value="">全文状态</option>
          <option value="PUBLISHED">已发布全文</option>
          {(archived || draft.status === "READY" || filter.status === "READY") && <option value="READY">历史待发布</option>}
          <option value="UNPROCESSED">待解析</option>
          <option value="FAILED">处理失败</option>
          <option value="UNSUPPORTED">格式暂不支持</option>
        </select>
        <select className="field" aria-label="因果抽取状态" value={draft.causalStatus} onChange={(e) => update("causalStatus", e.target.value)}>
          <option value="">因果抽取状态</option>
          <option value="NOT_EXTRACTED">未抽取</option>
          <option value="EXTRACTED">已抽取（有因果）</option>
          <option value="EXTRACTED_NO_CAUSAL">已抽取（无因果）</option>
          <option value="FAILED">抽取失败</option>
          <option value="PREREQUISITE_MISSING">前置未完成</option>
          <option value="EXTRACTING">抽取中</option>
          <option value="PENDING_REVIEW">待审核</option>
        </select>
        <select className="field" aria-label="向量状态" value={draft.vectorStatus} onChange={(event) => update("vectorStatus", event.target.value)}>
          <option value="">向量状态</option>
          {Object.entries(vectorLabels).map(([status, [label]]) => <option key={status} value={status}>{label}</option>)}
        </select>
        <div className="filter-actions">
          <Button type="button" variant="ghost" size="sm" aria-expanded={showMoreFilters} onClick={() => setShowMoreFilters((v) => !v)}>
            <SlidersHorizontal size={14} aria-hidden="true" />
            更多筛选
            {secondaryCount > 0 && <span className="filter-more-count">{secondaryCount}</span>}
          </Button>
          <Button type="submit" variant="outline">查询</Button>
          {activeChips.length > 0 && <Button type="button" variant="ghost" onClick={() => applyFilter(initial)}>重置</Button>}
        </div>
      </div>

      {showMoreFilters && <div className="filter-bar-secondary">
        <label><span className="sr-only">出版来源</span><SourceField value={draft.sourceId} change={(value) => update("sourceId", value)} placeholder="出版来源（名称或 OpenAlex 来源 ID）" /></label>
        <div className="year-filter">
          <input className="field" type="number" min={1000} max={9999} aria-label="起始年份" placeholder="起始年" value={draft.yearFrom} onChange={(e) => update("yearFrom", e.target.value)} />
          <span aria-hidden="true">–</span>
          <input className="field" type="number" min={1000} max={9999} aria-label="结束年份" placeholder="结束年" value={draft.yearTo} onChange={(e) => update("yearTo", e.target.value)} />
        </div>
      </div>}
    </form>

    {activeChips.length > 0 && <div className="active-filters" aria-label="当前生效筛选">
      {activeChips.map((chip) => (
        <span key={chip.key} className="active-filter-chip">
          <span>{chip.label}</span>
          <button type="button" aria-label={"移除" + chip.label} onClick={chip.clear}><X size={12} aria-hidden="true" /></button>
        </span>
      ))}
    </div>}

    {!archived && filter.status === "READY" && (
      <div className="mb-3">
        <Notice>
          <div className="flex flex-wrap items-center justify-between gap-2">
            <span>系统已切换为「解析即发布」，未归档论文不再停留在待发布状态。历史归档中的待发布记录可在「归档」视图查看。</span>
            <span className="flex flex-wrap gap-2">
              <Button type="button" variant="outline" size="sm" onClick={() => applyFilter({ ...filter, status: "" })}>清空状态筛选</Button>
              <Button type="button" variant="outline" size="sm" onClick={() => switchArchive(true)}>查看归档</Button>
            </span>
          </div>
        </Notice>
      </div>
    )}


  </>
}
