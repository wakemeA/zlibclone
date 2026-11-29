# ZLibClone —— 复刻项目接口契约（SPEC，已同步至 v1.3.0+）

> 目标：用**纯 Java + Android framework（零第三方依赖）**重写 Z-Library 客户端，最终产出可安装 APK。
> 参考实现：本目录上一级 `jadxout/sources/`（原始 APK 反编译）、`apkwork/reports/*.md`。
> 构建方式：`tools/build.sh`（Linux / WSL）或 `tools/build.ps1`（原生 Windows PowerShell）（aapt2 + javac + d8 + zipalign + apksigner），**不使用 Gradle、不使用 AndroidX**。
> 语言级别：Java 8 语法（`-source 8 -target 8`）；minSdk 21 / targetSdk 33。

## 0. 目录与归属

```
zlibclone/app/src/main/
├── AndroidManifest.xml                  [UI 负责]
├── java/com/zlib/clone/
│   ├── App.java                         [CORE 负责]
│   ├── net/Api.java                     [CORE 负责]
│   ├── net/ApiException.java            [CORE 负责]
│   ├── net/CookieStore.java             [CORE 负责，纯 Java，域名隔离线程安全 Cookie 存储]
│   ├── net/Hosts.java                   [CORE 负责，纯 Java，内置域名/并行探活/动态域名]
│   ├── net/WebCategorySource.java       [CORE 负责，纯 Java，网页分类目录/书单/PoW 解算]
│   ├── net/BookMapper.java              [CORE 负责，纯 Java，网页书目 → /eapi 详情映射]
│   ├── model/Book.java                  [CORE 负责，纯 Java]
│   ├── model/User.java                  [CORE 负责，纯 Java]
│   ├── model/Format.java                [CORE 负责，纯 Java]
│   ├── model/DownloadInfo.java          [CORE 负责，纯 Java]
│   ├── model/Page.java                  [CORE 负责，纯 Java]
│   ├── model/Category.java              [CORE 负责，纯 Java]
│   ├── model/CategoryPage.java          [CORE 负责，纯 Java]
│   ├── data/Prefs.java                  [CORE 负责]
│   ├── data/Task.java                   [CORE 负责，快池 run + 慢池 runSlow]
│   ├── data/Categories.java             [CORE 负责，纯 Java，分类语言筛选常量]
│   ├── data/CategoryNames.java          [CORE 负责，纯 Java，分类与语言中文展示名]
│   └── ui/**                            [UI 负责，含 CategoryView 等 13 个 UI 类]
└── res/**                               [UI 负责]
```

只允许 framework API（`android.*`、`java.*`、`org.json.*`、`javax.net.ssl.*`）。禁止 AndroidX / Material / OkHttp / Gson。

## 1. CORE 必须实现的公开 API（UI 只依赖这些）

### 1.1 `com.zlib.clone.data.Prefs`

```java
public final class Prefs {
    public static void init(Context c);
    public static boolean isLoggedIn();              // userId>0 && userKey non-empty
    public static int userId();
    public static String userKey();
    public static void setUser(User u);              // 保存 id/remix_userkey
    public static void clearUser();
    public static String host();                     // 默认 Hosts.DEFAULT_HOST ("https://z-lib.gd/")，永远以 / 结尾
    public static void setHost(String host);         // 内部规范化补 scheme 和结尾 /
    public static List<String> dynamicHosts();       // 官方 /eapi/info/domains 缓存列表（最多 24 个）
    public static void setDynamicHosts(List<String> hosts);
    public static String language();                 // 默认 "en"
    public static void setLanguage(String lang);
}
```

### 1.2 `com.zlib.clone.data.Task`

```java
public final class Task {
    public interface Job<T> { T run() throws Exception; }
    public interface Ok<T>  { void ok(T v); }
    public interface Err    { void err(Exception e); }
    public static <T> void run(Job<T> job, Ok<T> ok, Err err);      // 4 守护线程快池（zlib-task-*），回调在主线程
    public static <T> void runSlow(Job<T> job, Ok<T> ok, Err err);  // 2 守护线程慢池（zlib-slow-*），用于网页分类抓取/PoW/映射
}
```

### 1.3 `com.zlib.clone.net.ApiException`

```java
public class ApiException extends Exception {
    public final int httpCode;          // 0 表示网络层异常
    public final String serverError;    // 服务端 JSON 的 "error" 字段，可为 null
    public ApiException(int httpCode, String message, String serverError);
}
```

### 1.4 `com.zlib.clone.net.Api`（单例，方法全部**阻塞**，必须在 `Task.run` 里调）

```java
public final class Api {
    public static Api get();
    public void setBase(String baseUrl);        // 如 "https://zlibrary.se/"；同时写 Prefs.host()
    public String base();
    public void setLanguage(String lang);       // 写 Prefs + 影响请求头

    // 探活：给 "zlibrary.se" 或 "https://zlibrary.se/" 或 onion 地址，
    // 返回可用时规范化后的 base（带 scheme 和结尾 /），不可用返回 null。
    // 规则：http(s)://host/eapi/info/ok 返回 2xx 且 JSON success==1 → 可用。
    public String probeHost(String host);

    // 书库级深度校验：探活通过后再请求一次 /eapi/book/most-popular，
    // 返回 success==1 且 books 非空才算书库可用（排除探活能过、书库被反爬挑战的镜像）。
    public boolean probeContent(String host);

    // 官方域名列表：GET /eapi/info/domains，过滤 isRedirector 与 contentAvailable=false。
    public List<String> domains() throws IOException, ApiException;

    // 认证
    public User login(String email, String password) throws IOException, ApiException;
    public User profile() throws IOException, ApiException;
    public void logout();                       // 清 Prefs

    // 书目（page 从 1 开始；recentlyAdded 已于 v1.3.0+ 作为死代码移除）
    public Page<Book> mostPopular(int page)  throws IOException, ApiException;
    public Page<Book> recommended(int page)  throws IOException, ApiException;
    public Page<Book> search(String query, int page) throws IOException, ApiException;
    public Page<Book> saved(int page)        throws IOException, ApiException;
    public Page<Book> downloaded(int page)   throws IOException, ApiException;

    public Book book(int id, String hash) throws IOException, ApiException;
    public List<Format> formats(int id, String hash) throws IOException, ApiException;
    public DownloadInfo downloadInfo(int id, String hash) throws IOException, ApiException;
    public boolean save(int id) throws IOException, ApiException;
    public boolean unsave(int id) throws IOException, ApiException;
    public boolean deleteDownloaded(int id) throws IOException, ApiException;

    // 给 WebView / DownloadManager 复用的请求头与响应 Cookie 快照（来自共享 CookieStore）
    public java.util.Map<String,String> headers();
    public java.util.Map<String,String> cookiesFor(String urlOrHost);
    // 把接口返回的相对路径（如 "/covers/xx.jpg"、"readOnlineUrl"）解析为绝对 URL
    public String absolute(String pathOrUrl);
}
```

### 1.5 模型（UI 只读字段）

```java
package com.zlib.clone.model;

public class Book {
    public int id; public String title, author, cover, hash, extension, filesizeString;
    public String isbn, termsHash, webUrl; // 网页分类映射扩展字段（termsHash != eapi hash）
    public String year, language, description, href, dl, preview, readOnlineUrl, dateDownload;
    public long filesize;
    public boolean readOnlineAvailable, isUserSavedBook, sendToEmailAvailable, kindleAvailable;
}

public class Category {
    public int sourceCategoryId, parentId, bookCount;
    public String sourceName, displayName, sourceUrl, type;
    public volatile String searchBase;     // 后台抓取回填的筛选表单 action
    public java.util.List<Category> children;
}

public class CategoryPage {
    public java.util.List<Book> items;
    public int current, totalPages;
    public String pageUrlPattern, searchBase;
    public boolean empty;
    public boolean hasMore();
}

public class User {
    public int id; public String email, name, remixUserkey, kindleEmail, donationsExpire;
    public int downloadsToday, downloadsLimit, donationsActive, isPremium, isConfirmed;
}

public class Format { public int id; public String hash, extension, filesizeString; public long filesize; }

public class DownloadInfo { public String url, description, extension; public boolean allowDownload; }

public class Page<T> {
    public java.util.List<T> items;
    public int current, totalPages, totalItems;
    public boolean hasMore();      // current < totalPages
}
```

### 1.6 网络契约要点（CORE 必须照做，来自逆向）

- base URL 由 `Prefs.host()` 决定；所有请求走 `HttpURLConnection`，15s 超时，`Accept: application/json`。
- 请求头（**全部要带**）：
  `Authorization: aMaaSIA86Uq8mOzt`、`source: android`、
  `remix-userid: <userId>`、`remix-userkey: <userKey>`、
  `Cookie: remix_userId=<userId>; remix_userkey=<userKey>`（Cookie 里是驼峰！）、
  `ANDROID-APP-LANGUAGE: <language>`、`ANDROID-APP-VERSION: 1.11.4`、`appversion: 1.11.4`、
  `ANDROID-OS-VERSION: Build.VERSION.RELEASE`、`ANDROID-MOBILE-VERSION: Build.MODEL`。
- 端点：
  - GET `/eapi/info/ok`（探活，读 `success`）
  - GET `/eapi/book/most-popular?page=n`、`/eapi/book/recently?page=n`、`/eapi/user/book/recommended?page=n`
  - GET `/eapi/book/{id}/{hash}` → `{success,book}`
  - GET `/eapi/book/{id}/{hash}/formats` → `{success,books:[{id,hash,extension,filesize,filesizeString}]}`
  - GET `/eapi/book/{id}/{hash}/file` → `{success,file:{downloadLink,description,extension,allowDownload}}`
  - POST `/eapi/book/search`（form：`message,page`）→ `{success,books,pagination}`
  - GET `/eapi/user/book/saved?page=n`、`/eapi/user/book/downloaded?page=n` → `{success,books,pagination}`
  - GET `/eapi/user/book/{id}/save` → `{success}`；`/eapi/user/book/{id}/unsave`；`/eapi/user/book/{id}/delete`
  - POST `/eapi/user/login`（form：`email,password`）→ `{success,user,error}`；`GET /eapi/user/profile` → `{success,user}`
- JSON 字段陷阱：`Book.isUserSavedBook` 的 JSON 名是 `_isUserSavedBook`；`User.isConfirmed` 的 JSON 名是 `confirmed`；`Book.dateDownload` 是 `date_download`；分页 `{limit,current,before,next,total_items,total_pages}` 且 `before/next` 可能是 `false` → 解析时必须容错（用 `optInt` 前先判断类型）。
- 401/403 → 抛 `ApiException` 并让上层回登录页；400-500 → 取 JSON `error` 字段放进 `serverError`。
- `headers()` 返回给 WebView/DownloadManager 用的不可变 map（同上 header 集合）。

## 2. UI 必须实现的界面（纯 framework，`android.app.Activity`）

| 类 | 职责 |
|---|---|
| `ui/SplashActivity` | 启动：若已登录 → Main；否则 Login。启动时交由 `net/Hosts` 并行探活（上次地址 → 官方域名缓存 → 内置域名），并做书库级校验；失败页可重试或手填地址。 |
| `ui/LoginActivity` | 邮箱+密码登录；错误提示；成功 → Main。底部提供「服务器地址」输入（默认内置列表第一个可用）。 |
| `ui/MainActivity` | 底部 4 个 tab：书库 / 我的书籍 / 阅读 / 我的（4 个 LinearLayout 按钮 + FrameLayout 容器切换常驻 View，不用 Fragment）；负责 `notifyServerChanged()`/`notifyLanguageChanged()` 跨 Tab 广播及 `saveState`/`restoreState` 配置变更恢复。 |
| `ui/LibraryView` | 顶部搜索框 + 3 个分段（热门 / 分类 / 猜你喜欢）+ GridView（2/3 列书封网格，分页加载、`RankSnapshot` 搜索快照、带 token 与生命周期守卫的 `retryWithFailover`）。点条目 → BookDetailActivity。 |
| `ui/CategoryView` | 书库「分类」分段视图：三层钻取（L0 一级目录 → L1 二级分类 → L2 分类书单）、`ChromeHost` 紧凑顶栏联动、固定 48dp 双段面包屑、9 个预创建语言 Chip、`Task.runSlow` 慢池请求、64 容量 `MAPPING_CACHE` 与可取消映射弹窗。 |
| `ui/MyBooksView` | 顶部 Saved / Downloaded 切换 + ListView（分页 + 分页失败行内重试）。点条目 → 详情；更多菜单 → 二次确认删除（Saved 用 unsave，Downloaded 用 delete）。 |
| `ui/ProfileView` | 显示用户信息（邮箱/额度）、服务器地址（探活保存并广播 `notifyServerChanged`）、语言（保存并广播 `notifyLanguageChanged`）、登出。 |
| `ui/ReaderView` | WebView：加载上次阅读 URL（`readOnlineUrl`），逐条 `CookieManager.setCookie(..., "; Path=/")` 注入登录与 `CookieStore` 反爬/粘性 Cookie，并附带 `headers()`。 |
| `ui/BookDetailActivity` | 展示该书记录字段、封面、收藏/取消、下载（弹格式选择与失败确认）、在线阅读（跳 ReaderActivity）。 |
| `ui/BookAdapter` | 书封卡片网格适配器（标题/作者/封面，供 LibraryView 与 CategoryView 复用）。 |
| `ui/ImageLoader` | 异步图片加载（内存 `LruCache` + `cacheDir/covers/` 磁盘缓存 + `inSampleSize` 采样解码 + 命名守护线程池）。 |
| `ui/Ui.java` | 工具：dp()、toast()、display()、errorText()、handleAuthError()、confirm()。 |

要求：所有网络调用必须经 `Task.run` / `Task.runSlow`；禁止在主线程发请求；异步回调必须校验 `requestToken` 与 `activity.isFinishing() || activity.isDestroyed()`；`401/403` 优先交由 `Ui.handleAuthError`。

## 3. 资源与清单

- `AndroidManifest.xml`：`<application android:label="Z-Lib 复刻版" android:theme="@style/AppTheme" android:usesCleartextTraffic="true" android:allowBackup="false" android:icon="@drawable/ic_launcher">`；
  Activity：Splash(launcher) / Login / Main / BookDetail / Reader，全部 `android:exported` 明确声明（targetSdk 33 强制）。
- 权限：`INTERNET`、`ACCESS_NETWORK_STATE`、`WRITE_EXTERNAL_STORAGE`(maxSdkVersion=28)。
- `res/values/strings.xml`：所有 UI 文案（中文为主）。
- `res/values/themes.xml`：`AppTheme` parent=`@android:style/Theme.Material.Light.NoActionBar`，暖纸白 `@color/paper`（#FAF8F3）+ 墨绿 `@color/primary`（#2F5D4D）设计体系；布局与 drawable 内零硬编码 `#RRGGBB`。
- `res/layout/`：`activity_login.xml`、`activity_main.xml`、`activity_book_detail.xml`、`activity_reader.xml`、`activity_splash.xml`、`row_book_card.xml`、`row_book_list.xml`、`row_category.xml`、`row_language_chip.xml`、`view_library.xml`、`view_categories.xml`、`view_mybooks.xml`、`view_profile.xml`、`view_reader.xml`、`dialog_formats.xml`、`dialog_server.xml`、`dialog_language.xml`。
- `res/drawable/ic_launcher.png`。

## 4. 内置域名列表（`net/Hosts.BUILT_IN`，11 个内置域名）

当前维护在 `net/Hosts.BUILT_IN`（默认站点 `Hosts.DEFAULT_HOST = BUILT_IN[0]` 即 `https://z-lib.gd/`），并叠加官方 `/eapi/info/domains` 缓存（`Prefs.dynamicHosts()`）与并行探活：

```
https://z-lib.gd/        https://z-lib.by/        https://z-library.im/
https://z-library.website/ https://z-library.qa/  https://z-library.gy/
https://z-lib.sk/        https://z-library.sk/    https://zlib.li/
https://z-lib.fm/        https://101su.ru/
```

> 历史参考（v1.0 初始 16 域名清单，已被 `Hosts.BUILT_IN` 取代）：
> `zlibrary.se`, `1lib.domains`, `z-library.do`, `z-library.rs`, `1lib.sk`, `z-lib.gs`, `z-lib.do`, `z-lib.fm`, `z-lib.gl`, `z-lib.gd`, `z-lib.fo`, `singlelogin.re`, `lib-africa.sk`, `library-latin.sk`, `library-oceania.sk`, `library-asia.sk`。

## 5. 验收
- `bash tools/build.sh`（Linux/WSL）或 `powershell -File tools/build.ps1`（原生 Windows）零错误产出 `build/ZLibClone.apk`（`classes.dex` 非压缩写入 + 4 字节对齐），`apksigner verify` 通过，`aapt2 dump badging` 显示包名/版本/权限正确。
- `python3 tools/test_batch1.py` 与 `python3 tools/test_probe.py` 全部断言通过。
- 代码里不出现 AndroidX / 第三方库 import；纯 Java 网络/模型类不出现 `android.*` import；不出现硬编码的书库内容。
