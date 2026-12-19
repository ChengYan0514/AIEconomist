interface QaSourcePreview {
  marker: number
  title: string
  authors: string
  venue: string
  year: number
  method: string
  excerpt: string
}

interface QaScenario {
  id: string
  title: string
  tag: string
  question: string
  summary: string
  paragraphs: { text: string; markers: number[] }[]
  methodNote: string
  sources: QaSourcePreview[]
}

export const QA_SCENARIOS: QaScenario[] = [
  {
    id: "min-wage",
    title: "最低工资对就业的异质性证据汇总",
    tag: "劳动经济学",
    question: "近十年顶刊实证文献中，最低工资上调对低薪岗位就业与工资分布的异质性影响有哪些核心共识与分歧？",
    summary: "核心共识：州级温和上调主要压缩工资分布下尾，对总体低薪岗位数量的净影响接近零；分歧集中在高涨幅城市市场及可贸易行业。",
    paragraphs: [
      {
        text: "基于 1979–2016 年美国 138 次显著州级最低工资上调的事件研究与分布堆叠法表明，调薪后五年内低薪就业岗位总量基本未缩减，但底层分位工资显著抬升，形成明显的下尾压缩效应。",
        markers: [1],
      },
      {
        text: "相比之下，针对单一城市大幅度提薪的微观工时追踪研究发现，虽然在职低薪雇员小时工资显著上升，但小微企业工作时长与新入职岗位弹性呈现较强异质性，提示企业边际调整可能经由工时与价格传导而非直接裁员。",
        markers: [2],
      },
    ],
    methodNote: "主流识别策略：Bunching 分布法、事件研究（Event Study）、合成控制与双重差分（DID）。",
    sources: [
      {
        marker: 1,
        title: "The Effect of Minimum Wages on Low-Wage Jobs",
        authors: "Cengiz, Dube, Lindner & Zipperer",
        venue: "Quarterly Journal of Economics",
        year: 2019,
        method: "Event Study / Bunching",
        excerpt: "Overall number of low-wage jobs remained essentially unchanged over the five years following the increase, while wages at the bottom rose sharply.",
      },
      {
        marker: 2,
        title: "Minimum Wage Increases, Wages, and Low-Wage Employment: Evidence from Seattle",
        authors: "Jardim, Long, Plotnick & van Inwegen",
        venue: "American Economic Review",
        year: 2022,
        method: "Synthetic Control / Micro-hours",
        excerpt: "Hourly wage gains concentrated among incumbent workers below the threshold, with heterogeneous hours responses across establishment sizes.",
      },
    ],
  },
  {
    id: "monetary-investment",
    title: "货币政策传导中的企业融资异质性",
    tag: "宏观金融",
    question: "紧缩性货币政策冲击通过企业资本投资传导时，年轻企业与受融资约束企业的反应机制有何差异？",
    summary: "高频货币冲击与企业微观资产负债表匹配显示，企业年龄、杠杆率与违约风险共同决定了投资通道的传导强度。",
    paragraphs: [
      {
        text: "高违约风险企业面临更高的边际融资斜率，但在常规紧缩冲击下，低杠杆企业反而因无违约溢价阻隔而对无风险利率变化更敏感，展现出非单调的资产负债表传导结构。",
        markers: [1],
      },
      {
        text: "进一步按企业年龄与股利支付划分样本后发现，不支付股利的年轻企业在意外加息后资本支出收缩幅度最大且持续时间最长，而成熟无约束企业的资本投资几乎不变。",
        markers: [2],
      },
    ],
    methodNote: "主流识别策略：高频利率期货意外冲击（High-Frequency Identification）+ 局部投影（Local Projections）。",
    sources: [
      {
        marker: 1,
        title: "Financial Heterogeneity and the Investment Channel of Monetary Policy",
        authors: "Ottonello & Winberry",
        venue: "Econometrica",
        year: 2020,
        method: "High-Frequency Shock + Panel LP",
        excerpt: "Documenting substantial heterogeneity in capital investment responses across firms with differing default risk and leverage profiles.",
      },
      {
        marker: 2,
        title: "Monetary Policy, Corporate Finance, and Investment",
        authors: "Cloyne, Ferreira, Froemel & Surico",
        venue: "Review of Economic Studies",
        year: 2023,
        method: "Proxy SVAR / Firm Microdata",
        excerpt: "Younger non-dividend-paying firms exhibit the largest and most persistent contraction in capital expenditure following unexpected tightening.",
      },
    ],
  },
  {
    id: "did-industrial",
    title: "DID 在产业政策评估中的识别演进",
    tag: "计量方法",
    question: "交错双重差分（Staggered DID）在产业与区域政策评估中容易遇到哪些偏误，近期顶刊推荐采用哪些稳健估计量？",
    summary: "当处理效应存在动态异质性时，传统双向固定效应（TWFE）可能给已处理组赋予负权重，需改用群组时间平均处理效应或插补估计量。",
    paragraphs: [
      {
        text: "在多期交错政策试点场景下，传统 TWFE 回归隐含将早处理组作为晚处理组对照组的比较，若政策效应随时间累积演变，可能扭曲估计符号并夸大显著性。",
        markers: [1],
      },
      {
        text: "近年实证规范普遍建议报告 Callaway–Sant'Anna 群组-时间 ATT、Sun–Abraham 交互加权估计量以及平行趋势敏感度检验，并结合因果知识图谱核查同类政策识别设计。",
        markers: [2],
      },
    ],
    methodNote: "推荐稳健方案：CS-DID、Sun-Abraham IW、Borusyak–Jaravel–Spiess 插补估计与 Rambachan–Roth 敏感度边界。",
    sources: [
      {
        marker: 1,
        title: "Difference-in-Differences with Variation in Treatment Timing",
        authors: "Goodman-Bacon",
        venue: "Journal of Econometrics",
        year: 2021,
        method: "TWFE Decomposition",
        excerpt: "Decomposes two-way fixed effects DD into weighted averages of all two-group/two-period comparisons, identifying negative-weight bias.",
      },
      {
        marker: 2,
        title: "Difference-in-Differences with Multiple Time Periods",
        authors: "Callaway & Sant'Anna",
        venue: "Journal of Econometrics",
        year: 2021,
        method: "Group-Time ATT",
        excerpt: "Proposes identification and aggregation of group-time average treatment effects robust to dynamic treatment effect heterogeneity.",
      },
    ],
  },
]
