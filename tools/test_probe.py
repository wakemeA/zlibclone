#!/usr/bin/env python3
"""离线验证 Hosts 的并行探活、书库级校验回落与动态域名优先级。

做法：把生产代码 app/.../net/Hosts.java **原样** 和 Api/Prefs 测试替身一起编译，
在 JVM 上跑确定性时序断言。替身只模拟“基本探活耗时/结果 + 书库校验耗时/结果”，
不访问网络、不涉及 Android 运行时。

需要的只有 Python 3 和 JDK；不代表真机或真实镜像的测试。
"""
from pathlib import Path
import shutil
import subprocess
import tempfile

ROOT = Path(__file__).resolve().parents[1]
HOSTS_JAVA = ROOT / 'app/src/main/java/com/zlib/clone/net/Hosts.java'

API_STUB = '''package com.zlib.clone.net;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 探活用的 Api 替身：按 host 配置基本探活/书库校验的耗时和结果。 */
public final class Api {
    public static final class Cfg {
        public long basicMs;
        public long contentMs;
        public boolean basicOk = true;
        public boolean contentOk = true;
    }

    private static final Api INSTANCE = new Api();
    public static final Map<String, Cfg> CFG = new HashMap<String, Cfg>();

    public static Api get() { return INSTANCE; }

    public static Cfg cfg(String host) {
        String key = keyOf(host);
        Cfg c = CFG.get(key);
        if (c == null) {
            c = new Cfg();
            CFG.put(key, c);
        }
        return c;
    }

    public String probeHost(String host) {
        Cfg c = cfg(host);
        sleep(c.basicMs);
        return c.basicOk ? "https://" + keyOf(host) + "/" : null;
    }

    public boolean probeContent(String base) {
        Cfg c = cfg(base);
        sleep(c.contentMs);
        return c.contentOk;
    }

    public List<String> domains() { return new ArrayList<String>(); }

    public static String keyOf(String url) {
        String value = (url == null) ? "" : url.trim().toLowerCase(Locale.US);
        int scheme = value.indexOf("://");
        if (scheme >= 0) {
            value = value.substring(scheme + 3);
        }
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        return value;
    }

    static void sleep(long ms) {
        if (ms <= 0) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
'''

PREFS_STUB = '''package com.zlib.clone.data;

import java.util.ArrayList;
import java.util.List;

/** 内存版 Prefs 替身。 */
public final class Prefs {
    public static String HOST = "https://last.test/";
    public static List<String> DYNAMIC = new ArrayList<String>();

    public static String host() { return HOST; }

    public static List<String> dynamicHosts() { return new ArrayList<String>(DYNAMIC); }

    public static void setDynamicHosts(List<String> hosts) {
        DYNAMIC = new ArrayList<String>(hosts == null ? new ArrayList<String>() : hosts);
    }
}
'''

TEST_JAVA = '''import com.zlib.clone.data.Prefs;
import com.zlib.clone.net.Api;
import com.zlib.clone.net.Hosts;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public class ProbeTest {
    static int assertions;

    static void check(boolean ok, String message) {
        if (!ok) {
            throw new AssertionError(message);
        }
        assertions++;
    }

    static void reset() {
        Api.CFG.clear();
        Prefs.HOST = "https://last.test/";
        Prefs.DYNAMIC = new ArrayList<String>();
    }

    public static void main(String[] args) {
        // 1. hostOf：补 scheme / 裸域名 / onion / 非法输入。
        check("z-lib.gd".equals(Hosts.hostOf("https://z-lib.gd/")), "hostOf scheme");
        check("z-lib.gd".equals(Hosts.hostOf("Z-LIB.GD")), "hostOf bare uppercase");
        check("bookszlib.onion".equals(Hosts.hostOf("bookszlib.onion")), "hostOf onion");
        check("".equals(Hosts.hostOf("not a url")), "hostOf invalid");

        // 2. startupCandidates：上次地址 → 动态域名 → 内置，按 host 去重。
        reset();
        Prefs.HOST = "https://z-lib.gd/";
        Prefs.DYNAMIC = new ArrayList<String>(Arrays.asList(
                "dyn-one.test", "dyn-one.test", "https://dyn-two.test/"));
        List<String> candidates = Hosts.startupCandidates();
        check(candidates.get(0).equals("https://z-lib.gd/"), "last host first");
        check(Hosts.hostOf(candidates.get(1)).equals("dyn-one.test"), "dynamic after last host");
        check(Hosts.hostOf(candidates.get(2)).equals("dyn-two.test"), "dynamic deduped");
        int sameHost = 0;
        for (String candidate : candidates) {
            if (Hosts.hostOf(candidate).equals("z-lib.gd")) {
                sameHost++;
            }
        }
        check(sameHost == 1, "built-in duplicate removed");
        check(candidates.size() == 3 + Hosts.BUILT_IN.length - 1, "candidate count");

        // 3. 并行：最快通过书库校验的胜出（串行需要约 500ms）。
        reset();
        Api.cfg("fast.test").basicMs = 40;
        Api.cfg("fast.test").contentMs = 40;
        Api.cfg("slow.test").basicMs = 20;
        Api.cfg("slow.test").contentMs = 400;
        long started = System.currentTimeMillis();
        String picked = Hosts.probeFirst(Arrays.asList("fast.test", "slow.test"), 5000);
        long elapsed = System.currentTimeMillis() - started;
        check("https://fast.test/".equals(picked), "fastest deep probe wins");
        check(elapsed < 400, "parallel probe elapsed=" + elapsed);

        // 4. 书库级校验优先：晚到的深度成功压过早到的 basic 成功。
        reset();
        Api.cfg("basic-only.test").basicMs = 10;
        Api.cfg("basic-only.test").contentMs = 10;
        Api.cfg("basic-only.test").contentOk = false;
        Api.cfg("deep-good.test").basicMs = 200;
        Api.cfg("deep-good.test").contentMs = 200;
        picked = Hosts.probeFirst(Arrays.asList("basic-only.test", "deep-good.test"), 5000);
        check("https://deep-good.test/".equals(picked), "deep success preferred");

        // 5. 回落：深度全失败时返回 basic 成功项。
        reset();
        Api.cfg("fallback.test").basicMs = 10;
        Api.cfg("fallback.test").contentMs = 10;
        Api.cfg("fallback.test").contentOk = false;
        Api.cfg("dead.test").basicOk = false;
        picked = Hosts.probeFirst(Arrays.asList("fallback.test", "dead.test"), 5000);
        check("https://fallback.test/".equals(picked), "fallback to basic probe");

        // 6. 全部失败 / 非法候选。
        reset();
        Api.cfg("dead-1.test").basicOk = false;
        Api.cfg("dead-2.test").basicOk = false;
        check(Hosts.probeFirst(Arrays.asList("dead-1.test", "dead-2.test"), 2000) == null,
                "all fail returns null");
        check(Hosts.probeFirst(Arrays.asList("not a url"), 500) == null,
                "invalid candidates ignored");

        // 7. 预算截止：慢候选不能拖垮启动。
        reset();
        Api.cfg("hang.test").basicMs = 3000;
        started = System.currentTimeMillis();
        picked = Hosts.probeFirst(Arrays.asList("hang.test"), 200);
        elapsed = System.currentTimeMillis() - started;
        check(picked == null, "budget cut returns null");
        check(elapsed < 1500, "budget respected elapsed=" + elapsed);

        // 8. 裸域名候选会被规范化。
        reset();
        Api.cfg("bare.test").basicMs = 5;
        Api.cfg("bare.test").contentMs = 5;
        check("https://bare.test/".equals(Hosts.probeFirst(Arrays.asList("bare.test"), 2000)),
                "scheme added for bare domain");

        // 9. pickNext：跳过当前 host，动态域名优先于内置域名。
        reset();
        Prefs.HOST = "https://cur.test/";
        Prefs.DYNAMIC = new ArrayList<String>(Arrays.asList("cur.test", "dyn.test"));
        for (String builtIn : Hosts.BUILT_IN) {
            Api.cfg(Hosts.hostOf(builtIn)).basicOk = false;
        }
        Api.cfg("dyn.test").basicMs = 10;
        Api.cfg("dyn.test").contentMs = 10;
        check("https://dyn.test/".equals(Hosts.pickNext("https://cur.test/")),
                "pickNext uses dynamic and skips current");

        // 10. pickNext：动态域名不可用时回落到内置域名。
        reset();
        Prefs.HOST = "https://cur.test/";
        Prefs.DYNAMIC = new ArrayList<String>(Arrays.asList("dyn-bad.test"));
        for (String builtIn : Hosts.BUILT_IN) {
            Api.cfg(Hosts.hostOf(builtIn)).basicOk = false;
        }
        Api.cfg("dyn-bad.test").basicOk = false;
        String target = Hosts.hostOf(Hosts.BUILT_IN[1]);
        Api.cfg(target).basicOk = true;
        Api.cfg(target).basicMs = 10;
        Api.cfg(target).contentMs = 10;
        check(("https://" + target + "/").equals(Hosts.pickNext("https://cur.test/")),
                "pickNext falls back to built-in");

        System.out.println("PASS: " + assertions + " deterministic probe assertions");
        System.out.println("LIMIT: JVM timing doubles; not device/network testing");
    }
}
'''


def main():
    tmp = Path(tempfile.mkdtemp(prefix='zlib-probe-test-'))
    try:
        classes = tmp / 'classes'
        classes.mkdir()
        (tmp / 'ProbeTest.java').write_text(TEST_JAVA, encoding='utf-8')
        api = tmp / 'Api.java'
        api.write_text(API_STUB, encoding='utf-8')
        prefs = tmp / 'Prefs.java'
        prefs.write_text(PREFS_STUB, encoding='utf-8')

        subprocess.check_call([
            'javac', '-source', '8', '-target', '8', '-Xlint:-options',
            '-encoding', 'UTF-8', '-d', str(classes),
            str(HOSTS_JAVA), str(api), str(prefs), str(tmp / 'ProbeTest.java'),
        ])
        subprocess.check_call(['java', '-cp', str(classes), 'ProbeTest'])
    finally:
        shutil.rmtree(tmp, ignore_errors=True)


if __name__ == '__main__':
    main()
