import { BookOpen, ClipboardList, Database, ExternalLink, FileText, Network, ScanText } from "lucide-react"
import { useState } from "react"
import { api, errorMessage, jobPath, paperPath } from "../api"
import { Drawer } from "../components/drawer"
import { CopyButton, isUnparsedPaperTitle, Notice, shortId } from "../components/shared"
import { Button } from "../components/ui/button"
import { usePermissions } from "../permissions"
import { navigate } from "../router"
import type { Job, JobKind, Paper } from "../types"
import { DrawerCausal, DrawerLogs, DrawerMetadata, DrawerOpenAlex, DrawerText } from "./quick-drawer-tabs"

type DrawerTab = "metadata" | "text" | "causal" | "openalex" | "logs"

export function PaperQuickDrawer({ paper, onClose }: { paper: Paper; onClose: () => void }) {
  const { can, canJob } = usePermissions()
  const canReadContent = can("CONTENT_READ")
  const canReadCausal = can("CAUSAL_READ")
  const canReadLogs = can("PAPER_READ") && can("JOB_READ")

  const [tab, setTab] = useState<DrawerTab>("metadata")
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState("")

  const path = paperPath(paper.paperId)
  const unparsed = isUnparsedPaperTitle(paper.title, paper.paperId)

  async function run(kind: JobKind) {
    setBusy(true)
    setError("")
    try {
      const job = await api<Job>("/jobs", { method: "POST", body: JSON.stringify({ kind, paperIds: [paper.paperId] }) })
      onClose()
      navigate(jobPath(job.jobId))
    } catch (reason) {
      setError(errorMessage(reason))
    } finally {
      setBusy(false)
    }
  }

  const tabs: { id: DrawerTab; label: string; icon: typeof FileText; show: boolean }[] = [
    { id: "metadata", label: "元数据", icon: FileText, show: true },
    { id: "text", label: "全文", icon: BookOpen, show: canReadContent },
    { id: "causal", label: "因果关系", icon: Network, show: canReadCausal },
    { id: "openalex", label: "OpenAlex", icon: Database, show: true },
    { id: "logs", label: "日志", icon: ClipboardList, show: canReadLogs },
  ]

  return <Drawer
    title={unparsed ? "标题待解析" : paper.title!}
    subtitle={
      <span className="inline-flex flex-wrap items-center gap-x-2 gap-y-1">
        <span>{paper.authors?.replaceAll(";", " · ") || "作者未登记"}</span>
        <span className="paper-id-chip" title={paper.paperId}>
          <span>{shortId(paper.paperId)}</span>
          <CopyButton value={paper.paperId} label="复制论文 ID" compact />
        </span>
      </span>
    }
    onClose={onClose}
    width="md"
    tabs={
      <>
        {tabs.filter((t) => t.show).map(({ id, label, icon: Icon }) => (
          <button
            key={id}
            type="button"
            role="tab"
            aria-selected={tab === id}
            onClick={() => setTab(id)}
          >
            <Icon size={13.5} aria-hidden="true" />
            {label}
          </button>
        ))}
      </>
    }
    footer={<div className="drawer-action-row">
      <Button asChild size="sm">
        <a href={path} onClick={onClose}>打开完整详情页<ExternalLink size={13} aria-hidden="true" /></a>
      </Button>
      {!paper.archived && canJob("PARSE") && paper.hasOriginal && paper.originalType === "PDF" && (
        <Button type="button" variant="outline" size="sm" disabled={busy} onClick={() => run("PARSE")}>
          <ScanText size={13.5} aria-hidden="true" />{paper.status === "PUBLISHED" || paper.latestParseId ? "重新解析" : "开始解析"}
        </Button>
      )}
      {!paper.archived && canJob("MATCH") && !paper.matchedWorkId && (
        <Button type="button" variant="outline" size="sm" disabled={busy} onClick={() => run("MATCH")}>
          <Database size={13.5} aria-hidden="true" />匹配 OpenAlex
        </Button>
      )}
    </div>}
  >
    <div className="drawer-stack">
      {error && <Notice error>{error}</Notice>}

      {tab === "metadata" && <DrawerMetadata paper={paper} />}
      {tab === "text" && canReadContent && <DrawerText paper={paper} />}
      {tab === "causal" && canReadCausal && <DrawerCausal paper={paper} onClose={onClose} />}
      {tab === "openalex" && <DrawerOpenAlex paper={paper} />}
      {tab === "logs" && canReadLogs && <DrawerLogs paper={paper} onClose={onClose} />}
    </div>
  </Drawer>
}
