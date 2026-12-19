import { useEffect, useState } from "react"

export function useExtractionEvents(batchId: string, reload: () => void) {
  const [liveConnected, setLiveConnected] = useState(false)

  useEffect(() => {
    let timer: number | null = null
    const scheduleReload = (immediate: boolean) => {
      if (immediate) {
        if (timer !== null) { window.clearTimeout(timer); timer = null }
        reload()
        return
      }
      if (timer !== null) return
      timer = window.setTimeout(() => { timer = null; reload() }, 250)
    }
    const source = new EventSource(`/api/causal/extractions/${encodeURIComponent(batchId)}/events`, { withCredentials: true })
    source.addEventListener("connected", () => setLiveConnected(true))
    source.addEventListener("run", (raw) => {
      let immediate = false
      try {
        const event = JSON.parse((raw as MessageEvent<string>).data) as { status?: string }
        immediate = event.status === "SUCCEEDED" || event.status === "FAILED"
          || event.status === "CANCELLED" || event.status === "PENDING_REVIEW"
      } catch {}
      scheduleReload(immediate)
    })
    source.onerror = () => setLiveConnected(false)
    return () => {
      if (timer !== null) window.clearTimeout(timer)
      source.close()
      setLiveConnected(false)
    }
  }, [batchId, reload])

  return liveConnected
}
