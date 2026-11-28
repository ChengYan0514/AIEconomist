# AI Economist · Academic Intelligence Design System

本文档记录 AI Economist 管理后台（Admin）全局 Design Tokens、双主题机制、布局规范与共享组件约定，以及科研客户端（Research）的主题作用域兼容策略。

---

## 1. 视觉方向与双端作用域

- **管理后台（Admin）**：采用理性、克制、高信息密度的冷白灰体系，依赖 1px 细边框与清晰层级组织数据，禁用大面积渐变、玻璃拟态、霓虹发光与厚重阴影。
- **科研客户端（Research）**：在 `.client-shell` 容器内独立定义温暖阅读色板（`#F8F7F4` 画布 / `#FFFFFF` 表面 / `#EAE7E1` 边框 / `#292524` 主文字 / `#78716C` 辅助文字 / `#A12830` 品牌红），与管理端深浅主题完全解耦，确保共享组件跨端一致可用。

---

## 2. Design Tokens 与双主题系统

主题通过 `frontend/index.html` 内联脚本在首帧渲染前初始化，结合 `frontend/src/components/theme.tsx`（`useTheme` / `ThemeToggle`）支持 **Light（默认）/ Dark / System** 三态切换与 `localStorage`（`aie.theme`）持久化，刷新无闪烁。

### 核心色彩变量（`frontend/src/styles.css`）

| Token | Light（默认） | Dark | 用途 |
| :--- | :--- | :--- | :--- |
| `--background` | `#F7F8FA` | `#101318` | 全局页面画布 |
| `--surface` | `#FFFFFF` | `#181D25` | 卡片、表格、内容区 |
| `--surface-secondary` | `#F8FAFC` | `#202631` | 表头、次级区块、工具栏底色 |
| `--sidebar` | `#F1F3F5` | `#151920` | 侧边栏背景 |
| `--border` | `#E2E5E9` | `#303744` | 1px 结构边框与分割线 |
| `--foreground` | `#182230` | `#E5EAF2` | 主文字 |
| `--muted-foreground` | `#64748B` | `#98A5B8` | 次要 / 辅助文字 |
| `--primary` / `--primary-hover` | `#243B53` / `#1B2E43` | `#345C9A` / `#416DAE` | 主操作按钮（文字 `#FFFFFF`） |
| `--brand` | `#A12830` | `#BB4249` | 学术深红，仅用于 Logo 与选中导航细指示条 |
| `--accent` / `--hover` / `--selected` | `#E1E8F0` / `#F1F5F9` / `#E7EEF7` | `#26374E` / `#242C38` / `#293B52` | 导航选中 / 悬停 / 行选中 |
| `--ring` | `#4B6B91` | `#7CA6E0` | 键盘 Focus 态 |

### 语义状态色（颜色 + 圆点 / 图标 + 文字并用）

| 语义 | Light（文字 / 背景） | Dark（文字 / 背景） | 典型状态 |
| :--- | :--- | :--- | :--- |
| **Success** | `#166534` / `#DCFCE7` | `#86EFAC` / `rgba(22,101,52,.28)` | 已发布全文、已完成、已抽取、正常 |
| **Processing** | `#1D4ED8` / `#EFF6FF` | `#93C5FD` / `rgba(29,78,216,.28)` | 处理中、抽取中、发布中（配轻量呼吸点） |
| **Warning** | `#92400E` / `#FEF3C7` | `#FCD34D` / `rgba(146,64,14,.30)` | 待导入全文、待审核、排队中、部分完成 |
| **Error** | `#B91C1C` / `#FEE2E2` | `#FCA5A5` / `rgba(185,28,28,.30)` | 处理失败、抽取失败、不可用、拒绝 |
| **Neutral** | `#64748B` / `#F1F5F9` | `#98A5B8` / `#202631` | 待解析、未抽取、已跳过、停用 |

### 字体、圆角与动效

- **UI 无衬线字体**：`--font-sans`（Inter / Geist / Noto Sans SC + 系统回退），管理后台全部标题、KPI 与正文统一使用无衬线。
- **品牌 Logo**：仅 `.brand strong` 保留 `--font-serif`。
- **等宽与数字对齐**：论文 ID、DOI、OpenAlex ID、依赖诊断与错误日志使用 `.mono`（`--font-mono`）；数值列统一 `.tabular-nums`。
- **字号层级**：主标题 `24px (600)`、模块标题 `17–18px (600)`、正文 `14px`、表格 `13.5px`、表头与标签 `12px`。
- **圆角与过渡**：严格限定 `4px`（`--radius-xs`）/ `6px`（`--radius-sm`）/ `8px`（`--radius-md`）；过渡时长 `100–200ms`，完整遵守 `prefers-reduced-motion: reduce`。

---

## 3. 核心布局与共享组件

| 组件 | 路径 | 关键能力 |
| :--- | :--- | :--- |
| `Workspace` / `PageHeader` | [workspace.tsx](file:///data/bak/javaCode/paperflow-v2/frontend/src/components/workspace.tsx) | 可折叠侧边栏（`232px` / `60px`，持久化）、`48px` 顶栏（面包屑 + `⌘K` 全局检索 + 主题切换）、轻量科研客户端入口 |
| `ThemeToggle` / `useTheme` | [theme.tsx](file:///data/bak/javaCode/paperflow-v2/frontend/src/components/theme.tsx) | Light / Dark / System 三态切换、系统主题监听与全局事件同步（驱动力导向图画布即时切换） |
| `StatusBadge` / `Chip` / `JobChip` | [shared.tsx](file:///data/bak/javaCode/paperflow-v2/frontend/src/components/shared.tsx) | 语义状态映射、运行态温和呼吸圆点、可选 Tooltip 解释前置未完成或失败原因 |
| `TableDensityControl` / `useTableDensity` | [shared.tsx](file:///data/bak/javaCode/paperflow-v2/frontend/src/components/shared.tsx) | 紧凑 / 默认 / 舒适三档表格行高切换并持久化至 `localStorage`（`aie.table.density`） |
| `Drawer` | [drawer.tsx](file:///data/bak/javaCode/paperflow-v2/frontend/src/components/drawer.tsx) | `580px` / `680px` 右侧抽屉、固定顶部 Tab 栏、`ESC` 关闭与焦点还原 |
| `Empty` / `TableSkeleton` / `Notice` | [shared.tsx](file:///data/bak/javaCode/paperflow-v2/frontend/src/components/shared.tsx) | 区分空数据/无搜索结果/无权限/报错状态；骨架屏占位；统一错误与提示横幅 |
| `CausalForceGraph` | [components.tsx](file:///data/bak/javaCode/paperflow-v2/frontend/src/causal/components.tsx) | 订阅 `useTheme()`，画布背景、节点、标签底板与因果边颜色自动适配浅/深双主题 |

---

## 4. 论文库标杆规范

- **分层筛选**：主栏外露高频筛选（关键词、全文状态、因果抽取状态），出版来源与年份区间收纳于「更多筛选」（生效时自动展开并显示计数），支持已选条件芯片移除与一键重置。
- **标题兜底**：标题缺失或等于哈希 ID 时，主标题显示「标题待解析」，下方以等宽字体截断展示 `paperId` 并附带一键复制按钮（不改动后端真实 ID）。
- **行级侧滑抽屉**：点击列表行或快览按钮打开 `580px` 抽屉，按「元数据 / 全文 / 因果关系 / OpenAlex / 日志」按需懒加载真实数据，保持列表滚动与分页状态。
- **上下文批量栏**：勾选论文后于表头下方出现 `.bulk-bar`，支持清除选择、批量处理与二次确认后的批量因果抽取。
