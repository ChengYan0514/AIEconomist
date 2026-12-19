import { Play, Sparkles, Workflow } from "lucide-react"
import { useCallback, useState } from "react"
import { extractionEntryHref } from "../causal/types"
import { Button } from "../components/ui/button"
import { usePermissions } from "../permissions"
import type { Paper } from "../types"

export function usePaperSelection() {
  const [selected, setSelected] = useState<Map<string, Paper>>(new Map())

  const clearSelection = useCallback(() => setSelected(new Map()), [])

  function togglePaper(paper: Paper) {
    setSelected((current) => {
      const next = new Map(current)
      if (next.has(paper.paperId)) next.delete(paper.paperId)
      else next.set(paper.paperId, paper)
      return next
    })
  }

  function togglePage(rows: Paper[]) {
    setSelected((current) => {
      const next = new Map(current)
      const remove = rows.every((paper) => current.has(paper.paperId))
      rows.forEach((paper) => remove ? next.delete(paper.paperId) : next.set(paper.paperId, paper))
      return next
    })
  }

  return { selected, clearSelection, togglePaper, togglePage }
}

export function LibrarySelectionActions({ ids, clearSelection, onProcess, onExtract, extracting }: {
  ids: string[]
  clearSelection: () => void
  onProcess: () => void
  onExtract: () => void
  extracting: boolean
}) {
  const { can, canProcess } = usePermissions()
  const canCausalExtract = can("CAUSAL_EXTRACT")

  return <div className="bulk-bar">
    <div className="bulk-bar-left">
      <span role="status" className="bulk-bar-count">已选择 {ids.length} 篇</span>
      <Button type="button" variant="ghost" size="sm" onClick={clearSelection}>取消选择</Button>
    </div>
    <div className="bulk-bar-actions">
      {canProcess && (
        <Button type="button" size="sm" onClick={onProcess}>
          <Workflow size={14} aria-hidden="true" />批量处理
        </Button>
      )}
      {canCausalExtract && (
        <Button type="button" variant={canProcess ? "outline" : "default"} size="sm" disabled={extracting} onClick={onExtract}>
          <Sparkles size={14} aria-hidden="true" />发起因果抽取
        </Button>
      )}
      {canCausalExtract && (
        <Button asChild variant="outline" size="sm">
          <a href={extractionEntryHref({ mode: "PAPER_IDS", ids: ids })}><Play size={14} aria-hidden="true" />高级抽取</a>
        </Button>
      )}
    </div>
  </div>
}
