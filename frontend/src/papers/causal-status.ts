import type { PaperCausalStatusType } from "../causal/types"
import type { Paper } from "../types"

export const CAUSAL_STATUS_LABELS: Record<string, [string, string]> = {
  NOT_EXTRACTED: ["未抽取", "neutral"],
  EXTRACTING: ["抽取中", "processing"],
  PENDING_REVIEW: ["待审核", "warning"],
  EXTRACTED: ["已抽取", "success"],
  EXTRACTED_NO_CAUSAL: ["已抽取（无因果）", "neutral"],
  FAILED: ["抽取失败", "error"],
  PREREQUISITE_MISSING: ["前置未完成", "neutral"],
}

export function causalStatusTooltip(status: PaperCausalStatusType): string | undefined {
  if (status === "PREREQUISITE_MISSING") return "需先完成全文发布并关联 OpenAlex 作品，方可发起因果抽取"
  if (status === "FAILED") return "因果抽取异常失败，点击该行查看失败日志或重试"
  if (status === "PENDING_REVIEW") return "抽取已完成，等待人工审核确认后入库"
  return undefined
}

export function paperCausalStatus(paper: Paper): PaperCausalStatusType {
  return paper.causalStatus
    ?? (paper.status === "PUBLISHED" && paper.matchedWorkId ? "NOT_EXTRACTED" : "PREREQUISITE_MISSING")
}
