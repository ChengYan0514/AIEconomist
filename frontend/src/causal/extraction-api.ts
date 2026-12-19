import { api } from "../api"
import type { CausalBatchView, CausalIngestionMode, CausalReviewPolicy, CausalTargetSpec, EditableClaimItem, RunReviewDraft } from "./types"

export function createExtraction(target: CausalTargetSpec, ingestionMode: CausalIngestionMode, reviewPolicy: CausalReviewPolicy) {
  return api<CausalBatchView>("/causal/extractions", {
    method: "POST",
    body: JSON.stringify({ target, ingestionMode, reviewPolicy }),
  })
}

export function createManualExtraction(paperIds: string[]) {
  return createExtraction({ mode: "PAPER_IDS", paperIds }, "RAW", "MANUAL_REVIEW")
}

function runReviewPath(runId: string) {
  return `/causal/runs/${encodeURIComponent(runId)}/review`
}

export function getRunReview(runId: string) {
  return api<RunReviewDraft>(runReviewPath(runId))
}

export function publishRunReview(runId: string, claims: EditableClaimItem[]) {
  return api(runReviewPath(runId), {
    method: "POST",
    body: JSON.stringify({ claims }),
  })
}
