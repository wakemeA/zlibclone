package com.zlib.clone.data;

import android.content.Context;
import android.content.SharedPreferences;

import com.zlib.clone.model.User;
import com.zlib.clone.net.Hosts;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * 全局偏好设置（SharedPreferences 封装）。
 *
 * 所有方法都对"未 init"的场景做了兜底（返回默认值 / 不写入），
 * 但正常流程要求 {@code App.onCreate()} 里先调用 {@link #init(Context)}。
 *
 * 已登录判定：userId > 0 且 userKey 非空（与原始 App 语义一致）。
 */
public final class Prefs {

    private static final String FILE_NAME = "zlibclone_prefs";

    private static final String KEY_USER_ID = "user_id";
    private static final String KEY_USER_KEY = "remix_userkey";
    private static final String KEY_HOST = "host";
    private static final String KEY_DYNAMIC_HOSTS = "dynamic_hosts";
    private static final String KEY_LANGUAGE = "language";
    private static final String KEY_THEME_MODE = "theme_mode";
    private static final String KEY_SEARCH_HISTORY = "search_history";
    private static final String KEY_LOCAL_DOWNLOADS = "local_downloads";

    /** 主题模式：0=跟随系统，1=暖纸浅色，2=护眼深色。 */
    public static final int THEME_SYSTEM = 0;
    public static final int THEME_LIGHT = 1;
    public static final int THEME_DARK = 2;

    /** 官方域名列表缓存上限，避免无限增长。 */
    private static final int MAX_DYNAMIC_HOSTS = 24;
    private static final int MAX_SEARCH_HISTORY = 10;
    private static final int MAX_LOCAL_DOWNLOADS = 100;

    private static final String DEFAULT_HOST = Hosts.DEFAULT_HOST;
    private static final String DEFAULT_LANGUAGE = "en";

    private static Context sContext;
    private static SharedPreferences sPrefs;

    private Prefs() {
    }

    public static void init(Context c) {
        if (c == null) {
            return;
        }
        Context app = c.getApplicationContext();
        sContext = (app != null) ? app : c;
        sPrefs = sContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE);
    }

    private static SharedPreferences sp() {
        if (sPrefs == null && sContext != null) {
            sPrefs = sContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE);
        }
        return sPrefs;
    }

    // ---------------------------------------------------------------- 登录态

    public static boolean isLoggedIn() {
        return userId() > 0 && userKey().length() > 0;
    }

    public static int userId() {
        SharedPreferences p = sp();
        if (p == null) {
            return 0;
        }
        try {
            return p.getInt(KEY_USER_ID, 0);
        } catch (ClassCastException e) {
            return 0;
        }
    }

    public static String userKey() {
        SharedPreferences p = sp();
        if (p == null) {
            return "";
        }
        try {
            String key = p.getString(KEY_USER_KEY, "");
            return (key == null) ? "" : key;
        } catch (ClassCastException e) {
            return "";
        }
    }

    public static void setUser(User u) {
        if (u == null) {
            clearUser();
            return;
        }
        SharedPreferences p = sp();
        if (p == null) {
            return;
        }
        p.edit()
                .putInt(KEY_USER_ID, u.id)
                .putString(KEY_USER_KEY, (u.remixUserkey == null) ? "" : u.remixUserkey)
                .apply();
    }

    public static void clearUser() {
        SharedPreferences p = sp();
        if (p == null) {
            return;
        }
        p.edit()
                .remove(KEY_USER_ID)
                .remove(KEY_USER_KEY)
                .apply();
    }

    // ------------------------------------------------------------------ 服务器

    public static String host() {
        SharedPreferences p = sp();
        String raw = null;
        if (p != null) {
            try {
                raw = p.getString(KEY_HOST, DEFAULT_HOST);
            } catch (ClassCastException e) {
                raw = null;
            }
        }
        return normalizeHost(raw);
    }

    public static void setHost(String host) {
        SharedPreferences p = sp();
        if (p == null) {
            return;
        }
        p.edit().putString(KEY_HOST, normalizeHost(host)).apply();
    }

    /**
     * 官方 {@code /eapi/info/domains} 缓存下来的域名（保持原始顺序，可能含 scheme）。
     * 每次启动成功后异步刷新；读取失败返回空列表，调用方应回落到内置域名。
     */
    public static List<String> dynamicHosts() {
        List<String> result = new ArrayList<String>();
        SharedPreferences p = sp();
        if (p == null) {
            return result;
        }
        String raw;
        try {
            raw = p.getString(KEY_DYNAMIC_HOSTS, "");
        } catch (ClassCastException e) {
            raw = "";
        }
        if (raw == null || raw.length() == 0) {
            return result;
        }
        String[] lines = raw.split("\n");
        for (int i = 0; i < lines.length && result.size() < MAX_DYNAMIC_HOSTS; i++) {
            String value = lines[i].trim();
            if (value.length() > 0 && !result.contains(value)) {
                result.add(value);
            }
        }
        return result;
    }

    /** 写入官方域名列表缓存；空列表会清空缓存（不写入空串以外的东西）。 */
    public static void setDynamicHosts(List<String> hosts) {
        SharedPreferences p = sp();
        if (p == null) {
            return;
        }
        List<String> unique = new ArrayList<String>();
        if (hosts != null) {
            for (int i = 0; i < hosts.size() && unique.size() < MAX_DYNAMIC_HOSTS; i++) {
                String value = hosts.get(i) == null ? "" : hosts.get(i).trim();
                if (value.length() > 0 && !unique.contains(value)) {
                    unique.add(value);
                }
            }
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < unique.size(); i++) {
            if (i > 0) {
                sb.append('\n');
            }
            sb.append(unique.get(i));
        }
        p.edit().putString(KEY_DYNAMIC_HOSTS, sb.toString()).apply();
    }

    // -------------------------------------------------------------------- 语言

    public static String language() {
        SharedPreferences p = sp();
        String lang = null;
        if (p != null) {
            try {
                lang = p.getString(KEY_LANGUAGE, DEFAULT_LANGUAGE);
            } catch (ClassCastException e) {
                lang = null;
            }
        }
        if (lang == null) {
            return DEFAULT_LANGUAGE;
        }
        lang = lang.trim();
        return (lang.length() == 0) ? DEFAULT_LANGUAGE : lang;
    }

    public static void setLanguage(String lang) {
        SharedPreferences p = sp();
        if (p == null) {
            return;
        }
        String value = (lang == null) ? DEFAULT_LANGUAGE : lang.trim();
        if (value.length() == 0) {
            value = DEFAULT_LANGUAGE;
        }
        p.edit().putString(KEY_LANGUAGE, value).apply();
    }

    // ------------------------------------------------------------------ 外观主题

    public static int themeMode() {
        SharedPreferences p = sp();
        if (p == null) {
            return THEME_SYSTEM;
        }
        try {
            int mode = p.getInt(KEY_THEME_MODE, THEME_SYSTEM);
            if (mode == THEME_LIGHT || mode == THEME_DARK) {
                return mode;
            }
            return THEME_SYSTEM;
        } catch (ClassCastException e) {
            return THEME_SYSTEM;
        }
    }

    public static void setThemeMode(int mode) {
        SharedPreferences p = sp();
        if (p == null) {
            return;
        }
        int safe = (mode == THEME_LIGHT || mode == THEME_DARK) ? mode : THEME_SYSTEM;
        p.edit().putInt(KEY_THEME_MODE, safe).apply();
    }

    // ---------------------------------------------------------------- 搜索历史

    public static List<String> searchHistory() {
        List<String> list = new ArrayList<String>();
        SharedPreferences p = sp();
        if (p == null) {
            return list;
        }
        try {
            String raw = p.getString(KEY_SEARCH_HISTORY, "");
            if (raw == null || raw.length() == 0) {
                return list;
            }
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length() && list.size() < MAX_SEARCH_HISTORY; i++) {
                String item = array.optString(i, "").trim();
                if (item.length() > 0 && !list.contains(item)) {
                    list.add(item);
                }
            }
        } catch (Throwable ignored) {
            // 解析异常时返回空历史。
        }
        return list;
    }

    public static void addSearchHistory(String query) {
        SharedPreferences p = sp();
        if (p == null || query == null) {
            return;
        }
        String trimmed = query.trim();
        if (trimmed.length() == 0) {
            return;
        }
        List<String> list = searchHistory();
        list.remove(trimmed);
        list.add(0, trimmed);
        while (list.size() > MAX_SEARCH_HISTORY) {
            list.remove(list.size() - 1);
        }
        saveSearchHistory(p, list);
    }

    public static void removeSearchHistory(String query) {
        SharedPreferences p = sp();
        if (p == null || query == null) {
            return;
        }
        List<String> list = searchHistory();
        if (list.remove(query.trim())) {
            saveSearchHistory(p, list);
        }
    }

    public static void clearSearchHistory() {
        SharedPreferences p = sp();
        if (p == null) {
            return;
        }
        p.edit().remove(KEY_SEARCH_HISTORY).apply();
    }

    private static void saveSearchHistory(SharedPreferences p, List<String> list) {
        JSONArray array = new JSONArray();
        for (int i = 0; i < list.size() && i < MAX_SEARCH_HISTORY; i++) {
            array.put(list.get(i));
        }
        p.edit().putString(KEY_SEARCH_HISTORY, array.toString()).apply();
    }

    // -------------------------------------------------------------- 本地下载记录

    public static void saveDownloadId(int bookId, long downloadId) {
        SharedPreferences p = sp();
        if (p == null || bookId <= 0 || downloadId <= 0L) {
            return;
        }
        try {
            String raw = p.getString(KEY_LOCAL_DOWNLOADS, "");
            JSONObject obj = (raw != null && raw.length() > 0)
                    ? new JSONObject(raw) : new JSONObject();
            obj.put(String.valueOf(bookId), downloadId);
            if (obj.length() > MAX_LOCAL_DOWNLOADS) {
                Iterator<String> keys = obj.keys();
                if (keys.hasNext()) {
                    obj.remove(keys.next());
                }
            }
            p.edit().putString(KEY_LOCAL_DOWNLOADS, obj.toString()).apply();
        } catch (Throwable ignored) {
            // 写入失败不影响下载主流程。
        }
    }

    public static long getDownloadId(int bookId) {
        SharedPreferences p = sp();
        if (p == null || bookId <= 0) {
            return -1L;
        }
        try {
            String raw = p.getString(KEY_LOCAL_DOWNLOADS, "");
            if (raw == null || raw.length() == 0) {
                return -1L;
            }
            JSONObject obj = new JSONObject(raw);
            return obj.optLong(String.valueOf(bookId), -1L);
        } catch (Throwable ignored) {
            return -1L;
        }
    }

    public static void removeDownloadId(int bookId) {
        SharedPreferences p = sp();
        if (p == null || bookId <= 0) {
            return;
        }
        try {
            String raw = p.getString(KEY_LOCAL_DOWNLOADS, "");
            if (raw == null || raw.length() == 0) {
                return;
            }
            JSONObject obj = new JSONObject(raw);
            if (obj.has(String.valueOf(bookId))) {
                obj.remove(String.valueOf(bookId));
                p.edit().putString(KEY_LOCAL_DOWNLOADS, obj.toString()).apply();
            }
        } catch (Throwable ignored) {
            // 忽略。
        }
    }

    // -------------------------------------------------------------------- 内部

    /**
     * 规范化 host：
     * - 缺 scheme 时补 "https://"（.onion 地址补 "http://"）
     * - 去掉结尾多余的 "/"，最后统一补一个 "/"（保证 host() 永远以 "/" 结尾）
     * - null / 空串 → 默认 {@link Hosts#DEFAULT_HOST}
     */
    private static String normalizeHost(String raw) {
        if (raw == null) {
            return DEFAULT_HOST;
        }
        String host = raw.trim();
        if (host.length() == 0) {
            return DEFAULT_HOST;
        }
        String lower = host.toLowerCase(Locale.US);
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            if (lower.endsWith(".onion")) {
                host = "http://" + host;
            } else {
                host = "https://" + host;
            }
            lower = host.toLowerCase(Locale.US);
        }
        int schemeEnd = lower.indexOf("://");
        if (schemeEnd < 0) {
            return DEFAULT_HOST;
        }
        String scheme = host.substring(0, schemeEnd + 3);
        String rest = host.substring(schemeEnd + 3);
        while (rest.endsWith("/")) {
            rest = rest.substring(0, rest.length() - 1);
        }
        if (rest.length() == 0) {
            return DEFAULT_HOST;
        }
        return scheme + rest + "/";
    }
}
