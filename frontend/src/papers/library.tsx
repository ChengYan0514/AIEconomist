import { Archive, BookOpenCheck, Database, Plus, Search, Upload, Workflow } from "lucide-react"
import { useState } from "react"
import { paperPath, params, useQuery } from "../api"
import { Empty, Modal, Notice, Pagination, TableDensityControl, TableSkeleton, useTableDensity } from "../components/shared"
import { Button } from "../components/ui/button"
import { PageHeader } from "../components/workspace"
import { usePermissions } from "../permissions"
import { navigate } from "../router"
import type { Page, Paper } from "../types"
import { PaperCsvExport } from "./export"
import { ArchiveUpload, MetadataForm, ProcessPapers } from "./forms"
import { LibraryExtractionConfirmation, useLibraryCausalExtraction } from "./library-causal-extraction"
import { LibraryFilters, useLibraryFilters } from "./library-filters"
import { LibrarySelectionActions, usePaperSelection } from "./library-selection"
import { LibraryTable } from "./library-table"
import { PaperQuickDrawer } from "./quick-drawer"
import { VectorOverview, VectorSearch } from "./vector"

const size = 20

export function Library() {
  const { can, canJob, canProcess } = usePermissions()
  const canWrite = can("PAPER_WRITE")
  const canCausalExtract = can("CAUSAL_EXTRACT")

  const { selected, clearSelection, togglePaper, togglePage } = usePaperSelection()
  const filters = useLibraryFilters(clearSelection)
  const { filter, archived, page, setPage, switchArchive } = filters
  const canSelect = !archived && (canProcess || canCausalExtract)
  const [dialog, setDialog] = useState<"upload" | "archive" | "process" | "confirm-causal" | "vector-overview" | "vector-search" | null>(null)
  const [previewPaper, setPreviewPaper] = useState<Paper | null>(null)
  const [density, setDensity] = useTableDensity()

  const query = params({ q: filter.q, sourceId: filter.sourceId, yearFrom: filter.yearFrom,
    yearTo: filter.yearTo, status: filter.status, causalStatus: filter.causalStatus, archived })
  const result = useQuery<Page<Paper>>("/papers" + params({ ...filter, archived, page, size }))
  const rows = result.data?.items ?? []

  const extraction = useLibraryCausalExtraction(result.data, selected, clearSelection)
  const { causalLaunchNotice, extractingDirectly, resolveCausalStatus } = extraction
  const selectedIds = [...selected.keys()]
  const hasFilters = Object.values(filter).some(Boolean)
  const closeDialog = () => setDialog(null)

  return <>
    <PageHeader title="论文库" description="按书目、出版来源、发表年份与全文阶段检索典藏文献，点击行即可侧滑预览详情并支持批量处理。" actions={<>
      <Button type="button" variant="outline" onClick={() => setDialog("vector-overview")}><Database size={15} aria-hidden="true" />向量概览</Button>
      {can("CONTENT_READ") && <Button type="button" variant="outline" onClick={() => setDialog("vector-search")}><Search size={15} aria-hidden="true" />试搜正文</Button>}
      {can("PAPER_CSV_EXPORT") && <PaperCsvExport query={query} />}
      {canWrite && <Button type="button" variant="outline" onClick={() => setDialog("upload")}><Plus size={15} aria-hidden="true" />上传单篇</Button>}
      {canJob("ORIGINAL_IMPORT") && <Button type="button" onClick={() => setDialog("archive")}><Upload size={15} aria-hidden="true" />批量导入</Button>}
    </>} />


    <LibraryFilters state={filters} />
    {causalLaunchNotice && (
      <div className="mb-3">
        <Notice>{causalLaunchNotice}</Notice>
      </div>
    )}

    <section className="panel library-panel">
      <div className="panel-bar library-bar">
        <div className="panel-tabs" role="group" aria-label="论文库视图">
          <button type="button" aria-pressed={!archived} onClick={() => switchArchive(false)}><BookOpenCheck size={14} aria-hidden="true" />论文列表</button>
          <button type="button" aria-pressed={archived} onClick={() => switchArchive(true)}><Archive size={14} aria-hidden="true" />归档</button>
        </div>
        <div className="panel-bar-tools">
          <TableDensityControl value={density} onChange={setDensity} />
          {canProcess && !archived && selected.size === 0 && (
            <Button type="button" variant="outline" size="sm" onClick={() => setDialog("process")}>
              <Workflow size={14} aria-hidden="true" />批量处理
            </Button>
          )}
        </div>
      </div>


      {canSelect && selected.size > 0 && <LibrarySelectionActions
        ids={selectedIds}
        clearSelection={clearSelection}
        onProcess={() => setDialog("process")}
        onExtract={() => setDialog("confirm-causal")}
        extracting={extractingDirectly}
      />}

      {result.error ? (
        <div className="p-5">
          <Notice error>{result.error.message}</Notice>
          <Button className="mt-3" variant="outline" onClick={result.reload}>重新加载</Button>
        </div>
      ) : result.loading && !rows.length ? (
        <TableSkeleton rows={7} label="正在加载论文列表…" />
      ) : !rows.length ? (
        <Empty
          variant={hasFilters ? "search" : "empty"}
          title={archived ? "没有归档论文" : "没有找到论文"}
        >
          {canJob("ORIGINAL_IMPORT") ? "调整筛选条件，或通过批量导入添加原件。" : "调整筛选条件后重试。"}
        </Empty>
      ) : (

        <LibraryTable rows={rows} selected={selected} density={density} canSelect={canSelect}
          previewId={previewPaper?.paperId} resolveCausalStatus={resolveCausalStatus} openPreview={setPreviewPaper}
          togglePaper={togglePaper} togglePage={() => togglePage(rows)} />
      )}
      {result.data && !result.error && <Pagination page={page} size={size} total={result.data.total} change={setPage} />}
    </section>

    {previewPaper && <PaperQuickDrawer paper={previewPaper} onClose={() => setPreviewPaper(null)} />}
    {canWrite && dialog === "upload" && <MetadataForm close={() => setDialog(null)} done={(paper) => { setDialog(null); navigate(paperPath(paper.paperId)) }} />}
    {canJob("ORIGINAL_IMPORT") && dialog === "archive" && <ArchiveUpload close={() => setDialog(null)} />}
    {dialog === "vector-overview" && <Modal title="全文向量" onClose={() => setDialog(null)}>
      <div className="modal-body"><VectorOverview canSync={canJob("VECTOR_SYNC")} /></div>
    </Modal>}
    {dialog === "vector-search" && <Modal title="正文混合检索" onClose={() => setDialog(null)}><VectorSearch /></Modal>}
    {canProcess && dialog === "process" && <ProcessPapers ids={selectedIds} defaultSourceId={filter.sourceId} close={() => setDialog(null)} />}

    {canCausalExtract && dialog === "confirm-causal" &&
      <LibraryExtractionConfirmation selectedCount={selected.size} extraction={extraction} close={closeDialog} />}
  </>
}
