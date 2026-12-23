package com.gbc.server.service;

import org.mindrot.jbcrypt.BCrypt;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 密码哈希、随机令牌与用户名规范化工具。
 * 兼容 Go 版 bcrypt ($2a$ / $2b$ / $2y$) 哈希格式。
 */
public final class PasswordUtil {
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final char[] COUPON_ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".toCharArray();
    private static final Pattern USERNAME_PATTERN = Pattern.compile("^[A-Za-z0-9_]{3,16}$");
    private static final Pattern FLOODGATE_BODY_PATTERN = Pattern.compile("^[A-Za-z0-9_][A-Za-z0-9_ ]{0,29}[A-Za-z0-9_]$");
    private static final String DUMMY_HASH = BCrypt.hashpw("gbc-dummy-timing-guard", BCrypt.gensalt(10));

    private PasswordUtil() {
    }

    public static void validatePasswordLength(String rawPassword, int minChars, String label) {
        if (rawPassword == null || rawPassword.length() < minChars) {
            throw new IllegalArgumentException(label + "长度需在 " + minChars + "-72 位之间（UTF-8 编码不超过 72 字节）");
        }
        if (rawPassword.getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new IllegalArgumentException(label + " UTF-8 编码不能超过 72 字节（避免 bcrypt 截断）");
        }
    }

    public static String hashPassword(String plain) {
        if (plain == null || plain.isEmpty()) {
            throw new IllegalArgumentException("密码不能为空");
        }
        return BCrypt.hashpw(plain, BCrypt.gensalt(10));
    }

    public static boolean verifyPassword(String plain, String storedHash) {
        if (plain == null || storedHash == null || storedHash.isEmpty()) {
            BCrypt.checkpw("invalid", DUMMY_HASH);
            return false;
        }
        String normalized = storedHash;
        // jBCrypt 0.4 仅原生识别 $2a$，兼容 Go/PHP 生成的 $2b$/$2y$
        if (normalized.startsWith("$2b$") || normalized.startsWith("$2y$")) {
            normalized = "$2a$" + normalized.substring(4);
        }
        try {
            return BCrypt.checkpw(plain, normalized);
        } catch (IllegalArgumentException ex) {
            return false;
        }
    }

    public static String randomToken(int numBytes) {
        byte[] bytes = new byte[Math.max(16, numBytes)];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }

    public static String randomCouponCode(int length) {
        int len = Math.max(6, Math.min(32, length));
        StringBuilder sb = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            sb.append(COUPON_ALPHABET[RANDOM.nextInt(COUPON_ALPHABET.length)]);
        }
        return sb.toString();
    }

    public static boolean isValidMinecraftUsername(String username) {
        return isValidMinecraftUsername(username, "");
    }

    public static boolean isValidMinecraftUsername(String username, String floodgatePrefix) {
        if (username == null) {
            return false;
        }
        String trimmed = username.trim();
        if (USERNAME_PATTERN.matcher(trimmed).matches()) {
            return true;
        }
        if (floodgatePrefix == null || floodgatePrefix.isEmpty()) {
            return false;
        }
        if (!trimmed.startsWith(floodgatePrefix) || trimmed.length() < 3 || trimmed.length() > 32) {
            return false;
        }
        String body = trimmed.substring(floodgatePrefix.length());
        return FLOODGATE_BODY_PATTERN.matcher(body).matches();
    }

    public static String normalizeNameKey(String username) {
        return username == null ? "" : username.trim().toLowerCase(Locale.ROOT);
    }

    public static String offlineUuid(String username) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8)).toString();
    }
}
