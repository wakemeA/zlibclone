# ZLibClone「分类」UI 设计逻辑说明（供独立 review）

- 项目：ZLibClone（Android，纯 Java / framework，原基于 v1.2.0 撰写，**已同步至 v1.3.0+ / versionCode 10 实际实现**）
- 文档目的：把「书库 → 分类」**当前实际实现**的 UI 结构、交互、状态、数据流与可复现证据整理成自包含说明，交给其他 AI / 设计同学 review
- 初版编写时间：2026-11-07；同步更新说明：纳入 v1.2.1 分类 UI/UX 改造（`ChromeHost` 紧凑顶栏、固定 48dp 双段面包屑、列表/网格双骨架、9 个预创建语言 Chip、`alpha=0.4f` 切语言过渡、64 容量 `MAPPING_CACHE` 与可取消映射弹窗）及 v1.3.0+ 加固（`Task.runSlow` 慢池隔离、静态 `ViewHolder`、配置变更状态保存、跨 Tab 服务器切换失效广播）。
- 说明边界：本文是**按现有代码与布局做的静态整理**，不是产品提案。文中第 12 节保留了原 v1.2.0 review 候选问题清单并标注了 v1.2.1–v1.3.0+ 的解决状态。线框图是按布局参数推导的示意图，不是真实截图。

---

## 0. 一句话摘要

「分类」不是独立页面，而是**书库页内容区的一个可切换视图**（与「热门 / 猜你喜欢」并列的分段）。分类视图内部是三层钻取：**一级分类目录 → 该分类的二级分类列表（首行「全部」）→ 分类书单（语言筛选 + 分页 + 书籍网格）**；返回键逐层回退，回到一级目录再按返回会切回「热门」。数据来自网页分类目录，页面级状态分为骨架、列表、网格、空结果、失败五类，其中失败再细分网络失败 / 需要完成网页验证 / 页面结构变化 / 分类不存在。

---

## 1. 背景与目标（review 需要的上下文）

- 书库原先只有「热门 / 分类 / 猜你喜欢」三个分段；v1.1.4 分类段因「/eapi 无分类数据」降级为不可用说明页。
- v1.2.0 改为**网页分类目录 → 原生分类界面**：网站 `/categories` 提供 39 个一级分类、802 个二级分类；分类书单每页 50 本、网站最多 3 页（约 150 本）。
- 产品硬约束（review 时请按这些标准检查 UI 是否表达正确）：
  1. 分类与语言是 **AND**；默认不限语言；切换分类/语言必须重置分页；下一页必须保留分类+语言；
  2. 简体中文（`chinese`）与繁体中文（`traditional chinese`）是**两个独立筛选值**，界面不能把两者混成一个参数；目前 UI 也**没有**「中文（简+繁）」合并入口；
  3. 空结果、网络失败、需要网页验证、页面结构变化、分类不存在**必须是不同状态**，不能统一显示「当前书源暂未提供内容分类」；
  4. 普通用户页面不展示接口名、JSON 字段、解析器堆栈；
  5. 分类浏览最多只能到网站给的 3 页，不得暗示「全库」；
  6. 未映射成功的书可以打开网页详情，但不能假装 App 内原生详情可用。

---

## 2. 全局信息架构

```
底部导航（常驻，MainActivity）
├── 书库（LibraryView，本功能所在）
│   ├── 页面标题「书库」（26sp）
│   ├── 搜索框（48dp，全库搜索用）
│   ├── 分段栏「热门 / 分类 / 猜你喜欢」（36dp）
│   └── 内容区（FrameLayout fl_library_content，weight=1）
│       ├── 热门/猜你喜欢：书封网格 gv_library + 骨架/空/失败
│       └── 分类：CategoryView（运行时动态 add，覆盖整个内容区）
│           ├── L0 一级分类目录
│           ├── L1 二级分类列表
│           └── L2 分类书单（语言筛选 + 分页 + 网格）
├── 我的书籍
├── 阅读
└── 我的
```

关键点：

- 分类视图**替换书库内容区**，并通过 `CategoryView.ChromeHost` 与书库顶栏联动（v1.2.1+）：
  - **L0 一级分类目录**：保留完整书库顶栏（26sp「书库」标题 + 48dp 全库搜索框 + 36dp 分段栏）；L0 隐藏重复的分类标题和面包屑，仅展示副标题提示（「共 N 个一级分类 · 部分未分类书籍可通过顶部搜索查找」）。
  - **L1 二级分类 / L2 分类书单**：回调 `LibraryView.setChromeCompact(true)` 隐藏 26sp 书库标题与搜索框，顶部仅保留 36dp 分段栏 + 固定 48dp 双段面包屑，释放首屏内容空间；离开分类（切回热门/猜你喜欢或进入搜索）自动恢复完整顶栏。
- 分类视图由 `LibraryView` 在初始化时 `new CategoryView(context, chromeHost)` 并 `addView` 到 `fl_library_content`，默认隐藏；点「分类」分段时显示，其它分段隐藏。
- 分类视图的树只在**第一次**显示时通过慢池 `Task.runSlow(...)` 请求（`CategoryView.onShown()`）；切走再切回保留内存状态与 L0/L1 滚动位置；横竖屏/配置变更时通过 `MainActivity` 转发 `saveState(Bundle)` / `restoreState(Bundle)` 保留分类层级路径与语言筛选值；在「我的」修改服务器地址后由 `MainActivity.notifyServerChanged()` 触发重置并清空 `MAPPING_CACHE`。

---

## 3. 三层页面的线框示意（按布局参数推导，非截图）

### 3.1 L0 一级分类目录

```
┌──────────────────────────────────────────────┐
│ 书库                                   26sp  │  ← 完整顶栏（L0 显示，L1/L2 收紧隐藏）
│ ┌──────────────────────────────────────────┐ │
│ │ 🔍 搜索书名、作者或 ISBN        搜索     │ │  ← 全库搜索框（L0 显示，L1/L2 隐藏）
│ └──────────────────────────────────────────┘ │
│ [  热门  ][  分类  ][ 猜你喜欢 ]              │  ← 分段栏，「分类」选中
│                                              │
│ 共 39 个一级分类 · 部分未分类书籍可通过顶部  │  ← 12sp Caption（L0 隐藏重复标题与面包屑）
│ 搜索查找。                                   │
│                                              │
│ 艺术                                 20 类 › │  ← 行：中文名 / 英文原名·数量 / 箭头
│ Arts                                         │
│ 天文学                               12 类 › │
│ Astronomy                                    │
│ 传记与回忆录                         24 类 › │
│ Biography & Autobiography                    │
│ …（共 39 行，垂直滚动）                       │
└──────────────────────────────────────────────┘
```

- 行：`row_category.xml`，`CategoryRowAdapter` 使用静态 `ViewHolder` 复用视图，左侧两行文本（标题 15sp、副标题 12sp），右侧数量（12sp）+ 16dp 箭头；整行可点。
- 有中文映射的：标题=中文名，副标题=网站英文原名；没有中文映射的：标题=网站原名，副标题隐藏。
- 数量=该一级分类下的二级分类数（`N 类`），不是书目数。
- L0 隐藏面包屑与重复的「分类」标题、无语言筛选；分类树尚未加载完成时不展示「共 0 个一级分类」。

### 3.2 L1 二级分类列表（以「历史」为例，紧凑顶栏）

```
│ [  热门  ][  分类  ][ 猜你喜欢 ]              │  ← 紧凑顶栏：仅保留 36dp 分段栏
│ ‹ 全部分类                                   │  ← 固定 48dp 双段面包屑（可直达 L0）
│ 历史                                         │  ← 一级分类中文名 16sp
│ 原名：History · 共 22 个二级分类              │  ← 12sp Caption
│                                              │
│ 浏览全部 · 历史                              │  ← 首行：进入该一级分类自身书单
│ 历史                                         │
│ 中国史                               40084 本 ›│
│ Chinese History                              │
│ 世界史                               49216 本 ›│
│ World History                                │
│ …（22 行）                                    │
```

- 固定的第一行「浏览全部 · 一级分类」= 该一级分类自身的书单（`Category.sourceUrl = /category/17`）；
- 子分类行：标题=中文名/原名，副标题=有中文名时显示英文原名、否则显示「虚构类 / 非虚构类」（来自网站 `data-type`），右侧=书目数（网站计数，**不随语言筛选变化**）；
- 本层无语言筛选、无网络请求（数据在分类目录树里一次性拿到），返回 L0 时精准恢复 L0 滚动位置。

### 3.3 L2 分类书单（以「历史 → 中国史」为例，紧凑顶栏）

```
│ [  热门  ][  分类  ][ 猜你喜欢 ]              │  ← 紧凑顶栏：仅保留 36dp 分段栏
│ ‹ 全部分类   / 历史                          │  ← 固定 48dp 双段面包屑（支持跨级回 L0 或回 L1）
│ 历史 / 中国史                                 │  ← 子分类显示「父 / 子」；点「浏览全部」显示「历史 · 全部」
│ 第 1/3 页 · 已加载 50 本 · Chinese History    │  ← 分页状态 + 网站原名（有中文映射时）
│ [全部语言] [简体中文] [繁体中文] [英语] …→   │  ← 横向滚动 9 个预创建 Chip（48dp 热区 / 32dp 胶囊）
│                                              │
│ ┌────────┐ ┌────────┐                        │
│ │ 封面   │ │ 封面   │                        │  ← 复用书库 BookAdapter 卡片
│ │ 书名   │ │ 书名   │                        │     2 列（宽屏 ≥600dp 时 3 列）
│ │ 作者   │ │ 作者   │                        │
│ └────────┘ └────────┘                        │
│ …（每页 50 本，滚动触底自动加载下一页）        │
│    正在加载更多… / 末页尾注提示（底部）        │
└──────────────────────────────────────────────┘
```

- 标题规则：点二级分类 → `父中文名 / 子中文名`；点首行「浏览全部」→ `一级分类 · 全部`（与 L1 清晰区分）。
- 副标题规则：有数据后显示「第 p/total 页 · 已加载 n 本」，有中文映射时追加「 · 网站原名」；加载中显示「正在加载分类书单…」。
- 语言 chips（9 个，由 `row_language_chip.xml` 预创建，外层 48dp 触控热区 + 内层 32dp 胶囊，选中主色加粗并自动平滑居中）：切语言时**保留旧书单并以 `alpha=0.4f` 过渡**（禁用滚动/点击），避免骨架闪烁，结果返回后恢复并滚回顶部。
- 末页尾注：加载到最后一页时底部显示「已展示该分类前 N 本精选藏书 · 更多书籍请使用顶部搜索」。
- 书单卡片点击：先查 `MAPPING_CACHE`（容量 64 的 `LruCache<String, Book>`）；未命中时走慢池 `Task.runSlow` 执行 `BookMapper.mapToNative()` 并弹出**可取消加载弹窗**（取消递增 `mappingToken` 丢弃回调）；映射失败弹窗引导至浏览器网页详情。

---

## 4. 视图树与 id 契约（review 可对照布局文件）

### 4.1 `view_categories.xml`（336 行，v1.2.1+）

```
LinearLayout ll_categories_root（vertical，match_parent，bg @color/paper）
├── LinearLayout ll_cat_breadcrumb（horizontal，固定高度 @dimen/breadcrumb_height=48dp，marginStart 12，marginTop 4，L0 隐藏）
│   ├── TextView btn_cat_back_root（minHeight 48dp，TextAppearance.ZL.Breadcrumb，「‹ 全部分类」→ 直达 L0）
│   └── TextView btn_cat_back_parent（minHeight 48dp，TextAppearance.ZL.Breadcrumb，「/ 一级分类」→ 回 L1，L2 显示）
├── TextView tv_cat_title（Section 16sp bold，marginH 20，marginTop 4，maxLines=1，L0 隐藏）
├── TextView tv_cat_subtitle（Caption 12sp，marginH 20，marginTop 8，maxLines=2）
├── HorizontalScrollView hsv_cat_languages（minHeight @dimen/chip_touch_height=48dp，paddingH 20，默认 gone）
│   └── LinearLayout ll_cat_languages（横向，预创建 9 个 row_language_chip.xml）
└── FrameLayout fl_cat_content（weight=1，marginTop 8）
    ├── ListView lv_cat_categories（divider 1dp，paddingH 20，paddingBottom 20）
    ├── GridView gv_cat_books（2 列/宽屏 3 列，spacing 12，paddingH 20；默认 gone）
    ├── LinearLayout ll_cat_skeleton（骨架容器，按层级切换两种形态；默认 gone）
    │   ├── LinearLayout ll_cat_skeleton_list（L0 列表骨架：4 条 @dimen/skeleton_row_height=60dp 横条）
    │   └── LinearLayout ll_cat_skeleton_grid（L2 网格骨架：2 行×2 列 @dimen/skeleton_card_height 卡片占位）
    ├── LinearLayout ll_cat_empty（icon 40dp + Section 标题 + Caption 说明 + GhostButton；默认 gone）
    ├── LinearLayout ll_cat_error（icon 40dp + Section 标题 + Caption 说明 + GhostButton 重试；默认 gone）
    └── TextView tv_cat_loading_more（底部提示：加载更多 / 切换语言中 / 分页结束尾注；默认 gone）
```

### 4.2 `row_category.xml`（53 行）

```
LinearLayout（horizontal，minHeight 48dp，paddingV 12，selectableItemBackground）
├── LinearLayout（weight=1，vertical）
│   ├── TextView tv_row_category_title（Body 15sp，maxLines=1，ellipsize=end）
│   └── TextView tv_row_category_subtitle（Caption 12sp，marginTop 2，maxLines=1）
├── TextView tv_row_category_count（Caption 12sp，marginStart 12）
└── ImageView iv_row_category_chevron（16dp，ic_chevron_right，tint ink_secondary，contentDescription=null）
```

### 4.3 复用组件

- 书单网格直接复用 `BookAdapter` + `row_book_card.xml`（封面 3:4、书名最多 2 行、作者 1 行），与书库热门/搜索卡片完全一致。
- 按钮复用 `@style/Widget.ZL.GhostButton`；标题/面包屑/正文/说明复用 `TextAppearance.ZL.Section / Breadcrumb / Body / Caption`。
- 语言 chip 使用独立布局 `row_language_chip.xml`，在 `CategoryView.createLanguageChips()` 中一次性预创建 9 个（详见 §5.3）。

---

## 5. 视觉规格（精确到当前 v1.3.0+ 实现）

### 5.1 设计 token 使用

| 项 | 值 | 用在哪 |
|---|---|---|
| 页面底色 | `@color/paper` #FAF8F3 | 分类视图根布局 |
| 主色 | `@color/primary` #2F5D4D | 面包屑返回文字、chips 选中文字、GhostButton |
| 正文/辅助 | `@color/ink` #222822 / `@color/ink_secondary` #5F685F | 标题正文 / 副标题、数量、箭头 |
| 分割线 | `@color/divider` #E6E2D8 | 列表 1dp 分割线、空/错态图标 tint |
| 选中底 | `@color/selected_bg` #E8F0EA | chips 选中胶囊背景 |
| 页边距 | `@dimen/screen_margin` = 20dp | 标题/副标题/列表/网格/chips 左右 |
| 间距 | `@dimen/space_4/8/12/16/20/24/32` | 全部间距 |
| 触控下限 | `@dimen/touch_min` = 48dp | 面包屑高度、语言 chip 热区高度、按钮 minHeight |
| 字号 | 标题 16sp bold（Section）/ 正文 15sp / 说明 12sp | 见各层 |
| 圆角 | 卡片 16dp（复用书库卡片），chips 胶囊圆角 | — |

所有颜色均走 `@color/*`，布局里没有硬编码色值。

### 5.2 关键尺寸与对齐

- 分类视图整体左右内边距 20dp；面包屑行 `marginStart=12dp`，`btn_cat_back_root` 自身 `paddingStart=8dp`，所以**返回文字视觉左缘=20dp**，与标题/副标题对齐；已移除 v1.2.0 的右侧「网页分类目录」来源标签。
- 面包屑行高：固定 `@dimen/breadcrumb_height = 48dp`（L0 隐藏整个面包屑与重复标题，同时顶栏为完整书库 chrome；L1/L2 切换为紧凑顶栏 + 固定 48dp 双段面包屑，层级间切换不再发生 32dp 跳动）。
- 列表行实际高度 ≈ 15sp 标题 + 2dp + 12sp 副标题 + 上下 padding 12dp×2 ≈ 60dp（minHeight 48dp 是下限）。
- 书单网格：手机 2 列，屏幕宽 ≥600dp 时 3 列（`CategoryView.resolveColumns`）；列表/网格左右 20dp、底部 20dp、`clipToPadding=false`。
- 双形态骨架：容器 `ll_cat_skeleton` 按当前层级切换——L0 展示 `ll_cat_skeleton_list`（4 条 `@dimen/skeleton_row_height = 60dp` 横条），L2 展示 `ll_cat_skeleton_grid`（2 行 × 2 列 `@dimen/skeleton_card_height` 卡片占位，与书封网格形态一致）。

### 5.3 语言 chips（`row_language_chip.xml` 预创建，48dp 触控热区）

- 9 个，顺序固定：**全部语言 / 简体中文 / 繁体中文 / 英语 / 日语 / 俄语 / 法语 / 德语 / 西班牙语**（值：`"" / chinese / traditional chinese / english / japanese / russian / french / german / spanish`）。
- 每个 chip 由 `CategoryView.createLanguageChips()` 从 `row_language_chip.xml` 一次性预创建：外层触控容器高度 `@dimen/chip_touch_height = 48dp`（满足 48dp 触控下限），内层胶囊视觉高度 32dp。
- 切换语言时仅通过 `updateLanguageChips()` 更新 `setSelected(selected)` 与字重（选中主色加粗、未选中次要墨色），**不再重建 View**；并通过 `scrollSelectedLanguageToCenter()` 自动平滑居中到可视区。
- `contentDescription` = 「语言名」+ 选中时「，已选中」；位于 `HorizontalScrollView` 内横向滚动，无「更多语言」入口。

---

## 6. 交互逻辑

### 6.1 层级导航矩阵

| 当前层级 | 操作 | 结果 |
|---|---|---|
| L0 一级目录 | 点任意分类行 | 记录 L0 滚动位置，进入 L1（紧凑顶栏，本地数据，无网络） |
| L1 二级列表 | 点首行「浏览全部 · 一级分类」 | 记录 L1 滚动位置，进入 L2，书单=该一级分类自身（不限语言） |
| L1 | 点子分类行 | 记录 L1 滚动位置，进入 L2，书单=该子分类（不限语言） |
| L2 书单 | 点面包屑「/ 一级分类」或系统返回 | 作废在途请求，回 L1 并恢复 `l1ScrollIndex / l1ScrollTop` 滚动位置 |
| L2 / L1 | 点面包屑「‹ 全部分类」 | 作废在途请求，直达 L0 并恢复 `l0ScrollIndex / l0ScrollTop` 滚动位置（支持跨级返回） |
| L0 | 按系统返回键 | 退出分类，切回「热门」分段（优先复用内存热门榜单缓存，不重复请求） |
| L2 | 点语言 chip | 保留旧书单并以 `alpha=0.4f` 过渡（禁用点击/滚动），从第 1 页请求新语言并替换回顶 |
| L2 | 滚动到接近底部 | 若还有下一页且未在加载，自动请求下一页（阈值：最后可见项 + 4 ≥ 总数） |
| L2 | 点书籍卡片 | 原生详情（hash 已就绪或命中 `MAPPING_CACHE`）或「可取消弹窗映射 → 原生 / 网页详情」（见 §6.4） |

补充：双段面包屑支持 L2 → L0 跨级直达与 L2 → L1 返回，返回上一级时会精准恢复 L0/L1 的 `ListView` 滚动位置并递增 `requestToken` 作废在途请求。

### 6.2 语言筛选

- 只在 L2 出现；默认「全部语言」；切换分类（L1→L2）时语言强制回到「全部语言」（`openBooks()` 里 `language=""`）。
- 切换语言后：保留现有书单网格并以 `alpha=0.4f` 过渡（禁止误点与滚动，底部提示切换语言中），不再清空闪烁回骨架；请求成功后整体替换 `BookAdapter` 数据、恢复 `alpha=1.0f` 并滚回列表顶部；若原本无旧数据则显示网格骨架。
- 加载过程中切换其它 chip 会递增 `requestToken`，旧响应自动丢弃，不会覆盖新结果。
- 语言与分类是 AND：请求 URL 形如 `/category/17/History/s/?languages%5B0%5D=chinese&page=2`。
- 简/繁分开，不合并；没有「中文 = 简体 OR 繁体」选项。

### 6.3 分页

- 每页 50 本；网站 `pagesTotal` 实测 3（一级分类「历史」、子分类「历史小说」、筛选后都一样是 3 页）。
- `hasMore = current < totalPages`；滚动触底条件：`firstVisibleItem + visibleItemCount + 4 >= totalItemCount`（阈值 4）。
- 下一页 URL 优先用**上一页 HTML 里 `pagerOptions.baseUrl`**（自带分类与语言参数，`%number%` 替换），而不是客户端自己拼；首屏 URL 由客户端按分类页 HTML 里 `searchForm.action`（存入 `volatile Category.searchBase`）构造。
- 底部提示（`tv_cat_loading_more`）：追加分页时显示「正在加载更多…」；加载到最后一页后显示尾注（`@string/category_end_hint`：「已展示该分类前 N 本精选藏书 · 更多书籍请使用顶部搜索」）。
- 分页失败：保留已加载书单，仅 toast 错误文案，不回退到错误页。
- 旧响应保护：所有分类请求（树/书单/语言/故障切换）共用递增 `requestToken` 与宿主生命周期守卫，过期回调直接丢弃。

### 6.4 书籍点击 → 详情

```
点击卡片
├─ Book.hash 非空（已是原生书籍）→ BookDetailActivity.open(...)
├─ 命中 MAPPING_CACHE（LruCache 容量 64）→ 直接 BookDetailActivity.open(cached)
└─ Book.hash 为空且未命中缓存（网页书目）
   ├─ 递增 mappingToken，弹出可取消加载弹窗（AlertDialog）
   ├─ 慢池 Task.runSlow 执行 BookMapper.mapToNative(book)（eapi 搜索 → ID 全等 → 详情 → terms_hash 校验）
   ├─ 用户取消弹窗 → cancelMapping(token) 递增 mappingToken，在途回调自动丢弃
   ├─ 成功 → 写入 MAPPING_CACHE → BookDetailActivity.open(verifiedBook)
   └─ 失败 → AlertDialog：
        标题「网页详情」
        正文「该书籍暂时无法在应用内打开原生详情，可在浏览器查看网页详情。」
        按钮：取消 / 在浏览器打开
        （webUrl 为空 → toast「该书籍缺少可打开的详情地址」；无浏览器 → toast「没有可用的浏览器」）
```

- 映射等待有明确的可取消加载弹窗，且结果按 `BookMapper.cacheKey(book)` 缓存于容量 64 的 `MAPPING_CACHE`（切换服务器时随 `onServerChanged()` 一并 `evictAll()` 清空）。
- 「在浏览器打开」会离开 App（不做内置 WebView，网页详情页有 513 浏览器验证）。

### 6.5 分类与全局搜索的互切

书库顶部搜索框在 L0 显示（L1/L2 紧凑顶栏隐藏；返回 L0 或切回热门即可使用）：

1. 输入关键词搜索 → `searchMode=true`，分段栏隐藏，**分类视图隐藏**，内容区显示全库搜索结果的网格；
2. 搜索态清空/返回 → 恢复进入搜索前的 `rankMode`（=分类），分类视图重新显示，**内部层级/语言/页/滚动位置原样保留**（不重新请求）；
3. L0 副标题与 L2 末页尾注均提示「部分未分类书籍 / 更多书籍请使用顶部搜索查找」。

### 6.6 状态保留策略

| 动作 | 分类视图状态 |
|---|---|
| 分类 ↔ 热门/猜你喜欢 分段切换 | 保留（视图隐藏但实例与数据都在） |
| 切到其它底部 tab 再回书库 | 保留 |
| 从分类打开书籍详情再返回 | 保留（详情是独立 Activity，CategoryView 未销毁） |
| 屏幕旋转 / 配置变更重建 Activity | 通过 `saveState(Bundle)` / `restoreState(Bundle)` 保留 `level / parentId / categoryId / language`，分类树就绪后自动恢复层级与语言筛选 |
| 在「我的」切换服务器地址 | 经 `MainActivity.notifyServerChanged()` 广播触发 `onServerChanged()`：重置层级/缓存/清空 `MAPPING_CACHE` 并在可见时重新加载 |
| 搜索再清空 | 保留（见 §6.5） |

---

## 7. 状态机

### 7.1 状态定义

| 状态 | 触发 | 显示 | 隐藏 | 可用操作 |
|---|---|---|---|---|
| `skeleton` 骨架 | 首次加载分类目录 / 首次进入书单（无旧书单）/ 重试 | `ll_cat_skeleton`（L0 列表骨架 `ll_cat_skeleton_list`；L2 网格骨架 `ll_cat_skeleton_grid`） | 列表、网格、空、失败、加载更多 | 面包屑返回；语言 chips（L2） |
| `list` 列表 | 分类目录加载成功 / 进入 L1 | `lv_cat_categories` | 其余全部 | 点行、面包屑返回、系统返回 |
| `content` 网格 | 书单加载成功且有书 | `gv_cat_books`（+ 分页追加；切语言时保留旧书单 `alpha=0.4f` 过渡） | 其余全部 | 滚动加载、点书、切语言、面包屑返回 |
| `empty` 空结果 | 书单返回明确「无结果」或有效书为 0 | `ll_cat_empty` | 其余全部 | 有语言→「全部语言」按钮；无语言→「刷新」按钮 |
| `error` 失败 | 分类目录或书单请求失败 | `ll_cat_error` | 其余全部 | 「重试」（`retryWithFailover()`：服务器侧失败先自动切镜像再重试） |
| `loadingMore` / 尾注 | 追加分页 / 切换语言中 / 末页结束 | 底部 `tv_cat_loading_more` | — | 继续滚动或顶部搜索 |

### 7.2 失败状态的文案细分（`CategoryView.categoryErrorMessage`）

| 异常类型 | 用户可见文案 | 重试行为 |
|---|---|---|
| 网络失败（`ERROR_NETWORK`） | 网络连接失败，请检查网络后重试。 | 重试（先 `retryWithFailover()` 自动切备用镜像） |
| 网页验证（`ERROR_CHALLENGE`） | 需要完成网页验证：网站要求先通过访问验证，请稍后重试。 | 重试（先 `retryWithFailover()` 自动切备用镜像） |
| 分类不存在（`ERROR_NOT_FOUND`） | 这个分类在网站上不存在或已调整。 | 直接重试当前站点（不切镜像） |
| 页面结构变化（`ERROR_PARSE`） | 页面结构变化：暂时无法解析分类页面，请稍后重试。 | 重试（先 `retryWithFailover()` 自动切备用镜像） |
| 其它（非数据源异常） | `Ui.errorText(e)` 的中文网络提示（为空时用「分类加载失败，请稍后重试。」） | 重试（先 `retryWithFailover()` 自动切备用镜像） |

- 错误态共用一个标题「分类加载失败」，图标 `ic_refresh`，按钮「重试」；
- 不向用户展示接口名、HTTP 状态码、解析器堆栈、镜像域名等技术细节；
- `retryWithFailover()` 具备 `loading` 防重入、`requestToken` 与 `activity.isFinishing() || activity.isDestroyed()` 守卫，切换镜像后同步更新 `Api.get().setBase(base)` 与本地 `baseUrl`。

### 7.3 空状态（仅 L2）

| 场景 | 标题 | 说明 | 按钮 |
|---|---|---|---|
| 选了语言后无结果 | 当前条件没有结果 | 可以换个分类或语言试试；部分书籍尚未分类，可通过搜索查找。 | **全部语言**（点=清掉语言，重新请求） |
| 不限语言但该分类无书 | 当前条件没有结果 | 这个分类暂时没有可展示的书；部分书籍尚未分类，可通过搜索查找。 | **刷新**（点=重试第 1 页） |

---

## 8. 数据流（供 review 判断 UI 与数据是否匹配）

```
用户点「分类」分段
  → LibraryView.showCategoriesMode()：隐藏书库各状态、显示 CategoryView、按层级同步 ChromeHost
  → CategoryView.onShown()（仅首次）→ loadTree()
      → Task.runSlow(WebCategorySource.fetchTree())
      → 成功：baseUrl + 39 个 Category（含 children）→ renderRoot() → list 状态（若有恢复状态则自动钻取）
      → 失败：error 状态（分类目录加载失败，支持 retryWithFailover 切镜像重试）

点一级分类 → openChildren()（纯本地，记 L0 滚动位置，切换紧凑顶栏）→ list 状态
点「浏览全部」/子分类 → openBooks()（记 L1 滚动位置）→ loadBooks(1, true)
      → 网格骨架
      → Task.runSlow(WebCategorySource.fetchBooks(baseUrl, category, language, page, pattern))
      → 成功：CategoryPage{ items, current, totalPages, pageUrlPattern, searchBase }
           → 替换/追加 BookAdapter → updateHeader()（页码状态）→ content（末页显示尾注）或 empty
      → 失败：error（或分页失败时 toast + 保留 content）

点书 → openBook() → 有 hash 或命中 MAPPING_CACHE：BookDetailActivity
                  → 未命中：弹可取消加载弹窗 → Task.runSlow(BookMapper.mapToNative())
                       → 成功写入 MAPPING_CACHE 进原生详情 or 失败弹网页详情弹窗

切语言 → selectLanguage() → 旧书单 alpha=0.4f 过渡 → loadBooks(1, true)（旧请求 token 作废）
滚动触底 → loadBooks(page + 1, false)（token 自增，旧响应丢弃）
```

补充：分类数据来自网页分类目录（不是 `/eapi`），经共享 `CookieStore` 与 `Api` 互通粘性/反爬 Cookie；`terms_hash` 命中才允许进原生详情，网页 `termshash`/短 token **不能**直接当 eapi hash。所有网页抓取与映射均走 2 线程慢池 `Task.runSlow(...)`，避免阻塞 `/eapi` 快请求。

---

## 9. 数据模型对 UI 的影响

| 字段 | 用途 | UI 表现 |
|---|---|---|
| `Category.sourceCategoryId` + `parentId` | 分类唯一标识 | 不直接展示；用于取数、避免同名分类串层、配置变更恢复 |
| `Category.sourceName` | 网站英文原名 | 有中文映射时作为副标题（如 History） |
| `Category.displayName` | 中文展示名 | 行标题；无映射时等于 sourceName（显示英文） |
| `Category.sourceUrl` / `volatile searchBase` | 网站分类链接与回填筛选地址 | 仅取数，不展示；`searchBase` 为 `volatile` 保障跨线程可见性 |
| `Category.bookCount` | 子分类书目数（网站全量计数） | 右侧「N 本」；**不随语言筛选变化** |
| `Category.type` | fiction / non-fiction | 无中文映射时作为副标题「虚构类/非虚构类」 |
| `CategoryPage.current/totalPages` | 网页分页 | 副标题「第 p/total 页 · 已加载 n 本」 |
| `Book`（网页字段） | 书名/作者/封面/语言/年份/格式/大小 | 复用书库卡片；点击时再决定详情入口 |

中文映射覆盖率：39 个一级分类 + Fiction/History/Biography 的二级分类有中文名；其余二级分类保留英文（目录可能中英混排）。

---

## 10. 无障碍与文本规范

- 双段面包屑：`btn_cat_back_root`（`@string/category_back_root_desc`）与 `btn_cat_back_parent`（`@string/category_back_parent_desc` + 一级分类名）均满足 48dp 最小触控高度；
- 语言 chips：`row_language_chip.xml` 外层触控热区 48dp，`contentDescription` = 语言名 + 选中时「，已选中」；
- 列表行：依赖 TalkBack 读取行内标题/副标题/数量；箭头 `contentDescription=null`（装饰性）；
- 书单卡片：复用 `BookAdapter`（封面 `contentDescription=@string/cover_desc`，书名/作者为文本）；
- 长文本：页面标题 `maxLines=1`、分类副标题 `maxLines=2`、列表行副标题 `maxLines=1`，均 ellipsize=end；
- 所有分类界面文案走 `@string/*`（语言 chips 展示名来自 `CategoryNames` Java 映射，非 string 资源，因为属于数据映射）；
- 触控：面包屑 48dp、语言 chip 外层热区 48dp、列表行实际 ≈60dp、按钮 style minHeight 48dp，全部满足 48dp 触控规范。

---

## 11. 与项目设计规范的一致性检查

| 检查项 | 结果 |
|---|---|
| 颜色是否全部走 `@color/*` | ✅ |
| 间距/圆角是否走 `@dimen/*` | ✅ 布局与 `row_language_chip.xml` 均统一使用 `@dimen/*` |
| 字体是否复用 `TextAppearance.ZL.*` | ✅ 页面标题 Section、面包屑 Breadcrumb、正文 Body、说明 Caption |
| 按钮是否复用样式 | ✅ GhostButton |
| 可点击控件 ≥48dp | ✅ 语言 Chip 外层触控热区已提升至 48dp（内层胶囊 32dp） |
| 文案是否走 `@string/*` | ✅（分类中文映射除外） |
| 是否不用 ConstraintLayout / 不新增第三方依赖 | ✅ LinearLayout / FrameLayout / ListView / GridView |
| 是否展示技术要求信息 | ✅ 已移除常驻「网页分类目录」技术标签；错误文案已用户化 |
| 状态覆盖 | ✅ 列表/网格双骨架 + 列表 + 网格 + 空 + 失败（5 类，含镜像故障切换）+ 加载更多 |
| 分页结束提示 | ✅ 末页显示尾注提示，引导通过顶部搜索查找更多藏书 |

---

## 12. 候选问题清单（v1.2.0 初始静态分析 + v1.2.1–v1.3.0+ 解决状态）

> 说明：以下 A 级 12 项问题已于 v1.2.1–v1.3.0+ 全部完成改造并保留历史对照；B/C 级为开放产品决策或待真机确认项。

### A 级：原 v1.2.0 体验/规范问题（v1.2.1+ 已全部解决）

| # | 问题 | 状态（v1.2.1–v1.3.0+） |
|---|---|---|
| A1 | 顶部信息层级重复 | ✅ 已解决：`ChromeHost` 在 L1/L2 收紧顶栏，L0 隐藏重复标题与面包屑 |
| A2 | 面包屑不可导航 | ✅ 已解决：固定 48dp 双段面包屑（`‹ 全部分类` 直达 L0，`/ 一级分类` 回 L1） |
| A3 | L0 按返回切回热门并重新请求 | ✅ 已解决：切回热门优先复用内存榜单缓存，不重复请求 |
| A4 | 头部高度跳变 | ✅ 已解决：L1/L2 面包屑固定 48dp 高度，不再跳动 |
| A5 | 语言 chips 触控 32dp | ✅ 已解决：`row_language_chip.xml` 预创建 9 个 Chip，外层 48dp 热区 + 内层 32dp 胶囊并自动平滑居中 |
| A6 | 骨架形态与内容形态不匹配 | ✅ 已解决：拆分为 `ll_cat_skeleton_list`（L0 列表骨架）与 `ll_cat_skeleton_grid`（L2 2×2 卡片网格骨架） |
| A7 | 分页没有结束提示 | ✅ 已解决：L2 末页在 `tv_cat_loading_more` 显示精选藏书尾注 |
| A8 | 详情映射等待无 loading/进度 | ✅ 已解决：增加可取消加载弹窗（`mappingToken`）+ 慢池 `Task.runSlow` 隔离 |
| A9 | 映射结果不缓存 | ✅ 已解决：引入容量 64 的 `MAPPING_CACHE`（`LruCache<String, Book>`） |
| A10 | 切语言清空书单→骨架闪烁 | ✅ 已解决：保留旧书单并以 `alpha=0.4f` 过渡（禁用点击/滚动），返回后替换并回到顶部 |
| A11 | 分类失败没有服务器切换 | ✅ 已解决：`CategoryView.retryWithFailover()` 接入镜像切换（带 `requestToken` 与生命周期守卫） |
| A12 | 常驻「网页分类目录」来源标签 | ✅ 已解决：已移除 `tv_cat_source` 偏技术标签 |

### B 级：需产品判断 / 真机确认

| # | 问题 | 说明 |
|---|---|---|
| B1 | 39 个一级分类平铺、无搜索/分组/排序（网站顺序≈字母序），中文用户查找成本高 | 需要产品决定是否加分类搜索/折叠/最近使用 |
| B2 | 二级分类最多 49 行（Medicine）+「全部」行，无分组/折叠；「全部」行与子分类视觉相似，易误点 | 可考虑「全部」行加视觉区分或分组标题 |
| B3 | 中文映射不完整，未映射分类显示英文，目录中英混排 | 可接受则保持，否则补映射 |
| B4 | 语言只有 9 种（网站 175 种），无「更多语言」；简繁分开、不提供「中文（简+繁）」 | 需产品决定筛选范围与合并语义 |
| B5 | 分类状态只在进程内保留，冷启动回到 L0 | 书库本身也不持久化栏目选择，需确认是否可接受 |
| B6 | L2 点「浏览全部」时的标题区分（v1.2.1 已改为「一级分类 · 全部」以区别 L1） | 已改善，真机观感待确认 |
| B7 | 分类页顶部搜索执行的是全库搜索（离开分类） | L0 副标题与 L2 尾注已提示，是否支持分类内搜索待产品决策 |
| B8 | 预创建 9 个语言 chips（v1.2.1 已改为 `row_language_chip.xml` + `smoothScrollTo` 居中）的真机滚动手感 | 需真机确认居中动画体验 |
| B9 | 大字体（fontScale>1）、横屏、≥600dp 3 列布局未真机验证 | 固定 16sp/12sp + maxLines 在极端缩放下的表现未知 |
| B10 | 分类无下拉刷新；网站分类可能变化，用户只能返回/重进 | 与项目整体一致，但分类更依赖网页，建议考虑刷新入口 |
| B11 | 空态按钮文案随语言状态在「刷新 / 全部语言」之间切换，语义变化 | 需确认用户能理解 |
| B12 | 用户无法预知哪本书会弹「网页详情」而不是原生详情 | 可在卡片上加标识或统一文案 |
| B13 | 站点每类最多 3 页（约 150 本），v1.2.1 已在末页尾注说明「前 N 本精选藏书」 | 需真机确认文案是否足够清晰 |
| B14 | 加载更多时继续滚动有 loading 防重入，底部显示提示文案 | 可接受，可考虑底部 spinner |

### C 级：开放产品决策（review 建议讨论）

1. 分类是否应作为**独立页面/底部 tab**，而不是书库内容区的一个分段？（v1.2.1 已用紧凑顶栏与缓存复用缓解原 A1/A3）
2. 语言筛选放在哪一层最合适？分类页顶部常驻 chips / 底部筛选面板 / 多选 + 确认？（当前是顶部单行横向 chips，9 个）
3. 39 + 802 的分类树用什么形态？长列表 / 一级+二级折叠 / 可搜索的全屏分类页 / 最近使用？
4. 简/繁中文是否提供「中文（简+繁）」合并查询（网站支持多值 AND/OR 语义）？
5. 未分类书籍的提示（「部分未分类书籍可通过顶部搜索查找」）是否需要更显眼的位置？
6. 分类浏览只有 3 页，是否提供「按分类 + 关键词搜索」的扩展入口？

---

## 13. 历史参考：v1.2.0 初版给 review AI 的问题清单

> 以下清单为 v1.2.0 评审时的原始提问记录（A1–A12 已于 v1.2.1–v1.3.0+ 解决，保留作历史决策对照）：

1. **信息架构**：分类放在书库分段里是否合理？是否应改为独立页面？
2. **导航模型**：三层「目录 → 二级 → 书单」+ 面包屑/滚动恢复体验是否清晰？
3. **状态表达**：双形态骨架/列表/网格/空/失败（5 类失败含故障切换）是否覆盖完整？
4. **语言筛选**：默认「全部语言」+ AND 条件 + 9 个预创建 Chip 是否满足需求？需要「中文（简+繁）」合并吗（C4）？
5. **分页**：每类 3 页上限、滚动加载与末页尾注是否足够清晰？
6. **详情入口**：映射缓存 + 可取消弹窗 + 浏览器网页详情回退的体验是否可接受？
7. **内容完整性**：中文映射覆盖范围（39 一级 + 部分二级）、语言数量（9 种）是否需要扩展？

---

## 14. 代码索引（v1.3.0+ 关键文件）

| 文件 | 内容 |
|---|---|
| `app/src/main/res/layout/view_categories.xml` | 分类页完整视图树（固定 48dp 双段面包屑/标题/副标题/语言栏/内容区/双形态骨架/空/错/加载与尾注） |
| `app/src/main/res/layout/row_category.xml` | 分类列表行（配合静态 `ViewHolder`） |
| `app/src/main/res/layout/row_language_chip.xml` | 预创建语言 Chip（48dp 触控热区 + 32dp 胶囊） |
| `app/src/main/java/com/zlib/clone/ui/CategoryView.java` | 三层钻取、`ChromeHost` 紧凑顶栏联动、`createLanguageChips`、`Task.runSlow` 慢池请求、`MAPPING_CACHE` + 可取消弹窗、`retryWithFailover`、`onServerChanged`、`saveState/restoreState`、`CategoryRowAdapter.ViewHolder` |
| `app/src/main/java/com/zlib/clone/ui/LibraryView.java` | 挂载 `CategoryView`、实现 `ChromeHost.setChromeCompact`、搜索与分类互切、转发 `onServerChanged` 与 `saveState/restoreState` |
| `app/src/main/java/com/zlib/clone/net/WebCategorySource.java` | 网页分类目录/书单解析、共享 `CookieStore`、泛化 PoW 解算、本地回环地址不逃逸 |
| `app/src/main/java/com/zlib/clone/net/BookMapper.java` | 网页书目 → `/eapi` 原生详情映射与 `cacheKey` |
| `app/src/main/java/com/zlib/clone/ui/BookAdapter.java` + `row_book_card.xml` | 书单网格复用的书库卡片 |

---

## 15. 未验证事项（重要）

本文档无法提供真机截图或运行验证，以下均未在真机验证：

1. 实际渲染效果（字号、行高、字重、字体 fallback、chips 横向滚动居中、系统字体缩放）；
2. L0 完整顶栏与 L1/L2 紧凑顶栏切换时的视觉流畅度；
3. 切语言 `alpha=0.4f` 过渡与加载后回到顶部的交互手感；
4. 手势返回、TalkBack 实际朗读顺序、48dp 触控热区实测；
5. 横屏、≥600dp 三列网格、大字体（fontScale）布局；
6. 弱网/慢网下双形态骨架、可取消映射弹窗、镜像故障切换的真实观感；
7. 屏幕旋转 / 配置变更时 `saveState(Bundle)` / `restoreState(Bundle)` 恢复 L1/L2 分类层级与语言筛选的真机行为。

如 review 需要真机证据，请使用 `tools/build.sh` 或 `tools/build.ps1` 构建当前 `build/ZLibClone.apk`（v1.3.0+）安装到 Android 设备后补充截图/录屏。
