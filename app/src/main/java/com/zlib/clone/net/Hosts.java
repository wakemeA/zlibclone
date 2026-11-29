package com.zlib.clone.net;

import com.zlib.clone.data.Prefs;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 内置服务器域名、动态域名与故障切换。
 *
 * 背景：Z-Library 的镜像是动态变化的，且不同镜像的防护策略不同：
 * - z-lib.sk / z-library.sk 对 /eapi/book/* 启用了 DiamWall 反爬（307 跳转 + __diamwall Cookie），
 *   客户端保存并回传该 Cookie 后可正常访问；
 * - 另外几台当前无挑战，直接返回 JSON，放在前面可以更快接入，并把有挑战的镜像作为兜底。
 *
 * v1.3.0 起从"串行逐个探活"改为"并行探活"：
 * - 启动时同时探测多个候选，总预算 {@link #STARTUP_BUDGET_MS}，先返回可用地址；
 * - 每个候选先探 /eapi/info/ok，再补一次真实书单请求（书库级校验），避免
 *   "探活能过、书库被反爬挡住"的镜像被选中；
 * - 深度校验全部失败时回落到只通过 /eapi/info/ok 的地址，保证弱网下仍能启动；
 * - 启动成功后异步拉取官方 /eapi/info/domains 写入本地缓存，下次启动/切换优先使用。
 *
 * 候选顺序体现优先级（启动时上次地址、动态域名在前），并行探测按完成时间择优；
 * 用户在设置里手填的地址始终优先（由调用方决定）。
 */
public final class Hosts {

    /** 2026-11 实测：前 6 个 API 直通，后 5 个为兜底（sk 需要 Cookie 通过反爬）。 */
    public static final String[] BUILT_IN = {
            "https://z-lib.gd/",
            "https://z-lib.by/",
            "https://z-library.im/",
            "https://z-library.website/",
            "https://z-library.qa/",
            "https://z-library.gy/",
            "https://z-lib.sk/",
            "https://z-library.sk/",
            "https://zlib.li/",
            "https://z-lib.fm/",
            "https://101su.ru/"
    };

    /** 默认站点（统一单一事实来源，指向内置首选镜像）。 */
    public static final String DEFAULT_HOST = BUILT_IN[0];

    /** 启动探活总预算：并行探测 + 书库级校验，超过就按当前最好结果收尾。 */
    public static final long STARTUP_BUDGET_MS = 15000L;

    /** 故障切换探活总预算（用户点了重试，不能等太久）。 */
    private static final long SWITCH_BUDGET_MS = 12000L;

    /** 故障切换时最多再探几个动态域名（官方列表比内置新，优先）。 */
    private static final int MAX_DYNAMIC_ON_SWITCH = 3;

    /** 故障切换时最多再探几个内置域名。 */
    private static final int MAX_BUILT_IN_ON_SWITCH = 4;

    /** 并行探活的并发数：兼顾启动速度和对镜像的压力。 */
    private static final int PROBE_THREADS = 6;

    /** 每轮最多补几次书库级校验，避免同时向过多镜像请求完整书单。 */
    private static final int MAX_CONTENT_PROBES = 6;

    /** 已经拿到 basic 成功结果后，最多再等多久让深度校验结果反超（保证启动不被慢镜像拖住）。 */
    private static final long DEEP_GRACE_MS = 5000L;

    private static final AtomicInteger PROBE_THREAD_COUNT = new AtomicInteger(0);

    /** 异步刷新动态域名专用单线程守护执行器，避免重复裸起 Thread。 */
    private static final ExecutorService DOMAINS_POOL =
            Executors.newSingleThreadExecutor(new ThreadFactory() {
                @Override
                public Thread newThread(Runnable r) {
                    Thread t = new Thread(r, "zl-domains");
                    t.setDaemon(true);
                    return t;
                }
            });

    private Hosts() {
    }

    // =====================================================================
    // 候选列表
    // =====================================================================

    /**
     * 启动候选顺序：上次成功的地址 → 官方域名列表缓存 → 内置域名。
     * 按 host 去重，保证同一台服务器不会被探两次。
     */
    public static List<String> startupCandidates() {
        List<String> list = new ArrayList<String>();
        addUnique(list, safePrefsHost());
        addUnique(list, safeDynamicHosts());
        addUnique(list, BUILT_IN);
        return list;
    }

    /**
     * 从候选里挑一个可用的服务器（跳过当前正在用的），并行探测。
     * 优先返回书库级校验通过的服务器；预算内都没有就回落到只通过 /eapi/info/ok 的服务器。
     */
    public static String pickNext(String excludedBase) {
        String excludedHost = hostOf(excludedBase);
        List<String> candidates = new ArrayList<String>();
        addUniqueLimited(candidates, safeDynamicHosts(), MAX_DYNAMIC_ON_SWITCH, excludedHost);
        addUniqueLimited(candidates, BUILT_IN, MAX_BUILT_IN_ON_SWITCH, excludedHost);
        return probeFirst(candidates, SWITCH_BUDGET_MS);
    }

    // =====================================================================
    // 并行探活
    // =====================================================================

    /**
     * 并行探测一组候选地址。
     *
     * 每个候选：{@code /eapi/info/ok} 通过后再请求一次真实书单（书库级校验）。
     * 取第一个书库级校验通过的地址；到预算截止仍没有的话，返回第一个仅探活通过的地址。
     * 所有请求带 4s/8s 的短超时；任务在守护线程里跑，返回后立即取消剩余任务。
     *
     * @param candidates 候选地址（可含 scheme 缺失的域名）
     * @param budgetMs   本轮探活总预算
     * @return 规范化后的 base；全部失败返回 null
     */
    public static String probeFirst(List<String> candidates, long budgetMs) {
        if (candidates == null || candidates.isEmpty()) {
            return null;
        }
        final List<String> targets = new ArrayList<String>();
        for (int i = 0; i < candidates.size(); i++) {
            String host = hostOf(candidates.get(i));
            if (host.length() > 0 && !containsHost(targets, host)) {
                targets.add(candidates.get(i));
            }
        }
        if (targets.isEmpty()) {
            return null;
        }

        final AtomicBoolean finished = new AtomicBoolean(false);
        final AtomicInteger contentProbes = new AtomicInteger(0);
        final ExecutorService pool = Executors.newFixedThreadPool(
                Math.min(PROBE_THREADS, targets.size()), new ThreadFactory() {
                    @Override
                    public Thread newThread(Runnable r) {
                        Thread t = new Thread(r, "zl-probe-" + PROBE_THREAD_COUNT.incrementAndGet());
                        t.setDaemon(true);
                        return t;
                    }
                });
        final CompletionService<ProbeResult> completion =
                new ExecutorCompletionService<ProbeResult>(pool);
        for (int i = 0; i < targets.size(); i++) {
            final String candidate = targets.get(i);
            completion.submit(new Callable<ProbeResult>() {
                @Override
                public ProbeResult call() {
                    if (finished.get()) {
                        return null;
                    }
                    String base;
                    try {
                        base = Api.get().probeHost(candidate);
                    } catch (Throwable ignored) {
                        base = null;
                    }
                    if (base == null || base.length() == 0 || finished.get()) {
                        return null;
                    }
                    boolean contentOk = false;
                    // 深度校验有全局配额：只对最先探活成功的几台镜像请求完整书单，
                    // 避免同时向十几个镜像打书库接口。
                    if (contentProbes.getAndIncrement() < MAX_CONTENT_PROBES) {
                        try {
                            contentOk = Api.get().probeContent(base);
                        } catch (Throwable ignored) {
                            contentOk = false;
                        }
                    }
                    return new ProbeResult(base, contentOk);
                }
            });
        }

        String fallback = null;
        long fallbackAt = 0L;
        long deadline = System.currentTimeMillis() + Math.max(1000L, budgetMs);
        try {
            for (int i = 0; i < targets.size(); i++) {
                long waitUntil = deadline;
                if (fallbackAt > 0L) {
                    // 已经有 basic 成功项：只再等一小段时间让深度校验结果反超，
                    // 避免一个"能探活但书库慢"的镜像把启动拖到预算上限。
                    waitUntil = Math.min(waitUntil, fallbackAt + DEEP_GRACE_MS);
                }
                long remaining = waitUntil - System.currentTimeMillis();
                if (remaining <= 0) {
                    break;
                }
                Future<ProbeResult> future;
                try {
                    future = completion.poll(remaining, TimeUnit.MILLISECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                if (future == null) {
                    break;
                }
                ProbeResult result;
                try {
                    result = future.get();
                } catch (Exception e) {
                    result = null;
                }
                if (result == null) {
                    continue;
                }
                if (result.contentOk) {
                    return result.base;
                }
                if (fallback == null) {
                    fallback = result.base;
                    fallbackAt = System.currentTimeMillis();
                }
            }
        } finally {
            finished.set(true);
            pool.shutdownNow();
        }
        return fallback;
    }

    // =====================================================================
    // 动态域名缓存
    // =====================================================================

    /**
     * 启动成功后异步拉取官方域名列表（{@code /eapi/info/domains}）并缓存。
     * 失败静默：域名列表只是加速手段，不影响当前已建立的连接。
     */
    public static void refreshDynamicAsync() {
        DOMAINS_POOL.execute(new Runnable() {
            @Override
            public void run() {
                try {
                    List<String> list = Api.get().domains();
                    if (list != null && !list.isEmpty()) {
                        Prefs.setDynamicHosts(list);
                    }
                } catch (Throwable ignored) {
                    // 静默失败。
                }
            }
        });
    }

    // =====================================================================
    // 工具
    // =====================================================================

    /** 取 URL 的 host（小写），支持缺 scheme 的裸域名；解析失败返回 ""。 */
    public static String hostOf(String url) {
        if (url == null) {
            return "";
        }
        String value = url.trim();
        if (value.length() == 0) {
            return "";
        }
        for (int i = 0; i < value.length(); i++) {
            if (value.charAt(i) <= ' ') {
                return "";
            }
        }
        if (value.indexOf("://") < 0) {
            value = (value.endsWith(".onion") ? "http://" : "https://") + value;
        }
        try {
            String host = new java.net.URL(value).getHost();
            return host == null ? "" : host.toLowerCase(java.util.Locale.US);
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static String safePrefsHost() {
        try {
            return Prefs.host();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static List<String> safeDynamicHosts() {
        try {
            List<String> hosts = Prefs.dynamicHosts();
            return (hosts == null) ? new ArrayList<String>() : hosts;
        } catch (Throwable ignored) {
            return new ArrayList<String>();
        }
    }

    private static void addUnique(List<String> list, String value) {
        if (value == null) {
            return;
        }
        String trimmed = value.trim();
        if (trimmed.length() == 0) {
            return;
        }
        String host = hostOf(trimmed);
        if (host.length() == 0 || containsHost(list, host)) {
            return;
        }
        list.add(trimmed);
    }

    private static void addUnique(List<String> list, String[] values) {
        if (values == null) {
            return;
        }
        for (int i = 0; i < values.length; i++) {
            addUnique(list, values[i]);
        }
    }

    private static void addUnique(List<String> list, List<String> values) {
        if (values == null) {
            return;
        }
        for (int i = 0; i < values.size(); i++) {
            addUnique(list, values.get(i));
        }
    }

    /** 带数量上限和排除 host 的追加。 */
    private static void addUniqueLimited(List<String> list, List<String> values,
                                         int limit, String excludedHost) {
        if (values == null || limit <= 0) {
            return;
        }
        int added = 0;
        for (int i = 0; i < values.size() && added < limit; i++) {
            String value = values.get(i);
            if (value == null) {
                continue;
            }
            String trimmed = value.trim();
            String host = hostOf(trimmed);
            if (host.length() == 0 || host.equals(excludedHost) || containsHost(list, host)) {
                continue;
            }
            list.add(trimmed);
            added++;
        }
    }

    private static void addUniqueLimited(List<String> list, String[] values,
                                         int limit, String excludedHost) {
        if (values == null || limit <= 0) {
            return;
        }
        int added = 0;
        for (int i = 0; i < values.length && added < limit; i++) {
            String value = values[i];
            String host = hostOf(value);
            if (host.length() == 0 || host.equals(excludedHost) || containsHost(list, host)) {
                continue;
            }
            list.add(value);
            added++;
        }
    }

    private static boolean containsHost(List<String> list, String host) {
        for (int i = 0; i < list.size(); i++) {
            if (hostOf(list.get(i)).equals(host)) {
                return true;
            }
        }
        return false;
    }

    /** 单个候选的探测结果：base 已通过 /eapi/info/ok，contentOk 表示书库接口也通过。 */
    private static final class ProbeResult {
        final String base;
        final boolean contentOk;

        ProbeResult(String base, boolean contentOk) {
            this.base = base;
            this.contentOk = contentOk;
        }
    }
}
