# ZLibClone (v1.3.0) 问题清单与 Agent 修复指南 (`agent.md`)

> 本文档基于对 `app/`（30 个 Java 类 / 8,230 行，52 个资源 XML）、`tools/` 与 `mock/` 的全量源码交叉审阅整理而成，旨在作为后续迭代或交由 AI Coding Agent 逐批修复的**单一事实来源（Single Source of Truth）**。

---

## 1. Agent 修改红线与工程硬约束（必读）

在本仓库执行任何修复或重构前，**必须严格遵守以下红线**：

1. **零第三方依赖**：仅允许使用 `android.*`、`java.*`、`javax.net.ssl.*`、`org.json.*`。**严禁**引入 AndroidX、Material Components、OkHttp、Retrofit、Gson、Jsoup、Glide 等任何外部库。
2. **语法与 API 级别**：保持 **Java 8** 语法兼容（`javac -source 8 -target 8`），`minSdkVersion = 21`、`targetSdkVersion = 33`。
3. **保持核心网络/映射类的纯 JVM 可测性**：`net/Hosts.java`、`net/WebCategorySource.java`、`net/BookMapper.java`、`data/Categories.java`、`data/CategoryNames.java` 及 `model/*` **不得直接 import `android.*`**，确保可在无 Android SDK 的桌面 JVM 上直接编译运行回归测试。
4. **视觉与资源规范**：布局 XML 内**零硬编码 `#RRGGBB` 色值**，所有颜色、圆角、字号、间距统一引用 `res/values/{colors,dimens,styles}.xml`（暖纸白 `@color/paper` + 墨绿 `@color/primary` 体系），可点击热区不小于 `@dimen/touch_min`（48dp）。
5. **异步安全范式**：所有阻塞 IO 必须放入 `Task.run(...)`；任何可能被用户切换、返回或取消打断的异步请求，**必须**同时具备单调递增 `requestToken` 校验与宿主 `activity.isFinishing() || activity.isDestroyed()` 守卫；`401/403` 优先交由 `Ui.handleAuthError(activity, e)` 统一处理。
6. **合规底线**：不内置账号或受版权保护内容，不绕过服务端登录、付费或下载配额限制，不在应用内用隐藏 WebView 自动化抓取 513 挑战详情页。

---

## 2. 问题总览矩阵（共 14 项）

| 编号 | 优先级 | 类别 | 问题摘要 | 核心涉及文件与行号 | 状态 |
| :--- | :---: | :--- | :--- | :--- | :---: |
| **P0-1** | P0 | 功能缺陷 | `ReaderView` 注入 WebView 登录 Cookie 存在分号截断，子请求丢失 `remix_userkey` | `ui/ReaderView.java:331-349` | [x] |
| **P0-2** | P0 | 竞态漏洞 | `LibraryView.retryWithFailover()` 缺失 `requestToken` 与生命周期守卫，慢探活会篡改全局站点并冲掉当前界面 | `ui/LibraryView.java:752-794` | [x] |
| **P0-3** | P0 | 线程安全 | `Category.searchBase` 在后台线程直接读写 UI 持有的非 `volatile` 字段，存在数据竞争 | `model/Category.java:37`, `net/WebCategorySource.java:169-187` | [x] |
| **P0-4** | P0 | 状态同步 | 在 `ProfileView` 修改服务器地址或语言后无跨 Tab 失效广播，书库/分类继续混用旧站点缓存 | `ui/ProfileView.java:442-450, 502-505`, `ui/MainActivity.java:68-77` | [x] |
| **P1-1** | P1 | 基建割裂 | `Api` 与 `WebCategorySource` 维护两套隔离的 HTTP/Cookie 栈；三处硬编码兜底域名互不一致 | `net/Api.java:72-73`, `net/WebCategorySource.java:47, 82-83`, `data/Prefs.java:33`, `ui/ReaderView.java:359` | [x] |
| **P1-2** | P1 | 并发调度 | 4 线程 `Task.POOL` 混跑 25s 慢速网页抓取与 600 万次 SHA-1 PoW，易引发轻量接口饥饿；探活 Socket 阻塞不可中断 | `data/Task.java:42-53`, `net/WebCategorySource.java:51-53`, `net/Hosts.java:139-147, 226, 240`, `ui/ImageLoader.java:53` | [x] |
| **P1-3** | P1 | 内存与图片 | `ImageLoader` 原图无采样解码（易挤爆缓存）、无本地磁盘缓存，且不支持解码 Mock 服务的 SVG 封面 | `ui/ImageLoader.java:41-55, 115-145`, `mock/mock_server.py:129-133` | [x] |
| **P1-4** | P1 | 反爬韧性 | `WebCategorySource.solveChallenge()` 硬编码匹配 JS 混淆变量名 `a0_0x2a54`，混淆重打包即失效 | `net/WebCategorySource.java:329, 349, 362` | [x] |
| **P2-1** | P2 | 代码耦合 | 四大核心类体积过大（占全项目 50% 行数）；`CategoryRowAdapter` 缺 `ViewHolder`；残留 `Api.recentlyAdded` 死代码 | `ui/CategoryView.java:56-1300, 1269-1298`, `ui/LibraryView.java:111-118`, `net/Api.java:234-236` | [x] |
| **P2-2** | P2 | 生命周期 | `MainActivity` 仅保存 `currentTab`，屏幕旋转或系统配置变更会丢失搜索词、已加载列表与分类钻取层级 | `ui/MainActivity.java:204-208` | [x] |
| **P2-3** | P2 | 联调工具 | `mock/mock_server.py` 停留在 v1.0，缺失 `/eapi/info/domains`、网页分类 HTML 及书籍 `isbn`/`terms_hash` | `mock/mock_server.py:12-31, 80-150` | [x] |
| **P2-4** | P2 | 测试脆弱性 | `tools/test_batch1.py` 依赖固定 4 空格缩进正则抠取 Java 方法体，格式化或抽子方法即破坏回归测试 | `tools/test_batch1.py:14-23` | [x] |
| **P2-5** | P2 | 构建工程化 | `tools/build.sh` 顶部 `[debug]` 参数注释未实现、`classes.dex` 未按 `-0` 非压缩写入；缺原生 Windows `build.ps1` | `tools/build.sh:3, 56`, `BUILD-ON-WINDOWS.md:83-115` | [x] |
| **P3-1** | P3 | 文档滞后 | `DESIGN_UI.md`、`SPEC.md`、`分类UI设计逻辑说明.md`、`TECHNICAL_NOTES.md` 多处描述与 v1.3.0 真实实现不符 | 根目录各 `.md` 文档 | [x] |

---

## 3. 问题详情与修复方案说明

### P0：功能缺陷、竞态漏洞与状态一致性（建议优先处理）

#### [P0-1] `ReaderView` 在线阅读 Cookie 注入分号截断缺陷
- **位置**：`app/src/main/java/com/zlib/clone/ui/ReaderView.java` 第 331–349 行（核心在第 341–344 行）
- **现状代码**：
  ```java
  String cookie = "remix_userId=" + userId + "; remix_userkey=" + userKey;
  manager.setCookie(baseHost(), cookie);
  manager.setCookie(url, cookie);
  ```
- **根因分析**：Android `CookieManager.setCookie(String url, String value)` 每次调用仅接受**单条**符合 RFC 6265 `Set-Cookie` 语法的字符串。分号 `;` 后的内容会被系统 WebView 解析为当前 Cookie 的属性（如 `Path`、`Domain`、`HttpOnly`），导致 `remix_userkey=<key>` 被当作未知属性直接丢弃，WebView 实际只保存了 `remix_userId`。虽然首屏 `webView.loadUrl(absoluteUrl, headers)` 附带了 `Api.get().headers()` 中的 `Cookie` 请求头使主文档能打开，但在线阅读页面内部后续发起的所有章节拉取、字体/图片子资源或进度同步 AJAX 请求均不再携带自定义 headers，会因缺失 `remix_userkey` 导致鉴权失败。
- **修复建议**：
  1. 将 `remix_userId` 与 `remix_userkey` 拆分为**两次独立的 `manager.setCookie(...)` 调用**，并显式附带 `; Path=/`；
  2. 若 `Api` 当前域名下已缓存反爬或粘性 Cookie（如 `__diamwall`、`bsrv`），一并逐条调用 `setCookie` 同步给 `CookieManager`，最后调用 `manager.flush()`。

---

#### [P0-2] `LibraryView.retryWithFailover()` 缺失 `requestToken` 与生命周期守卫
- **位置**：`app/src/main/java/com/zlib/clone/ui/LibraryView.java` 第 752–794 行
- **参照对比**：`app/src/main/java/com/zlib/clone/ui/CategoryView.java` 第 975–1036 行（v1.2.2 已修复同类漏洞）
- **根因分析**：当书库首屏失败点击「重试」时，`LibraryView.retryWithFailover()` 启动后台任务执行 `Hosts.pickNext(Api.get().base())`（预算长达 12 秒）。但该方法：
  1. 未检查或设置 `loading = true`（可被重复连点触发多轮并行探活）；
  2. 未递增并捕获 `requestToken`；
  3. 回调中未检查 `activity.isFinishing() || activity.isDestroyed()`。
  若用户在等待期间立刻在搜索框输入关键词搜索，或切换到「分类 / 猜你喜欢」分段，几秒后慢探活完成时仍会强行执行 `Api.get().setBase(base)` 修改全局服务器，并调用 `retryCurrent() -> loadPage(1, true)` 把用户当前界面重置覆盖。
- **修复建议**：
  - 对齐 `CategoryView.retryWithFailover()`：入口检查 `if (loading) return;`，捕获 `final int token = ++requestToken; loading = true;`；
  - `Ok` 与 `Err` 回调首行校验 `if (token != requestToken || activity == null || activity.isFinishing() || activity.isDestroyed()) return;`，校验通过再更新 `Api.get().setBase(base)` 与发起重试；
  - 在 `tools/test_batch1.py` 中补充 `LibraryView.retryWithFailover` 过期回调不篡改全局站点的回归断言。

---

#### [P0-3] `Category.searchBase` 跨线程无同步读写
- **位置**：`app/src/main/java/com/zlib/clone/model/Category.java` 第 37 行、`app/src/main/java/com/zlib/clone/net/WebCategorySource.java` 第 169–187 行
- **根因分析**：`Category` 对象树由主线程 `CategoryView.roots` 长期持有，而 `WebCategorySource.fetchBooks()` 在 `Task.POOL` 后台线程中直接读取 `category.searchBase`（第 169 行）并在解析完首页后直接写回 `category.searchBase = result.searchBase`（第 186 行）。字段无 `volatile` 修饰，存在跨线程内存可见性隐患。
- **修复建议**：将 `Category.java` 第 37 行改为 `public volatile String searchBase = "";`。

---

#### [P0-4] 全局站点/语言切换缺少跨 Tab 失效广播
- **位置**：`app/src/main/java/com/zlib/clone/ui/ProfileView.java` 第 442–450 行、第 502–505 行；`app/src/main/java/com/zlib/clone/ui/MainActivity.java` 第 68–77 行
- **根因分析**：`MainActivity` 中的四个页面 View 常驻内存。当用户在 `ProfileView` 手动切换服务器地址或修改内容语言后：
  - `LibraryView` 仍保留 `cachedRankMode` 与旧站点加载的列表；
  - `CategoryView` 仍保留旧站点的 `baseUrl`、`roots`、`pageUrlPattern` 及 `MAPPING_CACHE`；
  - `MyBooksView` 未置 `dirty = true`（若仅在主界面切 Tab 而不触发 `Activity.onResume()`，不会自动刷新）。
- **修复建议**：在 `MainActivity` 新增 `notifyServerChanged()` 与 `notifyLanguageChanged()`：
  - 服务器变更时：通知 `LibraryView` 清空缓存并标记需重载、通知 `CategoryView` 重置 `baseUrl`/`started`/`MAPPING_CACHE`、通知 `MyBooksView.markDirty()`；
  - 语言变更时：通知 `LibraryView` 重置缓存标记（影响 `ANDROID-APP-LANGUAGE` 请求头）。

---

### P1：底层基建收敛、并发隔离与内存优化

#### [P1-1] 双套 HTTP/Cookie 栈割裂与三处冲突兜底域名
- **位置**：
  - `app/src/main/java/com/zlib/clone/net/Api.java`（第 72–73 行实例级 `cookieJar`，手动重定向）
  - `app/src/main/java/com/zlib/clone/net/WebCategorySource.java`（第 47 行 `FALLBACK_BASE = "https://z-lib.gl/"`，第 82–83 行静态 `COOKIE_JAR`，自动重定向）
  - `app/src/main/java/com/zlib/clone/data/Prefs.java`（第 33 行 `DEFAULT_HOST = "https://zlibrary.se/"`，已不在 `Hosts.BUILT_IN` 列表中）
  - `app/src/main/java/com/zlib/clone/ui/ReaderView.java`（第 359 行硬编码兜底 `"https://z-lib.sk/"`）
- **影响**：`/eapi` 与网页分类各自维护 Cookie（如负载均衡粘性 `bsrv` 与反爬 Cookie 不互通），重复编写流读取与 `Set-Cookie` 解析逻辑；默认域名散落三处且与 `Hosts.BUILT_IN` 脱节。
- **修复建议**：
  1. 新增纯 Java（无 `android.*` 依赖）的 `net/CookieStore.java` 统一按小写域名线程安全存储响应 Cookie，供 `Api`、`WebCategorySource` 共用，并提供导出指定域名键值对的方法供 `ReaderView` 同步至 `CookieManager`；
  2. 将默认站点常量统一收敛到 `Hosts.DEFAULT_HOST`（指向 `Hosts.BUILT_IN[0]`）。

---

#### [P1-2] 单一线程池阻塞饥饿风险与探活线程管理
- **位置**：
  - `app/src/main/java/com/zlib/clone/data/Task.java`（第 42–53 行，全局仅 4 线程）
  - `app/src/main/java/com/zlib/clone/net/WebCategorySource.java`（第 51–53 行，连接超时 20s / 读取超时 25s / PoW 最多 600 万次 SHA-1）
  - `app/src/main/java/com/zlib/clone/ui/ImageLoader.java`（第 53 行，`newFixedThreadPool(4)` 未设 `daemon=true` 与线程名）
  - `app/src/main/java/com/zlib/clone/net/Hosts.java`（第 139–147, 226, 240 行）
- **影响**：网页分类请求慢且包含 CPU 密集的 SHA-1 碰撞，若用户连续切语言、重试或连续触发详情映射，极易占满 `Task.POOL` 的 4 个线程，导致收藏、登录、个人资料等 `/eapi` 快请求排队假死。此外 `Hosts.refreshDynamicAsync()` 裸起 `new Thread` 未经池化管理。
- **修复建议**：
  1. 在 `Task.java` 提供 `Task.run(...)`（默认快池，4 守护线程）与 `Task.runSlow(...)`（慢速网页/PoW 专用池，2 守护线程），`CategoryView` 拉取网页分类与 `BookMapper` 映射走慢池；
  2. 为 `ImageLoader.pool` 补上带命名的守护 `ThreadFactory`；`Hosts.refreshDynamicAsync()` 复用后台执行器。

---

#### [P1-3] `ImageLoader` 无采样解码、无磁盘缓存且不兼容 Mock SVG
- **位置**：`app/src/main/java/com/zlib/clone/ui/ImageLoader.java` 第 41–55 行、第 115–145 行；`mock/mock_server.py` 第 129–133 行
- **根因分析**：
  1. `BitmapFactory.decodeStream(in)` 直接按原图分辨率解码为 `ARGB_8888`，在 `56x76dp` 列表项或两列卡片中造成数倍内存浪费，导致 `LruCache` 命中率下降；
  2. 缺少本地文件缓存（`context.getCacheDir()`），应用重启后封面需全部重下；
  3. `mock_server.py` 的 `/mock/covers/*.svg` 返回 `image/svg+xml`，Android 原生 `BitmapFactory` 无法解码 SVG（恒返回 `null`）。
- **修复建议**：
  1. 先将封面响应读入 `byte[]`（并落盘至 `cacheDir/covers/` 轻量 LRU 目录），再用 `BitmapFactory.Options`（`inJustDecodeBounds = true` → 计算 `inSampleSize` 限制最大边长如 `480px`）解码；
  2. 将 `mock_server.py` 中的封面响应改为内存生成的极简合法 PNG（仅数十字节，Python `zlib` + `struct` 标准库即可生成，无需第三方包）。

---

#### [P1-4] `WebCategorySource` 反爬挑战解析硬编码混淆标识符
- **位置**：`app/src/main/java/com/zlib/clone/net/WebCategorySource.java` 第 329、349、362 行
- **根因分析**：`solveChallenge()` 硬编码匹配 `const a0_0x2a54=\[([^\]]*)\]`。一旦服务端混淆器重新构建脚本（例如前缀变为 `a0_0x3f12`），即使底层 SHA-1 PoW 算法分毫未改，分类功能也会立即整体报验证失败。
- **修复建议**：改为特征匹配，例如匹配 `const\s+([A-Za-z_$][\w$]*)\s*=\s*\[([^\]]*'c_token='[^\]]*)\]` 动态捕获数组变量名 `varName`，再用 `Pattern.quote(varName) + "\\s*,\\s*0x([0-9a-fA-F]+)"` 提取轮转偏移量。

---

### P2：代码解耦、生命周期、构建与测试闭环

#### [P2-1] 大类职责过重与局部性能/死代码清理
- **位置**：
  - `ui/CategoryView.java`（1,300 行）：第 1269–1298 行 `CategoryRowAdapter.getView()` 未实现 `ViewHolder`，每次滚动复用均重复调用 3 次 `findViewById`；
  - `ui/LibraryView.java`（931 行）：第 111–118 行使用 9 个平行基本类型/列表字段保存搜索前榜单快照，易漏改失步；
  - `net/Api.java`（997 行）：第 234–236 行 `recentlyAdded(int page)` 已无任何生产代码调用；
  - `ui/BookDetailActivity.java`（643 行）：第 236–240 行仅局部为 `readButton` 手工切换了禁用态背景，其余按钮禁用态无视觉区分。
- **修复建议**：
  1. 为 `CategoryRowAdapter` 补齐静态 `ViewHolder`；删除或标注废弃 `Api.recentlyAdded`；为 `bg_primary_button.xml` / `bg_ghost_button.xml` 补齐 `android:state_enabled="false"` 状态分支；
  2. 将 `LibraryView` 搜索前快照收敛为不可变内部类 `RankSnapshot`；
  3. 后续重构可将 `Api.java` 中的 JSON 解析器拆至包级私有 `ApiParser.java`，将 `CategoryView` 的层级状态机抽离为纯 Java `CategoryController.java`。

---

#### [P2-2] 屏幕旋转或配置变更丢失页面状态
- **位置**：`app/src/main/java/com/zlib/clone/ui/MainActivity.java` 第 204–208 行
- **根因分析**：`MainActivity.onSaveInstanceState` 仅保存了 `STATE_TAB`。横竖屏旋转、分屏大小调整或系统语言/字号变更重建 Activity 时，四个常驻自定义 View 全部重新 `new`，导致搜索结果、分页位置与分类 L1/L2 层级丢失。
- **修复建议**：为 `LibraryView`、`CategoryView`、`MyBooksView` 增加 `saveState(Bundle)` / `restoreState(Bundle)` 钩子，由 `MainActivity` 统一转发保存关键导航状态（当前分段、搜索词、当前分类 ID 路径与语言筛选值）。

---

#### [P2-3] `mock/mock_server.py` 协议覆盖不全且存在公网逃逸
- **位置**：`mock/mock_server.py` 第 12–31 行、第 80–150 行；`net/WebCategorySource.java` 第 862–876 行
- **根因分析**：
  1. 缺失 `GET /eapi/info/domains`（返回 404）；
  2. 缺失 `GET /categories` 与 `GET /category/*`（Mock 返回 404 后，`WebCategorySource.fetchTree()` 因 `candidateBases()` 追加了 `FALLBACK_BASE = "https://z-lib.gl/"`，在本地 Mock 模式下会静默穿透访问真实公网！）；
  3. `BOOKS` 示例数据无 `isbn`、`terms_hash`、`href` 短 token，无法离线验证 `BookMapper`；
  4. 封面返回 SVG 无法被 `ImageLoader` 解码。
- **修复建议**：在 `mock_server.py` 补齐 `/eapi/info/domains`、最小可用的 `/categories` 与 `/category/*` SSR HTML 路由、示例书 `isbn`/`terms_hash` 及 PNG 封面；并在 `WebCategorySource.candidateBases()` 中对 `127.0.0.1` / `localhost` 等回环地址禁用公网 `FALLBACK_BASE` 逃逸。

---

#### [P2-4] `tools/test_batch1.py` 正则提取方法体脆弱
- **位置**：`tools/test_batch1.py` 第 14–23 行
- **根因分析**：`methods()` 函数使用正则 `r'^    (?:private|public|protected) [^\n]*\b' + name + r'\([^\n]*\) \{\n.*?^    \}'` 从真实 UI 类抠取方法源码。若方法签名跨行、缩进调整或提取出子方法，脚本立即断裂。
- **修复建议**：短期将正则替换为按花括号深度计数的语法块提取器；中长期将 UI 状态转移逻辑下沉至不依赖 `android.view.View` 的纯 Java 状态类中直接编译测试。

---

#### [P2-5] 构建脚本细节偏差与缺少原生 Windows 构建脚本
- **位置**：`tools/build.sh` 第 3、38、56 行；`BUILD-ON-WINDOWS.md` 第 83–115 行
- **具体问题**：
  1. `build.sh` 第 3 行注释 `# 用法: bash tools/build.sh [debug]` 实际未实现 `$1` 参数分支；
  2. `build.sh` 第 56 行 `zip -q -j unsigned.apk dex/classes.dex` 默认压缩了 `classes.dex`（改为 `zip -q -0 -j` 非压缩存储可使 Android 系统直接 `mmap` 映射 DEX，减少安装与冷启动解压开销，且与 `BUILD-ON-WINDOWS.md` 第 106 行说明一致）；
  3. 原生 Windows 缺少一键构建脚本，可新增 `tools/build.ps1` 调用 SDK Build-Tools 与 `.NET ZipArchive` 自动完成 6 步构建。

---

### P3：仓库文档与源码一致性对齐

#### [P3-1] 历史文档滞后清单
修复代码或整理仓库时建议同步修正以下文档描述：
1. **`DESIGN_UI.md`**（第 80、98–103 行）：将过时的 `tv_seg_recent` 及「分类不发起请求、显示暂未提供内容分类」更新为 `tv_seg_categories` + `CategoryView` 网页分类体系（或像 `TECHNICAL_NOTES.md` 一样在页首加历史归档提示）。
2. **`SPEC.md`**（第 10–26、34–46、123–128、193–206 行）：补齐 `Hosts`、`WebCategorySource`、`BookMapper`、`Categories`、`CategoryNames`、`Category`、`CategoryPage`、`CategoryView` 8 个类，更新 `Prefs.dynamicHosts`、`Book` 扩展字段、暖纸白+墨绿主题及 11 个内置域名说明。
3. **`分类UI设计逻辑说明.md`**（第 3、50–53、112–155 行）：更新至 v1.2.1+ 实际交互（`ChromeHost` 紧凑顶栏、双段面包屑、列表/网格双骨架、9 个预创建语言 Chip、`alpha=0.4f` 切语言过渡、64 容量 `MAPPING_CACHE` 与可取消弹窗）。
4. **`TECHNICAL_NOTES.md`**（第 231、286–307 行）：补齐工程结构树中漏列的 `net/Hosts.java`、`data/Categories.java` 与 `tools/test_*.py`。

---

## 4. 推荐执行批次与验收命令

建议后续按以下 3 个独立可验收批次推进：

- **Batch A（P0 安全与正确性修复）**：修复 `P0-1`、`P0-2`、`P0-3`、`P0-4`，并在 `tools/test_batch1.py` 增加对应断言。
- **Batch B（P1 基建与性能加固）**：实施 `P1-1`（统一 `CookieStore` 与默认域名）、`P1-2`（快慢线程池隔离）、`P1-3`（`ImageLoader` 采样与磁盘缓存）、`P1-4`（泛化 PoW 正则）。
- **Batch C（P2/P3 工程闭环与文档对齐）**：升级 `mock_server.py`（`P2-3`）、加固构建脚本与 `build.ps1`（`P2-5`）、清理 `ViewHolder`/死代码与旋转状态（`P2-1`/`P2-2`）、对齐文档（`P3-1`）。

### 每次修改后的标准验收清单
```bash
# 1. 跑状态机与资源 XML 唯一性回归（需 Python 3 + JDK，无需联网）
python3 tools/test_batch1.py

# 2. 跑并行探活、深度优先与回落时序回归（需 Python 3 + JDK，无需联网）
python3 tools/test_probe.py

# 3. 全量无 Gradle 构建、4 字节对齐与 v1/v2/v3 签名校验（Linux / WSL2）
bash tools/build.sh
zipalign -c 4 build/ZLibClone.apk
```
