import { Eye } from "lucide-react"
import type { MouseEvent } from "react"
import { paperPath, params } from "../api"
import type { PaperCausalStatusType } from "../causal/types"
import { Chip, CopyButton, isUnparsedPaperTitle, shortId, StatusBadge, useTableDensity } from "../components/shared"
import { Button } from "../components/ui/button"
import type { Paper } from "../types"
import { CAUSAL_STATUS_LABELS, causalStatusTooltip } from "./causal-status"
import { VectorBadge } from "./vector"

export function LibraryTable({ rows, selected, density, canSelect, previewId, resolveCausalStatus, openPreview, togglePaper, togglePage }: {
  rows: Paper[]
  selected: ReadonlyMap<string, Paper>
  density: ReturnType<typeof useTableDensity>[0]
  canSelect: boolean
  previewId?: string
  resolveCausalStatus: (paper: Paper) => PaperCausalStatusType
  openPreview: (paper: Paper) => void
  togglePaper: (paper: Paper) => void
  togglePage: () => void
}) {
  function onRowClick(event: MouseEvent<HTMLTableRowElement>, paper: Paper) {
    const target = event.target as HTMLElement
    if (target.closest("a, button, input, label")) return
    openPreview(paper)
  }

  const allChecked = rows.length > 0 && rows.every((paper) => selected.has(paper.paperId))

  return <div className="table-scroll is-sticky-head" tabIndex={0} role="region" aria-label="论文列表表格">
    <table className="data-table paper-table" data-density={density}>
      <thead>
        <tr>
          {canSelect && (
            <th className="check-cell">
              <input type="checkbox" checked={allChecked} onChange={togglePage} aria-label="选择本页全部论文" />
            </th>
          )}
          <th scope="col">论文</th>
          <th scope="col">出版来源</th>
          <th scope="col">年份</th>
          <th scope="col">全文状态</th>
          <th scope="col">因果抽取状态</th>
          <th scope="col">全文向量</th>
          <th scope="col">OpenAlex</th>
          <th scope="col" className="preview-col"><span className="sr-only">快览</span></th>
        </tr>
      </thead>
      <tbody>
        {rows.map((paper) => {
          const unparsed = isUnparsedPaperTitle(paper.title, paper.paperId)
          const titleText = unparsed ? "标题待解析" : paper.title!
          const cStatus = resolveCausalStatus(paper)
          const [cLabel, cTone] = CAUSAL_STATUS_LABELS[cStatus] ?? [cStatus, "neutral"]
          const claimCount = paper.causalClaimCount ?? 0
          const displayLabel = cStatus === "EXTRACTED" && claimCount > 0 ? `已抽取（${claimCount}条）` : cLabel
          const isSelected = selected.has(paper.paperId) || previewId === paper.paperId

          return <tr
            key={paper.paperId}
            className={"is-clickable" + (isSelected ? " row-selected" : "")}
            onClick={(e) => onRowClick(e, paper)}
          >
            {canSelect && (
              <td className="check-cell">
                <input
                  type="checkbox"
                  checked={selected.has(paper.paperId)}
                  onChange={() => togglePaper(paper)}
                  aria-label={"选择 " + (paper.title || paper.paperId)}
                />
              </td>
            )}
            <td className="title-cell">
              <a href={paperPath(paper.paperId)} className={unparsed ? "paper-title-unparsed" : undefined}>
                {titleText}
              </a>
              <div className="paper-subline">
                <span>{paper.authors?.replaceAll(";", " · ") || "作者未登记"}</span>
                {unparsed && (
                  <span className="paper-id-chip" title={paper.paperId}>
                    <span>{shortId(paper.paperId)}</span>
                    <CopyButton value={paper.paperId} label="复制论文 ID" compact />
                  </span>
                )}
              </div>
            </td>
            <td className="source-cell">
              {paper.sourceId ? (
                <a className="source-jump" href={"/journals" + params({ journal: paper.sourceId })}>
                  {paper.sourceName || paper.sourceId}
                </a>
              ) : "—"}
            </td>
            <td className="year-cell">{paper.year ?? "—"}</td>
            <td><Chip status={paper.status} /></td>
            <td>
              <StatusBadge
                tone={cTone}
                label={displayLabel}
                pulse={cStatus === "EXTRACTING"}
                tooltip={causalStatusTooltip(cStatus)}
              />
            </td>
            <td><VectorBadge status={paper.vectorStatus} count={paper.vectorChunkCount} /></td>
            <td className="association-cell">
              {paper.matchedWorkId ? (
                <>
                  <span className="assoc-linked">已关联</span>
                  <small className="mono">{paper.matchedWorkId}</small>
                </>
              ) : (
                <span className="muted">未关联</span>
              )}
            </td>
            <td className="preview-col">
              <Button
                type="button"
                variant="ghost"
                size="icon"
                className="preview-trigger"
                aria-label={"快览 " + (paper.title || paper.paperId)}
                title="快速预览"
                onClick={() => openPreview(paper)}
              >
                <Eye size={15} aria-hidden="true" />
              </Button>
            </td>
          </tr>
        })}
      </tbody>
    </table>
  </div>
}
