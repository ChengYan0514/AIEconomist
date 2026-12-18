import { createContext, useContext, useMemo } from "react"
import type { JobKind } from "./types"

export type Permission = "PAPER_READ" | "CONTENT_READ" | "PAPER_CSV_EXPORT" | "PAPER_WRITE"
  | "JOB_READ" | "PDF_PARSE" | "FULL_TEXT_IMPORT" | "OPENALEX_MANAGE"
  | "CAUSAL_READ" | "CAUSAL_EXTRACT" | "CLIENT_ACCESS" | "SYSTEM_MANAGE"

export const roles: Record<string, string> = {
  SYSTEM_ADMIN: "系统管理员",
  DATA_MAINTAINER: "数据维护员",
  READ_ONLY: "只读用户",
  RESEARCHER: "研究者",
}

export type Session = {
  username: string
  displayName: string
  role: string
  mustChangePassword: boolean
  permissions: Permission[]
}

const jobPermissions: Record<JobKind, Permission> = {
  ORIGINAL_IMPORT: "PAPER_WRITE", PARSE: "PDF_PARSE", PUBLISH: "FULL_TEXT_IMPORT",
  MATCH: "OPENALEX_MANAGE", METADATA: "OPENALEX_MANAGE",
  VECTORIZE: "FULL_TEXT_IMPORT", VECTOR_SYNC: "FULL_TEXT_IMPORT",
}

export function hasAdminPermission(permissions: Permission[]) {
  return permissions.some((permission) => permission !== "CLIENT_ACCESS")
}

export const Permissions = createContext<Permission[]>([])

export function usePermissions() {
  const permissions = useContext(Permissions)
  return useMemo(() => {
    const allowed = new Set(permissions)
    const can = (permission: Permission) => allowed.has(permission)
    const canJob = (kind: JobKind) => kind !== "PUBLISH" && allowed.has("JOB_READ") && allowed.has(jobPermissions[kind])
    return {
      can,
      canJob,
      canProcess: canJob("PARSE") || canJob("MATCH") || canJob("VECTORIZE"),
      hasAdminAccess: hasAdminPermission(permissions),
    }
  }, [permissions])
}
