package com.gbc.server.storage;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.sql.Driver;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.Comparator;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * 可选 SQLite JDBC 驱动加载器：
 * 1) 优先复用服务端内置 org.sqlite.JDBC（Bukkit/Paper/Folia 零配置直连）；
 * 2) 其次扫描插件外置驱动目录（如 libs/sqlite-jdbc-*.jar），通过缓存的 URLClassLoader 直接加载 Driver，
 *    绕过 DriverManager 的 ClassLoader 隔离并避免 JNI 原生库在重载/迁移时重复加载报错；
 * 3) 仅在显式开启 auto-download 时按需下载官方 sqlite-jdbc JAR，并在默认地址下强制校验 SHA-256。
 */
public final class SqliteDriverLoader {
    public static final String SQLITE_JDBC_VERSION = "3.45.3.0";
    public static final String DEFAULT_DRIVER_FILENAME = "sqlite-jdbc-" + SQLITE_JDBC_VERSION + ".jar";
    public static final String DEFAULT_DOWNLOAD_URL =
            "https://repo1.maven.org/maven2/org/xerial/sqlite-jdbc/"
                    + SQLITE_JDBC_VERSION + "/" + DEFAULT_DRIVER_FILENAME;
    public static final String DEFAULT_DRIVER_SHA256 =
            "cd55db695548e9b1ba38070109f809052e9ed377256f6218b9e4cd4ee603ab55";

    private static final String DRIVER_CLASS_NAME = "org.sqlite.JDBC";
    private static final Map<String, Driver> EXTERNAL_DRIVER_CACHE = new ConcurrentHashMap<>();

    private SqliteDriverLoader() {
    }

    public static final class ResolvedDriver {
        public final Driver driver;
        public final String source;

        public ResolvedDriver(Driver driver, String source) {
            this.driver = driver;
            this.source = source;
        }
    }

    public static ResolvedDriver load(File driverDir, boolean autoDownload, String customUrl, Logger logger)
            throws SQLException {
        Driver classpathDriver = tryLoadClasspathDriver();
        if (classpathDriver != null) {
            return new ResolvedDriver(classpathDriver, "classpath");
        }

        File localJar = findLocalDriverJar(driverDir);
        if (localJar == null && autoDownload) {
            localJar = downloadDriverJar(driverDir, customUrl, logger);
        }

        if (localJar != null) {
            Driver external = loadExternalDriverJar(localJar);
            return new ResolvedDriver(external, localJar.getAbsolutePath());
        }

        String dirHint = driverDir == null ? "libs" : driverDir.getAbsolutePath();
        throw new SQLException(
                "未找到 SQLite JDBC 驱动 (org.sqlite.JDBC)。"
                        + "请将 " + DEFAULT_DRIVER_FILENAME + " 放入目录: " + dirHint
                        + "（下载地址: " + DEFAULT_DOWNLOAD_URL + "），"
                        + "或在 config.yml 中设置 database.sqlite.auto-download: true 自动下载，"
                        + "也可将 database.type 设为 json 使用零依赖内置 JSON 存储。");
    }

    public static Driver tryLoadClasspathDriver() {
        try {
            Class<?> cls = Class.forName(DRIVER_CLASS_NAME);
            Object instance = cls.getDeclaredConstructor().newInstance();
            if (instance instanceof Driver) {
                return (Driver) instance;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static File findLocalDriverJar(File driverDir) {
        if (driverDir == null || !driverDir.isDirectory()) {
            return null;
        }
        File preferred = new File(driverDir, DEFAULT_DRIVER_FILENAME);
        if (preferred.isFile() && preferred.length() > 0) {
            return preferred;
        }
        File[] files = driverDir.listFiles();
        if (files == null || files.length == 0) {
            return null;
        }
        Arrays.sort(files, new Comparator<File>() {
            @Override
            public int compare(File a, File b) {
                return b.getName().compareToIgnoreCase(a.getName());
            }
        });
        for (File f : files) {
            if (!f.isFile() || f.length() <= 0) {
                continue;
            }
            String lower = f.getName().toLowerCase(Locale.ROOT);
            if (lower.startsWith("sqlite-jdbc") && lower.endsWith(".jar")) {
                return f;
            }
        }
        return null;
    }

    private static Driver loadExternalDriverJar(File jarFile) throws SQLException {
        String key;
        try {
            key = jarFile.getCanonicalPath();
        } catch (IOException ex) {
            key = jarFile.getAbsolutePath();
        }
        Driver cached = EXTERNAL_DRIVER_CACHE.get(key);
        if (cached != null) {
            return cached;
        }
        synchronized (EXTERNAL_DRIVER_CACHE) {
            cached = EXTERNAL_DRIVER_CACHE.get(key);
            if (cached != null) {
                return cached;
            }
            try {
                URLClassLoader loader = new URLClassLoader(
                        new URL[] { jarFile.toURI().toURL() },
                        SqliteDriverLoader.class.getClassLoader());
                Class<?> cls = Class.forName(DRIVER_CLASS_NAME, true, loader);
                Object instance = cls.getDeclaredConstructor().newInstance();
                if (!(instance instanceof Driver)) {
                    throw new SQLException("外部 JAR 中的 org.sqlite.JDBC 不是有效的 java.sql.Driver: " + jarFile.getName());
                }
                Driver driver = (Driver) instance;
                EXTERNAL_DRIVER_CACHE.put(key, driver);
                return driver;
            } catch (SQLException ex) {
                throw ex;
            } catch (Throwable ex) {
                throw new SQLException("加载外部 SQLite 驱动失败 (" + jarFile.getAbsolutePath() + "): " + ex.getMessage(), ex);
            }
        }
    }

    private static File downloadDriverJar(File driverDir, String customUrl, Logger logger) throws SQLException {
        if (driverDir == null) {
            throw new SQLException("无法下载 SQLite 驱动：未指定驱动存放目录");
        }
        if (!driverDir.exists() && !driverDir.mkdirs()) {
            throw new SQLException("无法创建 SQLite 驱动目录: " + driverDir.getAbsolutePath());
        }
        boolean useDefault = (customUrl == null || customUrl.trim().isEmpty());
        String downloadUrl = useDefault ? DEFAULT_DOWNLOAD_URL : customUrl.trim();
        if (!downloadUrl.startsWith("https://") && !downloadUrl.startsWith("http://")) {
            throw new SQLException("无效的 SQLite 驱动下载地址（仅支持 http/https）: " + downloadUrl);
        }

        if (logger != null) {
            logger.info("正在下载可选 SQLite JDBC 驱动: " + downloadUrl);
        }

        Path target = driverDir.toPath().resolve(DEFAULT_DRIVER_FILENAME);
        Path tmp = driverDir.toPath().resolve(DEFAULT_DRIVER_FILENAME + ".tmp");
        try {
            HttpURLConnection conn = (HttpURLConnection) new URL(downloadUrl).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setConnectTimeout(15_000);
            conn.setReadTimeout(60_000);
            conn.setRequestProperty("User-Agent", "GBCServerPlugin/SqliteDriverLoader");
            int status = conn.getResponseCode();
            if (status < 200 || status >= 300) {
                throw new SQLException("下载 SQLite 驱动失败，HTTP 状态码: " + status + " (" + downloadUrl + ")");
            }
            MessageDigest sha256 = MessageDigest.getInstance("SHA-256");
            try (InputStream in = conn.getInputStream();
                 OutputStream out = Files.newOutputStream(tmp)) {
                byte[] buf = new byte[16 * 1024];
                int n;
                while ((n = in.read(buf)) >= 0) {
                    if (n > 0) {
                        out.write(buf, 0, n);
                        sha256.update(buf, 0, n);
                    }
                }
            } finally {
                conn.disconnect();
            }

            String actualHash = toHex(sha256.digest());
            if (useDefault && !DEFAULT_DRIVER_SHA256.equalsIgnoreCase(actualHash)) {
                Files.deleteIfExists(tmp);
                throw new SQLException("下载的 SQLite 驱动 SHA-256 校验失败，期望 "
                        + DEFAULT_DRIVER_SHA256 + "，实际 " + actualHash);
            }
            try {
                Files.move(tmp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException ignored) {
                Files.move(tmp, target, StandardCopyOption.REPLACE_EXISTING);
            }
            if (logger != null) {
                logger.info("SQLite JDBC 驱动下载完成并已校验: " + target.toAbsolutePath());
            }
            return target.toFile();
        } catch (SQLException ex) {
            safeDelete(tmp);
            throw ex;
        } catch (Exception ex) {
            safeDelete(tmp);
            throw new SQLException("下载 SQLite 驱动失败 (" + downloadUrl + "): " + ex.getMessage(), ex);
        }
    }

    private static void safeDelete(Path p) {
        try {
            Files.deleteIfExists(p);
        } catch (IOException ignored) {
        }
    }

    private static String toHex(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) {
            int v = b & 0xFF;
            if (v < 16) {
                sb.append('0');
            }
            sb.append(Integer.toHexString(v));
        }
        return sb.toString();
    }
}
