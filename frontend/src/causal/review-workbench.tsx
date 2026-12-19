import { Check, Plus, X } from "lucide-react"
import { useEffect, useId, useRef, useState } from "react"
import { Notice } from "../components/shared"
import { Button } from "../components/ui/button"
import type { EditableClaimItem, RunReviewDraft } from "./types"

import { ClaimEditor } from "./claim-editor"

export function ReviewWorkbenchModal({
  drafts,
  onClose,
  onSubmit,
  isBatch = false,
}: {
  drafts: RunReviewDraft[]
  onClose: () => void
  onSubmit: (updatedDrafts: RunReviewDraft[]) => Promise<void>
  isBatch?: boolean
}) {
  const dialogRef = useRef<HTMLDialogElement>(null)
  const titleId = useId()
  const [data, setData] = useState<RunReviewDraft[]>(() => JSON.parse(JSON.stringify(drafts)))
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")

  useEffect(() => {
    const dialog = dialogRef.current
    if (dialog && !dialog.open) dialog.showModal()
  }, [])

  function updateClaim<K extends keyof EditableClaimItem>(
    runIndex: number,
    claimIndex: number,
    field: K,
    value: EditableClaimItem[K],
  ) {
    setData((prev) => prev.map((draft, rIdx) => {
      if (rIdx !== runIndex) return draft
      return {
        ...draft,
        claims: draft.claims.map((item, cIdx) => (cIdx === claimIndex ? { ...item, [field]: value } : item)),
      }
    }))
  }

  function removeClaim(runIndex: number, claimIndex: number) {
    setData((prev) => prev.map((draft, rIdx) => (
      rIdx === runIndex ? { ...draft, claims: draft.claims.filter((_, idx) => idx !== claimIndex) } : draft
    )))
  }

  function addClaim(runIndex: number) {
    const newItem: EditableClaimItem = {
      claimId: "custom-" + Date.now() + "-" + Math.random().toString(36).substring(2, 6),
      cause: "",
      effect: "",
      typeOfRelationship: "direct effect",
      signOfImpact: "positive",
      isMainContribution: true,
      statisticalSignificance: "NA",
      causalInferenceMethod: "Other",
      sourcesOfExogenousVariation: "",
      levelOfTentativeness: "certain",
      evidenceMethodOtherDescription: "",
      evidence: "",
    }
    setData((prev) => prev.map((draft, rIdx) => (
      rIdx === runIndex ? { ...draft, claims: [...draft.claims, newItem] } : draft
    )))
  }

  async function handleConfirm() {
    setBusy(true)
    setError("")
    try {
      await onSubmit(data)
      onClose()
    } catch (err: any) {
      setError(err?.message || "提交审核入库失败")
    } finally {
      setBusy(false)
    }
  }

  const totalClaims = data.reduce((acc, cur) => acc + cur.claims.length, 0)

  return (
    <dialog
      ref={dialogRef}
      className="modal review-modal"
      aria-labelledby={titleId}
      onCancel={(event) => {
        event.preventDefault()
        if (!busy) onClose()
      }}
    >
      <div className="modal-heading">
        <div className="min-w-0">
          <h2 id={titleId}>因果主张人工审核</h2>
          <p>
            {isBatch
              ? `共 ${data.length} 篇待审核论文，当前累计 ${totalClaims} 条因果主张。可逐条核对、编辑、新增或删除，确认后正式写入因果知识库。`
              : `论文：${data[0]?.paperTitle || data[0]?.paperId || data[0]?.workId || "—"} · 当前共 ${totalClaims} 条因果主张`}
          </p>
        </div>
        <Button type="button" variant="ghost" size="icon" onClick={onClose} aria-label="关闭" disabled={busy}>
          <X size={18} />
        </Button>
      </div>

      <div className="review-modal-body">
        {error && <div className="mb-3"><Notice error>{error}</Notice></div>}

        {data.map((draft, runIdx) => (
          <section key={draft.runId} className="review-paper-section">
            <div className="review-paper-head">
              <div className="min-w-0">
                <h3 className="review-paper-title">{draft.paperTitle || draft.paperId}</h3>
                <div className="review-paper-meta mono">
                  <span>Work: {draft.workId || "—"}</span>
                  <span aria-hidden="true">·</span>
                  <span>Paper: {draft.paperId}</span>
                  <span aria-hidden="true">·</span>
                  <span>{draft.claims.length} 条主张</span>
                </div>
              </div>
              <Button type="button" size="sm" variant="outline" onClick={() => addClaim(runIdx)} disabled={busy}>
                <Plus size={14} aria-hidden="true" />添加因果主张
              </Button>
            </div>

            {draft.claims.length === 0 ? (
              <div className="review-empty">
                未提取到因果主张记录（或已全部删除）。审核通过入库后，该篇论文状态将记录为「已抽取（无因果）」。
              </div>
            ) : (
              <div className="review-claim-list">
                {draft.claims.map((claim, claimIdx) => <ClaimEditor
                  key={claim.claimId || claimIdx}
                  claim={claim}
                  index={claimIdx}
                  busy={busy}
                  update={(field, value) => updateClaim(runIdx, claimIdx, field, value)}
                  remove={() => removeClaim(runIdx, claimIdx)}
                />)}
              </div>
            )}
          </section>
        ))}
      </div>

      <div className="review-modal-footer">
        <span className="muted text-sm tabular-nums">
          共 {data.length} 篇论文 · 确认 {totalClaims} 条因果主张
        </span>
        <div className="modal-actions">
          <Button type="button" variant="outline" onClick={onClose} disabled={busy}>
            取消
          </Button>
          <Button type="button" onClick={handleConfirm} disabled={busy}>
            <Check size={14} aria-hidden="true" />
            {busy ? "正在入库…" : "审核通过并确定入库"}
          </Button>
        </div>
      </div>
    </dialog>
  )
}
