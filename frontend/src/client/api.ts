import { api, ApiError, params } from "../api"
import type { Page } from "../types"
import type {
  CitationProgressEvent,
  CitationStyle,
  CitationTaskDetail,
  CitationTaskStatus,
  CitationTaskSummary,
  ClientJournalList,
  ClientModule,
  CreateCitationTaskRequest,
  ExportFormat,
  UpdateCitationReviewRequest,
} from "./types"

export async function listClientModules(): Promise<ClientModule[]> {
  const res = await api<{ modules: ClientModule[] }>("/client/modules")
  return res.modules
}

export async function listClientJournals(q?: string, limit = 100): Promise<ClientJournalList> {
  return api<ClientJournalList>("/client/journals" + params({ q: q?.trim(), limit }))
}

export async function listCitationTasks(
  filter: { status?: CitationTaskStatus | ""; page?: number; size?: number } = {},
  signal?: AbortSignal,
): Promise<Page<CitationTaskSummary>> {
  return api<Page<CitationTaskSummary>>("/client/citations/tasks" + params({
    status: filter.status || undefined,
    page: filter.page ?? 0,
    size: filter.size ?? 20,
  }), { signal })
}

export async function getCitationTask(taskId: string, signal?: AbortSignal): Promise<CitationTaskDetail> {
  return api<CitationTaskDetail>(`/client/citations/tasks/${encodeURIComponent(taskId)}`, { signal })
}

export async function createCitationTask(request: CreateCitationTaskRequest): Promise<CitationTaskDetail> {
  return api<CitationTaskDetail>("/client/citations/tasks", {
    method: "POST",
    body: JSON.stringify(request),
  })
}

export async function cancelCitationTask(taskId: string): Promise<CitationTaskDetail> {
  return api<CitationTaskDetail>(`/client/citations/tasks/${encodeURIComponent(taskId)}/cancel`, { method: "POST" })
}

export async function updateCitationReview(
  taskId: string,
  request: UpdateCitationReviewRequest,
): Promise<CitationTaskDetail> {
  return api<CitationTaskDetail>(`/client/citations/tasks/${encodeURIComponent(taskId)}/review`, {
    method: "PATCH",
    body: JSON.stringify(request),
  })
}

export async function deleteCitationTask(taskId: string): Promise<void> {
  await api<void>(`/client/citations/tasks/${encodeURIComponent(taskId)}`, { method: "DELETE" })
}

export async function downloadCitationExport(taskId: string, format: ExportFormat, style?: CitationStyle) {
  const url = `/api/client/citations/tasks/${encodeURIComponent(taskId)}/export` + params({ format, style })
  const response = await fetch(url, { credentials: "same-origin" })
  if (!response.ok) {
    const error = await response.json().catch(() => null)
    throw new ApiError(response.status, error?.message || "导出失败，请稍后重试。", error?.code)
  }
  const blob = await response.blob()
  const disposition = response.headers.get("Content-Disposition") ?? ""
  const nameMatch = disposition.match(/filename="?([^";]+)"?/i)
  const fallbackName = `citation-${taskId.slice(0, 8)}.${format === "bibtex" ? "bib" : format}`
  const filename = nameMatch?.[1] || fallbackName
  const href = URL.createObjectURL(blob)
  const anchor = document.createElement("a")
  anchor.href = href
  anchor.download = filename
  document.body.appendChild(anchor)
  anchor.click()
  anchor.remove()
  URL.revokeObjectURL(href)
}

export function subscribeCitationEvents(
  taskId: string,
  handlers: {
    onConnected?: () => void
    onProgress: (event: CitationProgressEvent) => void
    onComplete: () => void
    onError?: () => void
  },
): () => void {
  const source = new EventSource(`/api/client/citations/tasks/${encodeURIComponent(taskId)}/events`, {
    withCredentials: true,
  })
  source.onopen = () => handlers.onConnected?.()
  source.addEventListener("progress", (raw) => {
    try {
      const event = JSON.parse((raw as MessageEvent<string>).data) as CitationProgressEvent
      handlers.onProgress(event)
    } catch {}
  })
  source.addEventListener("complete", () => {
    handlers.onComplete()
    source.close()
  })
  source.onerror = () => {
    handlers.onError?.()
  }
  return () => source.close()
}
