import { lazy, StrictMode, Suspense, useEffect, useMemo, useRef, useState } from "react"
import { createRoot } from "react-dom/client"
import { api, ApiError, clearSessionCaches, useQuery } from "./api"
import { Empty, Loading } from "./components/shared"
import { Workspace } from "./components/workspace"
import { FirstPassword, Login } from "./login"
import { hasAdminPermission, Permissions, type Permission, type Session } from "./permissions"
import { useLinkInterceptor, useLocation } from "./router"
import type { IssuedPassword } from "./users"
import "./styles.css"
import "./client/client.css"

const AuditLog = lazy(() => import("./audit").then((m) => ({ default: m.AuditLog })))
const CausalExtractionPage = lazy(() => import("./causal/extraction").then((m) => ({ default: m.CausalExtractionPage })))
const CausalExtractionDetailPage = lazy(() => import("./causal/extraction-detail").then((m) => ({ default: m.CausalExtractionDetailPage })))
const CausalFieldsPage = lazy(() => import("./causal/fields").then((m) => ({ default: m.CausalFieldsPage })))
const CausalGraphPage = lazy(() => import("./causal/graph").then((m) => ({ default: m.CausalGraphPage })))
const CausalPaperClaimsPage = lazy(() => import("./causal/paper-claims").then((m) => ({ default: m.CausalPaperClaimsPage })))
const CausalRelationDetailPage = lazy(() => import("./causal/relation-detail").then((m) => ({ default: m.CausalRelationDetailPage })))
const CausalVariableDetailPage = lazy(() => import("./causal/variable-detail").then((m) => ({ default: m.CausalVariableDetailPage })))
const ClientShell = lazy(() => import("./client/shell").then((m) => ({ default: m.ClientShell })))
const CitationsPage = lazy(() => import("./client/citations/citations-page").then((m) => ({ default: m.CitationsPage })))
const QaPage = lazy(() => import("./client/qa/qa-page").then((m) => ({ default: m.QaPage })))
const WritingPage = lazy(() => import("./client/writing/writing-page").then((m) => ({ default: m.WritingPage })))
const Journals = lazy(() => import("./journals").then((m) => ({ default: m.Journals })))
const Jobs = lazy(() => import("./jobs").then((m) => ({ default: m.Jobs })))
const JobDetail = lazy(() => import("./jobs").then((m) => ({ default: m.JobDetail })))
const OpenAlex = lazy(() => import("./openalex").then((m) => ({ default: m.OpenAlex })))
const Overview = lazy(() => import("./overview").then((m) => ({ default: m.Overview })))
const Library = lazy(() => import("./papers/library").then((m) => ({ default: m.Library })))
const PaperDetail = lazy(() => import("./papers/detail").then((m) => ({ default: m.PaperDetail })))
const Roles = lazy(() => import("./roles").then((m) => ({ default: m.Roles })))
const ConfigurationOverview = lazy(() => import("./configuration-overview").then((m) => ({ default: m.ConfigurationOverview })))
const StorageManagement = lazy(() => import("./storage-management").then((m) => ({ default: m.StorageManagement })))
const ServiceSettingsPage = lazy(() => import("./service-settings").then((m) => ({ default: m.ServiceSettingsPage })))
const SystemStatus = lazy(() => import("./system-status").then((m) => ({ default: m.SystemStatus })))
const Users = lazy(() => import("./users").then((m) => ({ default: m.Users })))
const ResetPasswordNotice = lazy(() => import("./users").then((m) => ({ default: m.ResetPasswordNotice })))

const EMPTY_PERMISSIONS: Permission[] = []

function renderCausalGraphRoute(sub: string | undefined, param: string | undefined, search: string) {
  if (!sub) return <CausalGraphPage />
  if (sub === "nodes" && param) return <CausalVariableDetailPage key={param} variable={decodeURIComponent(param)} />
  if (sub === "edges" && !param) {
    const sp = new URLSearchParams(search)
    return <CausalRelationDetailPage key={search} cause={sp.get("cause") ?? undefined} effect={sp.get("effect") ?? undefined} />
  }
  if (sub === "relations" && param) return <CausalRelationDetailPage key={param} claimId={decodeURIComponent(param)} />
  if (sub === "papers" && param) return <CausalPaperClaimsPage key={param} workId={decodeURIComponent(param)} />
  return <Empty title="找不到此图谱视图"><a href="/causal-graph" className="inline-link">返回因果图谱</a></Empty>
}

function App() {
  useLinkInterceptor()
  const location = useLocation()
  const session = useQuery<Session>("/session")
  const [reset, setReset] = useState<IssuedPassword>()
  const prevUserRef = useRef<string | null>(null)
  const refresh = session.reload

  useEffect(() => {
    window.addEventListener("focus", refresh)
    window.addEventListener("sessionchange", refresh)
    return () => {
      window.removeEventListener("focus", refresh)
      window.removeEventListener("sessionchange", refresh)
    }
  }, [refresh])

  const currentUsername = session.data?.username ?? null
  useEffect(() => {
    if (prevUserRef.current !== null && prevUserRef.current !== currentUsername) {
      clearSessionCaches()
    }
    prevUserRef.current = currentUsername
  }, [currentUsername])

  const permKey = session.data?.permissions ? [...session.data.permissions].sort().join(",") : ""
  const permissions = useMemo<Permission[]>(
    () => (permKey ? permKey.split(",") as Permission[] : EMPTY_PERMISSIONS),
    [permKey],
  )

  const resetNotice = reset && <Suspense fallback={null}><ResetPasswordNotice issued={reset} close={() => setReset(undefined)} /></Suspense>
  const signedOut = session.error instanceof ApiError && session.error.status === 401
  const hasAdmin = hasAdminPermission(permissions)
  const hasClient = permissions.includes("CLIENT_ACCESS")
  const rawPath = location.pathname.replace(/\/$/, "") || (session.data && !hasAdmin && hasClient ? "/client/citations" : "/overview")
  const path = session.data && !hasAdmin && hasClient && rawPath === "/overview" ? "/client/citations" : rawPath
  const isClientRoute = path === "/client" || path.startsWith("/client/")

  useEffect(() => {
    document.title = isClientRoute ? "AI Economist · 科研工作台" : "AI Economist · 文献数据工作台"
  }, [isClientRoute])

  if (session.loading && !session.data) return <div className="boot-screen"><Loading label="正在打开 AI Economist…" /></div>
  if (!session.data || signedOut) {
    const showError = session.error && !signedOut
    return <><Login serviceError={showError ? session.error?.message : undefined} />{resetNotice}</>
  }

  async function logout() {
    try { await api("/session", { method: "DELETE" }); clearSessionCaches(); window.location.assign("/") }
    catch { clearSessionCaches(); window.location.reload() }
  }
  if (session.data.mustChangePassword) return <FirstPassword logout={logout} />

  const accountKey = session.data.username

  if (isClientRoute) {
    const [, clientModule, clientParam] = path.slice(1).split("/")
    if (!hasClient) {
      return <><Permissions.Provider value={permissions}>
        <main className="boot-screen">
          <section className="empty-state">
            <h1>当前账号无权访问科研客户端</h1>
            {hasAdmin && <a href="/overview" className="inline-link">返回数据管理端总览</a>}
          </section>
        </main>
      </Permissions.Provider>{resetNotice}</>
    }
    const activeClientPath = !clientModule ? "/client/citations" : path
    return <><Permissions.Provider value={permissions}>
      <Suspense fallback={<div className="boot-screen"><Loading label="正在加载科研工作台…" /></div>}>
        <ClientShell key={accountKey} page={activeClientPath} displayName={session.data.displayName} logout={logout}>
          {({ modules }) => {
            const modById = new Map(modules.map((m) => [m.id, m]))
            if (!clientModule || clientModule === "citations") {
              return <CitationsPage taskId={clientParam ? decodeURIComponent(clientParam) : undefined}
                moduleInfo={modById.get("citations")} username={accountKey} />
            }
            if (clientModule === "qa" && !clientParam) return <QaPage moduleInfo={modById.get("qa")} />
            if (clientModule === "writing" && !clientParam) return <WritingPage moduleInfo={modById.get("writing")} username={accountKey} />
            return <Empty title="找不到此客户端页面"><a href="/client/citations" className="inline-link">返回参考文献自动标注</a></Empty>
          }}
        </ClientShell>
      </Suspense>
    </Permissions.Provider>{resetNotice}</>
  }

  const [section, id, action] = path.slice(1).split("/")
  const required = section === "papers" || section === "journals" ? "PAPER_READ" :
    section === "jobs" ? "JOB_READ" :
    section === "openalex" ? "OPENALEX_MANAGE" :
    ["causal-graph", "causal-fields", "causal-extraction"].includes(section) ? "CAUSAL_READ" :
    ["system-status", "configuration-overview", "storage-management", "service-settings", "users", "roles", "audit"].includes(section) ? "SYSTEM_MANAGE" : undefined
  const blocked = (!hasAdmin && section !== "overview") ||
    (required && !permissions.includes(required)) ||
    (section === "openalex" && !permissions.includes("JOB_READ"))
  const page = blocked ? <section className="empty-state">
    <h1>无权访问此页面</h1>
    {hasAdmin ? <a href="/overview" className="inline-link">返回总览</a> :
      hasClient ? <a href="/client/citations" className="inline-link">前往科研客户端</a> : null}
  </section> :
    section === "overview" && !id ? <Overview /> :
    section === "journals" && !id ? <Journals /> :
    section === "papers" ? id ? <PaperDetail key={id} id={decodeURIComponent(id)} /> : <Library /> :
    section === "jobs" ? id ? <JobDetail key={id} id={decodeURIComponent(id)} /> : <Jobs /> :
    section === "openalex" ? <OpenAlex /> :
    section === "causal-graph" ? renderCausalGraphRoute(id, action, location.search) :
    section === "causal-fields" && !id ? <CausalFieldsPage /> :
    section === "causal-extraction" ? id ? <CausalExtractionDetailPage key={id} batchId={decodeURIComponent(id)} /> : <CausalExtractionPage /> :
    section === "system-status" && !id ? <SystemStatus /> :
    section === "configuration-overview" && !id ? <ConfigurationOverview key={location.search} /> :
    section === "storage-management" && !id ? <StorageManagement /> :
    section === "service-settings" && !id ? <ServiceSettingsPage group={new URLSearchParams(location.search).get("group")} /> :
    section === "users" && !id ? <Users onChange={refresh} onPasswordReset={(issued) => { setReset(issued); refresh() }} /> :
    section === "roles" ? <Roles key={path} id={id && id !== "new" ? decodeURIComponent(id) : undefined} editing={id === "new" || action === "edit"} /> :
    section === "audit" && !id ? <AuditLog /> : <Empty title="找不到此页面"><a href="/overview" className="inline-link">返回总览</a></Empty>
  return <><Permissions.Provider value={permissions}>
    <Workspace key={accountKey} page={path} displayName={session.data.displayName} logout={logout}>
      <Suspense fallback={<Loading label="正在加载页面…" />}>{page}</Suspense>
    </Workspace>
  </Permissions.Provider>{resetNotice}</>
}

createRoot(document.getElementById("root")!).render(<StrictMode><App /></StrictMode>)
