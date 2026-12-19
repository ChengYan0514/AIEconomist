export interface ManuscriptSection {
  id: string
  title: string
  hint: string
  body: string
}

export type CopilotMode = "outline" | "expand" | "review" | "polish"

export const INITIAL_SECTIONS: ManuscriptSection[] = [
  {
    id: "abstract",
    title: "摘要",
    hint: "凝练研究问题、识别策略与核心实证发现",
    body: "本文利用中国及主要经合组织经济体的企业级微观面板数据，结合高频政策冲击与准自然实验，检验劳动成本上升与货币政策紧缩在异质性企业间的叠加传导机制。",
  },
  {
    id: "intro",
    title: "一、引言",
    hint: "交代现实背景、文献缺口与边际贡献",
    body: "Raising the statutory minimum wage in low-wage local labor markets does not necessarily reduce aggregate employment, and instead primarily compresses the lower tail of the wage distribution. Moreover, unexpected monetary policy tightening transmits asymmetrically across firms, with financially constrained and younger firms reducing capital investment substantially more than unconstrained peers.",
  },
  {
    id: "literature",
    title: "二、文献综述",
    hint: "梳理两支核心文献脉络，可直接送入「参考文献自动标注」补全引文",
    body: "既有关于最低工资劳动力市场效应的研究主要沿两条主线展开：其一关注低薪岗位总量的净变化及下尾工资分布压缩；其二探讨企业在成本冲击下的非就业边际调整，如价格转嫁与工时重配置。",
  },
  {
    id: "hypothesis",
    title: "三、理论机制与研究假说",
    hint: "推导可检验的核心假说与异质性推论",
    body: "假说 1：在市场势力较强的本地劳动力市场中，适度提高最低工资主要提升低分位劳动报酬，不会引发显著的总就业收缩。\n\n假说 2：当紧缩性货币政策叠加劳动力成本上升时，融资约束较强且成立年限较短的企业资本开支降幅显著更大。",
  },
  {
    id: "empirical",
    title: "四、实证策略与数据",
    hint: "界定核心变量、识别方程与稳健性检验设计",
    body: "为缓解内生性偏误，本文采用多期交错双重差分（Callaway & Sant'Anna, 2021）结合高频货币政策意外冲击作为工具变量，控制行业-年份与地区-年份高维固定效应。",
  },
  {
    id: "conclusion",
    title: "五、结论与政策启示",
    hint: "总结实证结论并提出政策协同建议",
    body: "研究结果表明，最低工资政策与宏观货币周期之间存在显著的企业资产负债表交互效应，政策制定应兼顾中小微年轻企业的流动性缓冲。",
  },
]

export const COPILOT_MODES: { id: CopilotMode; label: string; plan: string[]; previewTitle: string; previewDiff: { removed: string; added: string } }[] = [
  {
    id: "outline",
    label: "大纲规划",
    plan: ["解析当前研究问题与核心因果链", "检索经管顶刊同类主题常见章节范式", "生成可展开的二级小节与识别策略检查表"],
    previewTitle: "建议补充的二级小节（示例预览）",
    previewDiff: {
      removed: "四、实证策略与数据（单节平铺）",
      added: "四、实证策略与数据 → 4.1 样本构造与指标定义 / 4.2 基准识别方程 / 4.3 平行趋势与异质性处理稳健性",
    },
  },
  {
    id: "expand",
    label: "段落扩写",
    plan: ["提取当前段落核心论断与经济学机制", "调用本地全文库检索支撑实证与反例", "生成带占位引文锚点的学术扩写建议"],
    previewTitle: "段落扩写 Diff 占位（示例预览）",
    previewDiff: {
      removed: "既有研究关注企业在成本冲击下的非就业边际调整。",
      added: "既有研究进一步识别了企业在成本冲击下的多维非就业边际调整，包括产品价格温和转嫁、内部工时结构重配置以及低效岗位向高生产率企业再分配。",
    },
  },
  {
    id: "review",
    label: "文献综述",
    plan: ["按主题聚类本地已入库期刊与因果图谱边", "对比不同识别方法（DID/IV/RDD）的结论分歧", "输出综述草稿并衔接「参考文献自动标注」"],
    previewTitle: "文献脉络整合建议（示例预览）",
    previewDiff: {
      removed: "按单篇论文顺序列举结论",
      added: "按「识别范式演进 → 异质性调节机制 → 尚未收敛的争论焦点」三段式组织综述，并自动关联本地全文证据。",
    },
  },
  {
    id: "polish",
    label: "润色审校",
    plan: ["检查因果措辞是否过度断言（相关 vs 因果）", "统一计量术语与顶刊学术表达风格", "标记缺少文献支撑的经验陈述"],
    previewTitle: "学术表达审校建议（示例预览）",
    previewDiff: {
      removed: "政策一定会显著导致企业投资崩塌。",
      added: "在控制行业-年份固定效应与企业前期趋势后，政策冲击与受约束企业资本投资增速下降呈统计显著负相关。",
    },
  },
]
