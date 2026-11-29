package com.zlib.clone.net;

import java.net.HttpURLConnection;
import java.net.URL;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 线程安全的按域名（小写 host）Cookie 存储（纯 Java，无 android.* 依赖）。
 *
 * 供 {@link Api} 与 {@link WebCategorySource} 共用同一份响应 Cookie（如 DiamWall 反爬
 * 挑战 Cookie、bsrv 后端粘性 Cookie 等），并支持导出指定域名的快照供 WebView 同步。
 */
public final class CookieStore {

    private static final CookieStore SHARED = new CookieStore();

    private final Object lock = new Object();
    private final Map<String, Map<String, String>> jars =
            new HashMap<String, Map<String, String>>();

    /** 全局共享实例（Api 与 WebCategorySource 共用）。 */
    public static CookieStore shared() {
        return SHARED;
    }

    public CookieStore() {
    }

    /** 写入或覆盖指定域名（或 URL）的一条 Cookie。 */
    public void put(String hostOrUrl, String name, String value) {
        String host = hostOf(hostOrUrl);
        if (host.length() == 0 || name == null) {
            return;
        }
        String key = name.trim();
        if (key.length() == 0) {
            return;
        }
        String val = (value == null) ? "" : value.trim();
        synchronized (lock) {
            Map<String, String> jar = jars.get(host);
            if (jar == null) {
                jar = new LinkedHashMap<String, String>();
                jars.put(host, jar);
            }
            jar.put(key, val);
        }
    }

    /** 读取指定域名（或 URL）下某条 Cookie，不存在返回 null。 */
    public String get(String hostOrUrl, String name) {
        String host = hostOf(hostOrUrl);
        if (host.length() == 0 || name == null) {
            return null;
        }
        String key = name.trim();
        if (key.length() == 0) {
            return null;
        }
        synchronized (lock) {
            Map<String, String> jar = jars.get(host);
            return (jar == null) ? null : jar.get(key);
        }
    }

    /** 解析单条 Set-Cookie 响应头并存入指定域名（同名覆盖）。 */
    public void parseSetCookie(String hostOrUrl, String setCookieHeader) {
        if (setCookieHeader == null || setCookieHeader.length() == 0) {
            return;
        }
        int semi = setCookieHeader.indexOf(';');
        String pair = (semi >= 0 ? setCookieHeader.substring(0, semi) : setCookieHeader).trim();
        int eq = pair.indexOf('=');
        if (eq <= 0) {
            return;
        }
        String name = pair.substring(0, eq).trim();
        String value = pair.substring(eq + 1).trim();
        if (name.length() == 0) {
            return;
        }
        put(hostOrUrl, name, value);
    }

    /** 从 HttpURLConnection 响应头提取全部 Set-Cookie 并存入指定域名。 */
    public void storeFromConnection(String hostOrUrl, HttpURLConnection conn) {
        if (conn == null) {
            return;
        }
        try {
            storeHeaders(hostOrUrl, conn.getHeaderFields());
        } catch (Throwable ignored) {
            // Cookie 解析失败不影响主流程。
        }
    }

    /** 从响应头映射提取全部 Set-Cookie 并存入指定域名。 */
    public void storeHeaders(String hostOrUrl, Map<String, List<String>> headers) {
        String host = hostOf(hostOrUrl);
        if (headers == null || host.length() == 0) {
            return;
        }
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey() == null || !"set-cookie".equalsIgnoreCase(entry.getKey())) {
                continue;
            }
            List<String> values = entry.getValue();
            if (values == null) {
                continue;
            }
            for (String value : values) {
                parseSetCookie(host, value);
            }
        }
    }

    /** 返回指定域名（或 URL）的 Cookie 快照副本（非空，修改返回值不影响内部状态）。 */
    public Map<String, String> cookiesForHost(String hostOrUrl) {
        String host = hostOf(hostOrUrl);
        Map<String, String> copy = new LinkedHashMap<String, String>();
        if (host.length() == 0) {
            return copy;
        }
        synchronized (lock) {
            Map<String, String> jar = jars.get(host);
            if (jar != null && !jar.isEmpty()) {
                copy.putAll(jar);
            }
        }
        return copy;
    }

    /** 格式化指定域名（或 URL）的 Cookie 请求头值（如 "a=1; b=2"），无 Cookie 返回 ""。 */
    public String cookieHeader(String hostOrUrl) {
        Map<String, String> snapshot = cookiesForHost(hostOrUrl);
        if (snapshot.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : snapshot.entrySet()) {
            String key = entry.getKey();
            String value = entry.getValue();
            if (key == null || key.length() == 0 || value == null) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(key).append('=').append(value);
        }
        return sb.toString();
    }

    /** 清空指定域名（或 URL）的全部 Cookie。 */
    public void clear(String hostOrUrl) {
        String host = hostOf(hostOrUrl);
        if (host.length() == 0) {
            return;
        }
        synchronized (lock) {
            jars.remove(host);
        }
    }

    /** 清空全部域名的 Cookie。 */
    public void clearAll() {
        synchronized (lock) {
            jars.clear();
        }
    }

    /**
     * 提取 URL 或裸域名的 host（小写）；解析失败返回 ""。
     * 兼容完整 URL（含端口/路径）、裸域名及 IPv6（如 ::1 / [::1]）。
     */
    public static String hostOf(String url) {
        if (url == null) {
            return "";
        }
        String value = url.trim();
        if (value.length() == 0) {
            return "";
        }
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if (c <= ' ') {
                return "";
            }
        }
        if (value.indexOf("://") < 0) {
            int firstColon = value.indexOf(':');
            if (firstColon >= 0 && value.indexOf(':', firstColon + 1) >= 0
                    && !value.startsWith("[") && value.indexOf('/') < 0) {
                value = "http://[" + value + "]";
            } else {
                String lower = value.toLowerCase(Locale.US);
                value = (lower.endsWith(".onion") ? "http://" : "https://") + value;
            }
        }
        try {
            String host = new URL(value).getHost();
            return host == null ? "" : host.toLowerCase(Locale.US);
        } catch (Throwable ignored) {
            return "";
        }
    }
}
