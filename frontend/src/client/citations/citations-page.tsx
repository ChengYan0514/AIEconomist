import { useEffect, useState } from "react"
import { errorMessage } from "../../api"
import { Empty, Loading, Notice } from "../../components/shared"
import { Button } from "../../components/ui/button"
import { navigate } from "../../router"
import {
  cancelCitationTask,
  createCitationTask,
  deleteCitationTask,
  downloadCitationExport,
  getCitationTask,
  updateCitationReview,
} from "../api"
import {
  clientCitationPath,
  type CitationStyle,
  type CitationTaskDetail,
  type CitationTaskSummary,
  type ClientModule,
  type CreateCitationTaskRequest,
  type ExportFormat,
} from "../types"
import { DraftStudio } from "./draft-studio"
import { HistoryRail } from "./history-rail"
import { LivePipeline } from "./live-pipeline"
import { ReviewWorkbench } from "./review-workbench"

import { consumeWritingHandoff } from "../writing-handoff"
import { useCitationTaskHistory } from "./task-history"
import { useCitationTaskProgress } from "./task-progress"

interface DraftSeed {
  key: number
  title: string
  text: string
  style: CitationStyle
  sourceIds: string[]
  yearMin: number | null
  yearMax: number | null
  notice?: string
}

export function CitationsPage({
  taskId,
  moduleInfo,
  username,
}: {
  taskId?: string
  moduleInfo?: ClientModule
  username?: string
}) {
  const [historyCollapsed, setHistoryCollapsed] = useState(false)
  const { history, historyLoading, statusFilter, setStatusFilter, refreshHistory } = useCitationTaskHistory()
  const { task, setTask, taskLoading, taskError, loadTask, isActive, liveConnected } = useCitationTaskProgress(taskId, refreshHistory)
  const [actionError, setActionError] = useState("")
  const [submitting, setSubmitting] = useState(false)
  const [savingReview, setSavingReview] = useState(false)
  const [cancelling, setCancelling] = useState(false)
  const [draftSeed, setDraftSeed] = useState<DraftSeed>(() => {
    const handoff = !taskId ? consumeWritingHandoff(username) : null
    return {
      key: 1,
      title: handoff?.title ?? "",
      text: handoff?.text ?? "",
      style: "apa",
      sourceIds: [],
      yearMin: null,
      yearMax: null,
      notice: handoff ? "已从「论文写作智能体」带入当前草稿，你可以直接配置期刊范围与引文样式后开始标注。" : undefined,
    }
  })

  useEffect(() => { setActionError("") }, [taskId])

  useEffect(() => {
    if (taskId) return
    const handoff = consumeWritingHandoff(username)
    if (handoff) {
      setDraftSeed({
        key: Date.now(),
        title: handoff.title,
        text: handoff.text,
        style: "apa",
        sourceIds: [],
        yearMin: null,
        yearMax: null,
        notice: "已从「论文写作智能体」带入当前草稿，你可以直接配置期刊范围与引文样式后开始标注。",
      })
    }
  }, [taskId, username])

  async function handleSubmit(request: CreateCitationTaskRequest) {
    setSubmitting(true)
    setActionError("")
    try {
      const created = await createCitationTask(request)
      setTask(created)
      refreshHistory()
      navigate(clientCitationPath(created.taskId))
    } catch (reason) {
      setActionError(errorMessage(reason))
    } finally {
      setSubmitting(false)
    }
  }

  async function handleCancel() {
    if (!task) return
    setCancelling(true)
    setActionError("")
    try {
      const updated = await cancelCitationTask(task.taskId)
      setTask(updated)
      refreshHistory()
    } catch (reason) {
      setActionError(errorMessage(reason))
    } finally {
      setCancelling(false)
    }
  }

  async function handleChangeStyle(style: CitationStyle) {
    if (!task || task.citationStyle === style) return
    setSavingReview(true)
    setActionError("")
    try {
      const updated = await updateCitationReview(task.taskId, { citationStyle: style })
      setTask(updated)
      refreshHistory()
    } catch (reason) {
      setActionError(errorMessage(reason))
    } finally {
      setSavingReview(false)
    }
  }

  async function handleToggleReference(statementId: string, referenceId: string, checked: boolean) {
    if (!task) return
    const current = task.selectedReferenceIds[statementId] ?? []
    const candidates = task.referencesByStatement[statementId] ?? []
    const nextSet = new Set(current)
    if (checked) nextSet.add(referenceId)
    else nextSet.delete(referenceId)
    const orderedNext = candidates.map((r) => r.referenceId).filter((id) => nextSet.has(id))

    setSavingReview(true)
    setActionError("")
    try {
      const updated = await updateCitationReview(task.taskId, {
        selectedReferenceIds: { ...task.selectedReferenceIds, [statementId]: orderedNext },
      })
      setTask(updated)
      refreshHistory()
    } catch (reason) {
      setActionError(errorMessage(reason))
    } finally {
      setSavingReview(false)
    }
  }

  async function handleExport(format: ExportFormat) {
    if (!task) return
    setActionError("")
    try {
      await downloadCitationExport(task.taskId, format, task.citationStyle)
    } catch (reason) {
      setActionError(errorMessage(reason))
    }
  }

  async function handleDelete(item: CitationTaskSummary) {
    setActionError("")
    try {
      await deleteCitationTask(item.taskId)
      if (taskId === item.taskId) navigate(clientCitationPath())
      refreshHistory()
    } catch (reason) {
      setActionError(errorMessage(reason))
    }
  }

  function openNewDraft(fromTask?: CitationTaskDetail) {
    setActionError("")
    setDraftSeed({
      key: Date.now(),
      title: fromTask ? `${fromTask.title}（修订）` : "",
      text: fromTask?.originalText ?? "",
      style: fromTask?.citationStyle ?? "apa",
      sourceIds: fromTask?.retrievalPolicy.sourceIds ?? [],
      yearMin: fromTask?.retrievalPolicy.yearMin ?? null,
      yearMax: fromTask?.retrievalPolicy.yearMax ?? null,
    })
    navigate(clientCitationPath())
  }

  return <div className={"cit-layout" + (historyCollapsed ? " is-history-collapsed" : "")}>
    <HistoryRail
      collapsed={historyCollapsed}
      onToggleCollapse={() => setHistoryCollapsed((v) => !v)}
      tasks={history}
      loading={historyLoading}
      activeTaskId={taskId}
      statusFilter={statusFilter}
      onStatusFilter={setStatusFilter}
      onNewTask={() => openNewDraft()}
      onDeleteTask={handleDelete}
    />

    <div className="cit-main">
      {!taskId ? (
        <DraftStudio
          key={draftSeed.key}
          initialTitle={draftSeed.title}
          initialText={draftSeed.text}
          initialStyle={draftSeed.style}
          initialSourceIds={draftSeed.sourceIds}
          initialYearMin={draftSeed.yearMin}
          initialYearMax={draftSeed.yearMax}
          handoffNotice={draftSeed.notice}
          moduleInfo={moduleInfo}
          submitting={submitting}
          error={actionError}
          onSubmit={handleSubmit}
        />
      ) : taskLoading ? (
        <Loading label="正在加载引文标注任务…" />
      ) : taskError ? (
        <div className="cit-error-wrap">
          <Notice error>{taskError}</Notice>
          <div className="mt-4">
            <Button type="button" variant="outline" onClick={() => openNewDraft()}>返回新建引文标注</Button>
          </div>
        </div>
      ) : !task ? (
        <Empty title="找不到对应的引文标注任务">
          <Button type="button" variant="outline" onClick={() => openNewDraft()}>新建标注任务</Button>
        </Empty>
      ) : task.status === "SUCCEEDED" ? (
        <ReviewWorkbench
          key={task.taskId}
          task={task}
          saving={savingReview}
          error={actionError}
          onChangeStyle={handleChangeStyle}
          onToggleReference={handleToggleReference}
          onExport={handleExport}
          onNewFromOriginal={() => openNewDraft(task)}
        />
      ) : (
        <LivePipeline
          task={task}
          liveConnected={liveConnected}
          cancelling={cancelling}
          error={actionError}
          onCancel={handleCancel}
          onRetryDraft={() => openNewDraft(task)}
        />
      )}
    </div>
  </div>
}
