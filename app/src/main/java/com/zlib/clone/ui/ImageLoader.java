package com.zlib.clone.ui;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.ViewGroup;
import android.widget.ImageView;

import com.zlib.clone.R;
import com.zlib.clone.net.Api;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.Comparator;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 极简异步图片加载：内存 LruCache + 轻量磁盘缓存 + 按目标尺寸采样解码 + 命名守护线程池。
 * 不依赖 OkHttp/Glide/AndroidX。
 */
public final class ImageLoader {

    private static final int THREADS = 4;
    private static final int CONNECT_TIMEOUT = 15000;
    private static final int READ_TIMEOUT = 15000;
    /** 封面解码最大目标边长（像素），避免大图直接按原分辨率占满内存缓存。 */
    private static final int MAX_DECODE_DIM = 480;
    /** 单张封面响应字节上限（8MB），防止异常或超大响应触发 OOM。 */
    private static final int MAX_IMAGE_BYTES = 8 * 1024 * 1024;
    /** 磁盘缓存上限（20MB），超限时按最旧修改时间淘汰。 */
    private static final long MAX_DISK_CACHE_BYTES = 20L * 1024L * 1024L;
    /** 触发淘汰后的目标水位（16MB），减少频繁遍历目录。 */
    private static final long DISK_CACHE_TARGET_BYTES = 16L * 1024L * 1024L;
    private static final String DISK_CACHE_SUBDIR = "covers";
    private static final char[] HEX = "0123456789abcdef".toCharArray();

    private static final AtomicInteger THREAD_COUNT = new AtomicInteger(0);

    private static ImageLoader instance;

    public static synchronized ImageLoader get() {
        if (instance == null) {
            instance = new ImageLoader();
        }
        return instance;
    }

    private final LruCache<String, Bitmap> cache;
    private final ExecutorService pool;
    private final Handler mainHandler;
    private final Object diskLock = new Object();
    private volatile File diskCacheDir;
    /** 快速惯性滑动（FLING）期间暂停新网络/磁盘解码，仅命中内存缓存，停滚后恢复。 */
    private volatile boolean paused;

    private ImageLoader() {
        int maxMemory = (int) Runtime.getRuntime().maxMemory();
        int cacheBytes = maxMemory / 8;
        if (cacheBytes <= 0) {
            cacheBytes = 8 * 1024 * 1024;
        }
        cache = new LruCache<String, Bitmap>(cacheBytes) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                return value == null ? 0 : value.getByteCount();
            }
        };
        pool = Executors.newFixedThreadPool(THREADS, new ThreadFactory() {
            @Override
            public Thread newThread(Runnable r) {
                Thread t = new Thread(r, "zlib-img-" + THREAD_COUNT.incrementAndGet());
                t.setDaemon(true);
                return t;
            }
        });
        mainHandler = new Handler(Looper.getMainLooper());
    }

    /** 控制快速滑动期间是否暂停后台加载。 */
    public void setPaused(boolean value) {
        this.paused = value;
    }

    /** 加载封面到 ImageView；相对路径会先经 Api.absolute() 补全。 */
    public void load(final String rawUrl, final ImageView imageView) {
        if (imageView == null) {
            return;
        }
        initDiskCache(imageView.getContext());
        imageView.animate().cancel();
        if (rawUrl == null || rawUrl.trim().length() == 0) {
            imageView.setTag(null);
            imageView.setAlpha(1.0f);
            imageView.setImageResource(R.drawable.ic_cover_fallback);
            return;
        }
        final String url = absolute(rawUrl);
        ViewGroup.LayoutParams lp = imageView.getLayoutParams();
        final int reqWidth = resolveTargetDim(imageView.getWidth(), lp == null ? 0 : lp.width);
        final int reqHeight = resolveTargetDim(imageView.getHeight(), lp == null ? 0 : lp.height);
        final String cacheKey = url + "#" + reqWidth + "x" + reqHeight;

        imageView.setTag(url);
        Bitmap cached = cache.get(cacheKey);
        if (cached != null && !cached.isRecycled()) {
            imageView.setAlpha(1.0f);
            imageView.setImageBitmap(cached);
            return;
        }
        imageView.setAlpha(1.0f);
        imageView.setImageResource(R.drawable.ic_cover_fallback);
        if (paused) {
            return;
        }
        pool.execute(new Runnable() {
            @Override
            public void run() {
                final Bitmap bitmap = loadBitmap(url, reqWidth, reqHeight);
                if (bitmap != null) {
                    cache.put(cacheKey, bitmap);
                }
                mainHandler.post(new Runnable() {
                    @Override
                    public void run() {
                        Object tag = imageView.getTag();
                        if (!(tag instanceof String) || !url.equals(tag)) {
                            return; // ImageView 已被复用去显示别的图。
                        }
                        if (bitmap != null) {
                            imageView.setImageBitmap(bitmap);
                            if (Ui.isAnimationsEnabled(imageView.getContext())) {
                                imageView.setAlpha(0f);
                                imageView.animate().alpha(1f).setDuration(150L).start();
                            } else {
                                imageView.setAlpha(1f);
                            }
                        } else {
                            imageView.setAlpha(1f);
                            imageView.setImageResource(R.drawable.ic_cover_fallback);
                        }
                    }
                });
            }
        });
    }

    private void initDiskCache(Context context) {
        if (diskCacheDir != null || context == null) {
            return;
        }
        try {
            Context app = context.getApplicationContext();
            File base = (app != null ? app : context).getCacheDir();
            if (base != null) {
                File dir = new File(base, DISK_CACHE_SUBDIR);
                if (dir.exists() || dir.mkdirs()) {
                    diskCacheDir = dir;
                }
            }
        } catch (Throwable ignored) {
            // 磁盘缓存初始化失败时退化为仅内存缓存。
        }
    }

    private static int resolveTargetDim(int measured, int layoutParam) {
        int dim = measured > 0 ? measured : (layoutParam > 0 ? layoutParam : MAX_DECODE_DIM);
        return Math.min(dim, MAX_DECODE_DIM);
    }

    private static String absolute(String rawUrl) {
        String url = rawUrl.trim();
        if (url.startsWith("http://") || url.startsWith("https://")) {
            return url;
        }
        try {
            String resolved = Api.get().absolute(url);
            if (resolved != null && resolved.length() > 0) {
                return resolved;
            }
        } catch (Throwable ignored) {
            // 保持原样，下载失败时显示占位。
        }
        return url;
    }

    private Bitmap loadBitmap(String url, int reqWidth, int reqHeight) {
        byte[] cachedBytes = readFromDisk(url);
        if (cachedBytes != null) {
            Bitmap fromDisk = decodeSampled(cachedBytes, reqWidth, reqHeight);
            if (fromDisk != null) {
                return fromDisk;
            }
            deleteFromDisk(url);
        }

        byte[] downloaded = downloadBytes(url);
        if (downloaded == null || downloaded.length == 0) {
            return null;
        }
        Bitmap decoded = decodeSampled(downloaded, reqWidth, reqHeight);
        if (decoded != null) {
            writeToDisk(url, downloaded);
        }
        return decoded;
    }

    private byte[] downloadBytes(String url) {
        HttpURLConnection connection = null;
        InputStream in = null;
        try {
            URL target = new URL(url);
            connection = (HttpURLConnection) target.openConnection();
            connection.setConnectTimeout(CONNECT_TIMEOUT);
            connection.setReadTimeout(READ_TIMEOUT);
            connection.setInstanceFollowRedirects(true);
            connection.setRequestProperty("Accept", "image/*");
            int code = connection.getResponseCode();
            if (code < 200 || code >= 300) {
                return null;
            }
            int contentLength = connection.getContentLength();
            if (contentLength > MAX_IMAGE_BYTES) {
                return null;
            }
            in = connection.getInputStream();
            return readBounded(in, MAX_IMAGE_BYTES);
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                    // 忽略关闭异常。
                }
            }
            if (connection != null) {
                connection.disconnect();
            }
        }
    }

    private static byte[] readBounded(InputStream in, int maxBytes) {
        if (in == null) {
            return null;
        }
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int total = 0;
            int n;
            while ((n = in.read(buffer)) != -1) {
                total += n;
                if (total > maxBytes) {
                    return null;
                }
                out.write(buffer, 0, n);
            }
            return out.toByteArray();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Bitmap decodeSampled(byte[] bytes, int reqWidth, int reqHeight) {
        if (bytes == null || bytes.length == 0) {
            return null;
        }
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null;
            }

            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = calculateInSampleSize(
                    bounds.outWidth, bounds.outHeight, reqWidth, reqHeight);
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            Bitmap bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            if (bitmap == null) {
                opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
                bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, opts);
            }
            return bitmap;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int calculateInSampleSize(int rawWidth, int rawHeight,
                                             int reqWidth, int reqHeight) {
        int inSampleSize = 1;
        if (rawWidth <= 0 || rawHeight <= 0) {
            return 1;
        }
        int targetW = reqWidth > 0 ? reqWidth : MAX_DECODE_DIM;
        int targetH = reqHeight > 0 ? reqHeight : MAX_DECODE_DIM;
        if (rawHeight > targetH || rawWidth > targetW) {
            int halfHeight = rawHeight / 2;
            int halfWidth = rawWidth / 2;
            while ((halfHeight / inSampleSize) >= targetH
                    && (halfWidth / inSampleSize) >= targetW) {
                inSampleSize *= 2;
            }
            while ((rawWidth / inSampleSize) > MAX_DECODE_DIM * 2
                    || (rawHeight / inSampleSize) > MAX_DECODE_DIM * 2) {
                inSampleSize *= 2;
            }
        }
        return inSampleSize;
    }

    private File cacheFile(String url) {
        File dir = diskCacheDir;
        if (dir == null || url == null) {
            return null;
        }
        String key = sha1Hex(url);
        if (key == null) {
            return null;
        }
        return new File(dir, key);
    }

    private byte[] readFromDisk(String url) {
        File file = cacheFile(url);
        if (file == null || !file.isFile()) {
            return null;
        }
        long length = file.length();
        if (length <= 0 || length > MAX_IMAGE_BYTES) {
            return null;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(file);
            byte[] data = readBounded(in, MAX_IMAGE_BYTES);
            if (data != null && data.length > 0) {
                file.setLastModified(System.currentTimeMillis());
                return data;
            }
            return null;
        } catch (Throwable ignored) {
            return null;
        } finally {
            if (in != null) {
                try {
                    in.close();
                } catch (Throwable ignored) {
                    // 忽略关闭异常。
                }
            }
        }
    }

    private void deleteFromDisk(String url) {
        File file = cacheFile(url);
        if (file != null && file.exists()) {
            try {
                file.delete();
            } catch (Throwable ignored) {
                // 忽略清理异常。
            }
        }
    }

    private void writeToDisk(String url, byte[] bytes) {
        File dir = diskCacheDir;
        File target = cacheFile(url);
        if (dir == null || target == null || bytes == null || bytes.length == 0) {
            return;
        }
        synchronized (diskLock) {
            File tmp = new File(dir, target.getName() + ".tmp");
            FileOutputStream out = null;
            boolean written = false;
            try {
                if (!dir.exists()) {
                    dir.mkdirs();
                }
                out = new FileOutputStream(tmp);
                out.write(bytes);
                out.flush();
                written = true;
            } catch (Throwable ignored) {
                written = false;
            } finally {
                if (out != null) {
                    try {
                        out.close();
                    } catch (Throwable ignored) {
                        // 忽略关闭异常。
                    }
                }
            }
            if (written) {
                if (target.exists()) {
                    target.delete();
                }
                if (!tmp.renameTo(target)) {
                    tmp.delete();
                } else {
                    pruneDiskCacheLocked(dir);
                }
            } else if (tmp.exists()) {
                tmp.delete();
            }
        }
    }

    private void pruneDiskCacheLocked(File dir) {
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) {
            return;
        }
        long total = 0L;
        for (int i = 0; i < files.length; i++) {
            if (files[i].isFile()) {
                total += files[i].length();
            }
        }
        if (total <= MAX_DISK_CACHE_BYTES) {
            return;
        }
        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                long diff = a.lastModified() - b.lastModified();
                return diff < 0L ? -1 : (diff > 0L ? 1 : 0);
            }
        });
        for (int i = 0; i < files.length && total > DISK_CACHE_TARGET_BYTES; i++) {
            File f = files[i];
            if (!f.isFile()) {
                continue;
            }
            long len = f.length();
            if (f.delete()) {
                total -= len;
            }
        }
    }

    private static String sha1Hex(String value) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] digest = md.digest(value.getBytes(StandardCharsets.UTF_8));
            char[] out = new char[digest.length * 2];
            for (int i = 0; i < digest.length; i++) {
                int v = digest[i] & 0xFF;
                out[i * 2] = HEX[v >>> 4];
                out[i * 2 + 1] = HEX[v & 0x0F];
            }
            return new String(out);
        } catch (Throwable ignored) {
            return String.valueOf(value.hashCode());
        }
    }
}
