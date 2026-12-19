import { Sparkles } from "lucide-react"
import { useEffect, useState } from "react"
import { errorMessage } from "../api"
import { createManualExtraction } from "../causal/extraction-api"
import type { PaperCausalStatusType } from "../causal/types"
import { Modal } from "../components/shared"
import { Button } from "../components/ui/button"
import type { Page, Paper } from "../types"
import { paperCausalStatus } from "./causal-status"

export function useLibraryCausalExtraction(data: Page<Paper> | undefined, selected: ReadonlyMap<string, Paper>, onSuccess: () => void) {
  const [optimisticCausalStatus, setOptimisticCausalStatus] = useState<Record<string, PaperCausalStatusType>>({})
  const [causalLaunchNotice, setCausalLaunchNotice] = useState<string>("")
  const [extractingDirectly, setExtractingDirectly] = useState(false)

  useEffect(() => {
    setOptimisticCausalStatus({})
  }, [data])

  function resolveCausalStatus(paper: Paper): PaperCausalStatusType {
    return optimisticCausalStatus[paper.paperId]
      ?? paperCausalStatus(paper)
  }

  function partitionSelectedForCausal() {
    const executable: string[] = []
    let skippedCount = 0
    for (const [id, selectedPaper] of selected) {
      const paper = data?.items.find((row) => row.paperId === id) ?? selectedPaper
      const st = resolveCausalStatus(paper)
      const eligible = !paper.archived && paper.status === "PUBLISHED" && Boolean(paper.matchedWorkId)
      if (eligible && (st === "NOT_EXTRACTED" || st === "FAILED")) {
        executable.push(id)
      } else {
        skippedCount++
      }
    }
    return { executable, skippedCount }
  }

  async function launchDirectCausalExtraction(close: () => void) {
    if (selected.size === 0) return
    setExtractingDirectly(true)
    setCausalLaunchNotice("")
    const { executable, skippedCount } = partitionSelectedForCausal()

    if (executable.length === 0) {
      setCausalLaunchNotice(`所选 ${selected.size} 篇论文均不满足抽取条件（需已关联 OpenAlex、已发布全文且未处于抽取中），已跳过。`)
      setExtractingDirectly(false)
      close()
      return
    }

    try {
      await createManualExtraction(executable)
      const notice = skippedCount > 0
        ? `正在对 ${executable.length} 篇论文发起因果抽取（自动跳过 ${skippedCount} 篇不可抽取论文）。`
        : `正在对 ${executable.length} 篇论文发起因果抽取。`
      setCausalLaunchNotice(notice)
      onSuccess()
      setOptimisticCausalStatus((prev) => {
        const next = { ...prev }
        executable.forEach((id) => { next[id] = "EXTRACTING" })
        return next
      })
      close()
    } catch (reason) {
      setCausalLaunchNotice("发起因果抽取失败：" + errorMessage(reason))
      close()
    } finally {
      setExtractingDirectly(false)
    }
  }


  return { resolveCausalStatus, partitionSelectedForCausal, launchDirectCausalExtraction, extractingDirectly, causalLaunchNotice }
}

export function LibraryExtractionConfirmation({ selectedCount, extraction, close }: {
  selectedCount: number
  extraction: ReturnType<typeof useLibraryCausalExtraction>
  close: () => void
}) {
  const { partitionSelectedForCausal, extractingDirectly, launchDirectCausalExtraction } = extraction
  const causalPartition = partitionSelectedForCausal()

  return <Modal
    title="确认发起批量因果抽取"
    description="将调用大语言模型对符合前置条件的所选论文发起因果主张抽取（默认采用人工审核后入库）。"
    onClose={() => { if (!extractingDirectly) close() }}
    closeDisabled={extractingDirectly}
  >
    <div className="modal-body form-stack">
      <div className="info-box">
        <strong>
          已选 {selectedCount} 篇 · 可立即抽取 {causalPartition.executable.length} 篇
          {causalPartition.skippedCount > 0 && ` · 自动跳过 ${causalPartition.skippedCount} 篇`}
        </strong>
        <span>仅对「未归档 + 已发布全文 + 已关联 OpenAlex + 未抽取/抽取失败」的论文发起任务。</span>
      </div>
      <div className="modal-actions">
        <Button type="button" variant="outline" disabled={extractingDirectly} onClick={() => close()}>取消</Button>
        <Button type="button" disabled={extractingDirectly || causalPartition.executable.length === 0} onClick={() => launchDirectCausalExtraction(close)}>
          <Sparkles size={14} aria-hidden="true" />
          {extractingDirectly ? "正在提交…" : `确认抽取 ${causalPartition.executable.length} 篇`}
        </Button>
      </div>
    </div>
  </Modal>
}
