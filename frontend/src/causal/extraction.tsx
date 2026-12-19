import { Network, RefreshCw } from "lucide-react"
import { Button } from "../components/ui/button"
import { SectionHeader } from "../components/workspace"
import { usePermissions } from "../permissions"

import { CreateExtraction } from "./create-extraction"
import { ExtractionList, useExtractionList } from "./extraction-list"

export function CausalExtractionPage() {
  const { can } = usePermissions()
  const batches = useExtractionList()

  return <>
    <SectionHeader
      title="因果抽取"
      description="选择已匹配 Work 且已完成全文发布的论文。原始变量入库保持原流水线默认规则；标准变量入库使用映射结果。两种模式均保留原始证据与阶段产物。"
      actions={<>
        <Button type="button" variant="outline" onClick={batches.result.reload}><RefreshCw size={14} aria-hidden="true" />刷新列表</Button>
        <Button asChild variant="outline"><a href="/causal-graph"><Network size={15} aria-hidden="true" />因果知识图谱</a></Button>
      </>}
    />

    {can("CAUSAL_EXTRACT") && <CreateExtraction />}
    <ExtractionList batches={batches} />
  </>
}
