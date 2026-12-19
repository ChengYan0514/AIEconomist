import { useCallback, useEffect, useRef, useState } from "react"
import { errorMessage, useVisibilityPolling } from "../../api"
import { getCitationTask, subscribeCitationEvents } from "../api"
import type { CitationTaskDetail } from "../types"

export function useCitationTaskProgress(taskId: string | undefined, refreshHistory: () => Promise<void>) {
  const [task, setTask] = useState<CitationTaskDetail | null>(null)
  const [taskLoading, setTaskLoading] = useState(Boolean(taskId))
  const [taskError, setTaskError] = useState("")
  const [liveConnected, setLiveConnected] = useState(false)
  const [fallbackPolling, setFallbackPolling] = useState(false)
  const taskReqRef = useRef<{ version: number; controller: AbortController | null }>({ version: 0, controller: null })

  const loadTask = useCallback(async (id: string, silent = false) => {
    taskReqRef.current.controller?.abort()
    const controller = new AbortController()
    const version = ++taskReqRef.current.version
    taskReqRef.current.controller = controller
    if (!silent) {
      setTaskLoading(true)
      setTaskError("")
    }
    try {
      const detail = await getCitationTask(id, controller.signal)
      if (version === taskReqRef.current.version && !controller.signal.aborted) {
        setTask(detail)
        setTaskError("")
      }
    } catch (reason) {
      if (version !== taskReqRef.current.version || controller.signal.aborted) return
      if (!silent) {
        setTask(null)
        setTaskError(errorMessage(reason))
      }
    } finally {
      if (!silent && version === taskReqRef.current.version && !controller.signal.aborted) setTaskLoading(false)
    }
  }, [])

  useEffect(() => {
    if (!taskId) {
      taskReqRef.current.controller?.abort()
      setTask(null)
      setTaskLoading(false)
      setTaskError("")
      return
    }
    loadTask(taskId)
    return () => { taskReqRef.current.controller?.abort() }
  }, [taskId, loadTask])

  const isActive = task?.taskId === taskId && (task?.status === "QUEUED" || task?.status === "RUNNING")

  const pollFallback = useCallback(() => {
    if (!taskId) return
    loadTask(taskId, true)
    refreshHistory()
  }, [taskId, loadTask, refreshHistory])

  useVisibilityPolling(Boolean(taskId && isActive && fallbackPolling), pollFallback, 2500)

  useEffect(() => {
    if (!taskId || !isActive) {
      setLiveConnected(false)
      setFallbackPolling(false)
      return
    }
    const unsubscribe = subscribeCitationEvents(taskId, {
      onConnected: () => {
        setLiveConnected(true)
        setFallbackPolling(false)
      },
      onProgress: (event) => {
        setTask((prev) => {
          if (!prev || prev.taskId !== taskId) return prev
          const exists = prev.events.some((e) => e.eventId === event.eventId)
          const events = exists ? prev.events : [...prev.events, event]
          return {
            ...prev,
            status: prev.status === "QUEUED" ? "RUNNING" : prev.status,
            stage: event.stage,
            progress: Math.max(prev.progress, event.progress),
            events,
          }
        })
      },
      onComplete: () => {
        setLiveConnected(false)
        setFallbackPolling(false)
        loadTask(taskId, true)
        refreshHistory()
      },
      onError: () => {
        setLiveConnected(false)
        setFallbackPolling(true)
      },
    })
    return () => {
      unsubscribe()
      setLiveConnected(false)
      setFallbackPolling(false)
    }
  }, [taskId, isActive, loadTask, refreshHistory])

  return { task, setTask, taskLoading, taskError, loadTask, isActive, liveConnected }
}
