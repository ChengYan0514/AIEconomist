import { WRITING_HANDOFF_KEY, type WritingDraftHandoff } from "./types"

function handoffStorageKey(username?: string) {
  return WRITING_HANDOFF_KEY + ":" + (username?.trim() || "anonymous")
}

export function stageWritingHandoff(draft: WritingDraftHandoff, username?: string) {
  window.localStorage.setItem(handoffStorageKey(username), JSON.stringify(draft))
}

export function consumeWritingHandoff(username?: string): WritingDraftHandoff | null {
  try {
    const key = handoffStorageKey(username)
    const raw = window.localStorage.getItem(key)
    if (!raw) return null
    window.localStorage.removeItem(key)
    const parsed = JSON.parse(raw) as Partial<WritingDraftHandoff>
    if (typeof parsed.text === "string" && parsed.text.trim()) {
      return {
        title: typeof parsed.title === "string" ? parsed.title : "",
        text: parsed.text,
        createdAt: typeof parsed.createdAt === "number" ? parsed.createdAt : Date.now(),
      }
    }
  } catch {}
  return null
}
