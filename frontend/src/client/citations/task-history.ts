import { useCallback, useEffect, useRef, useState } from "react"
import { listCitationTasks } from "../api"
import type { CitationTaskStatus, CitationTaskSummary } from "../types"

export function useCitationTaskHistory() {
  const [statusFilter, setStatusFilter] = useState<CitationTaskStatus | "">("")
  const [history, setHistory] = useState<CitationTaskSummary[]>([])
  const [historyLoading, setHistoryLoading] = useState(true)
  const historyReqRef = useRef<{ version: number; controller: AbortController | null }>({ version: 0, controller: null })

  const refreshHistory = useCallback(async () => {
    historyReqRef.current.controller?.abort()
    const controller = new AbortController()
    const version = ++historyReqRef.current.version
    historyReqRef.current.controller = controller
    setHistoryLoading(true)
    try {
      const page = await listCitationTasks({ status: statusFilter, page: 0, size: 30 }, controller.signal)
      if (version === historyReqRef.current.version && !controller.signal.aborted) setHistory(page.items)
    } catch {
      // History list remains graceful on transient failure
    } finally {
      if (version === historyReqRef.current.version && !controller.signal.aborted) setHistoryLoading(false)
    }
  }, [statusFilter])

  useEffect(() => {
    refreshHistory()
    return () => { historyReqRef.current.controller?.abort() }
  }, [refreshHistory])

  return { history, historyLoading, statusFilter, setStatusFilter, refreshHistory }
}
