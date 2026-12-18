import { useCallback, useEffect, useRef, useState } from "react"

export class ApiError extends Error {
  status: number
  code?: string
  constructor(status: number, message: string, code?: string) {
    super(message)
    this.status = status
    this.code = code
  }
}

type CsrfToken = { headerName: string; token: string }

let cachedCsrf: CsrfToken | null = null
let inflightCsrf: Promise<CsrfToken> | null = null
let cacheGeneration = 0
const sessionResetListeners = new Set<() => void>()

export function clearSessionCaches() {
  cachedCsrf = null
  inflightCsrf = null
  cacheGeneration += 1
  sessionResetListeners.forEach((listener) => listener())
}

function subscribeSessionReset(listener: () => void): () => void {
  sessionResetListeners.add(listener)
  return () => { sessionResetListeners.delete(listener) }
}

function isAbortError(reason: unknown): boolean {
  return reason instanceof DOMException && reason.name === "AbortError"
}

function isReplayableBody(body: BodyInit | null | undefined): boolean {
  if (body == null) return true
  if (typeof body === "string") return true
  if (body instanceof FormData || body instanceof URLSearchParams || body instanceof Blob || body instanceof ArrayBuffer) return true
  return ArrayBuffer.isView(body)
}

async function fetchCsrf(forceRefresh = false): Promise<CsrfToken> {
  if (!forceRefresh && cachedCsrf) return cachedCsrf
  if (!forceRefresh && inflightCsrf) return inflightCsrf
  const generation = cacheGeneration
  const promise = fetch("/api/csrf", { credentials: "same-origin" })
    .then(async (response) => {
      if (!response.ok) {
        const error = await response.json().catch(() => null)
        throw new ApiError(response.status, error?.message || "无法获取安全校验令牌。", error?.code)
      }
      const token = await response.json() as CsrfToken
      if (generation === cacheGeneration) cachedCsrf = token
      return token
    })
    .finally(() => {
      if (inflightCsrf === promise) inflightCsrf = null
    })
  inflightCsrf = promise
  return promise
}

async function executeRequest<T>(path: string, init: RequestInit, allowCsrfRetry: boolean): Promise<T> {
  const method = (init.method ?? "GET").toUpperCase()
  const isWrite = method !== "GET" && method !== "HEAD"
  const headers = new Headers(init.headers)
  if (init.body && !(init.body instanceof FormData) && !headers.has("Content-Type")) {
    headers.set("Content-Type", "application/json")
  }
  if (isWrite) {
    const csrf = await fetchCsrf(!allowCsrfRetry)
    headers.set(csrf.headerName, csrf.token)
  }
  let response: Response
  try {
    response = await fetch("/api" + path, { ...init, method, headers, credentials: "same-origin" })
  } catch (reason) {
    if (isAbortError(reason)) throw reason
    throw new ApiError(0, "无法连接管理服务，请检查连接后重试。")
  }
  if (!response.ok) {
    const error = await response.json().catch(() => null) as { message?: string; code?: string } | null
    if (isWrite && allowCsrfRetry && response.status === 403 && error?.code === "CSRF_INVALID" && isReplayableBody(init.body)) {
      cachedCsrf = null
      inflightCsrf = null
      return executeRequest<T>(path, init, false)
    }
    if (response.status === 401) {
      clearSessionCaches()
      if (path !== "/session") window.dispatchEvent(new Event("sessionchange"))
    } else if (path !== "/session" && response.status === 403) {
      window.dispatchEvent(new Event("sessionchange"))
    }
    throw new ApiError(response.status, error?.message || "请求暂时失败，请稍后重试。", error?.code)
  }
  if (isWrite && (path === "/session" || path === "/session/password")) {
    clearSessionCaches()
  }
  return response.status === 204 ? undefined as T : response.json()
}

export async function api<T>(path: string, init: RequestInit = {}): Promise<T> {
  return executeRequest<T>(path, init, true)
}

export function useQuery<T>(path: string | null, timeoutMs?: number) {
  const [result, setResult] = useState<{ data: T; path: string }>()
  const [error, setError] = useState<Error>()
  const [loading, setLoading] = useState(Boolean(path))
  const [count, setCount] = useState(0)
  const versionRef = useRef(0)
  const reload = useCallback(() => setCount((value) => value + 1), [])

  useEffect(() => {
    if (!path || path === "/session") return
    return subscribeSessionReset(() => {
      setResult(undefined)
      setError(undefined)
    })
  }, [path])

  useEffect(() => {
    if (!path) {
      setLoading(false)
      return
    }
    const version = ++versionRef.current
    const controller = new AbortController()
    const timeoutId = timeoutMs === undefined ? undefined : window.setTimeout(() => controller.abort(), timeoutMs)
    setLoading(true)
    setError(undefined)
    api<T>(path, { signal: controller.signal }).then((data) => {
      if (version === versionRef.current && !controller.signal.aborted) {
        setResult({ data, path })
      }
    }).catch((reason: Error) => {
      if (version !== versionRef.current || isAbortError(reason)) return
      setError(reason)
    }).finally(() => {
      if (timeoutId !== undefined) window.clearTimeout(timeoutId)
      if (version === versionRef.current && !controller.signal.aborted) setLoading(false)
    })
    return () => {
      if (timeoutId !== undefined) window.clearTimeout(timeoutId)
      controller.abort()
    }
  }, [path, count, timeoutMs])

  return { data: result?.data, dataPath: result?.path, error, loading, reload }
}

export function useVisibilityPolling(active: boolean, callback: () => void, intervalMs: number) {
  const callbackRef = useRef(callback)
  callbackRef.current = callback

  useEffect(() => {
    if (!active) return
    let timer: number | null = null
    const start = () => {
      if (timer !== null || document.visibilityState === "hidden") return
      timer = window.setInterval(() => callbackRef.current(), intervalMs)
    }
    const stop = () => {
      if (timer === null) return
      window.clearInterval(timer)
      timer = null
    }
    const onVisibility = () => {
      if (document.visibilityState === "hidden") {
        stop()
      } else {
        callbackRef.current()
        start()
      }
    }
    start()
    document.addEventListener("visibilitychange", onVisibility)
    return () => {
      stop()
      document.removeEventListener("visibilitychange", onVisibility)
    }
  }, [active, intervalMs])
}

export function params(values: Record<string, string | number | boolean | undefined>) {
  const result = new URLSearchParams()
  Object.entries(values).forEach(([key, value]) => {
    if (value !== undefined && value !== "") result.set(key, String(value))
  })
  const query = result.toString()
  return query ? "?" + query : ""
}

export function paperPath(id: string) {
  return "/papers/" + encodeURIComponent(id)
}

export function jobPath(id: string) {
  return "/jobs/" + encodeURIComponent(id)
}

export function rolePath(id: string) {
  return "/roles/" + encodeURIComponent(id)
}

export function dateLabel(value?: string | null) {
  if (!value) return "—"
  return new Intl.DateTimeFormat("zh-CN", {
    month: "short", day: "numeric", hour: "2-digit", minute: "2-digit", hour12: false,
  }).format(new Date(value))
}

export function errorMessage(reason: unknown) {
  return reason instanceof Error ? reason.message : "操作失败，请重试。"
}
