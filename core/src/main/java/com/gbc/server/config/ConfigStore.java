package com.gbc.server.config;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 平台无关的键值配置抽象与纯 Java 嵌套 YAML 读写实现（供 Sponge 与单元测试复用，零 Bukkit 依赖）。
 */
public interface ConfigStore {
    String getString(String path);

    String getString(String path, String def);

    boolean getBoolean(String path, boolean def);

    int getInt(String path, int def);

    long getLong(String path, long def);

    boolean isSet(String path);

    void set(String path, Object value);

    /**
     * 基于嵌套 Map 的轻量 YAML 配置文件实现。
     */
    final class YamlFileConfigStore implements ConfigStore {
        private final Map<String, Object> values = new LinkedHashMap<>();

        public static YamlFileConfigStore loadOrCreate(Path file, String defaultResourcePath) throws IOException {
            if (!Files.exists(file)) {
                Path parent = file.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                try (InputStream in = YamlFileConfigStore.class.getResourceAsStream(defaultResourcePath)) {
                    if (in != null) {
                        Files.copy(in, file, StandardCopyOption.REPLACE_EXISTING);
                    } else {
                        Files.write(file, "".getBytes(StandardCharsets.UTF_8));
                    }
                }
            }
            YamlFileConfigStore store = new YamlFileConfigStore();
            store.load(file);
            return store;
        }

        public void load(Path file) throws IOException {
            values.clear();
            if (file == null || !Files.exists(file)) {
                return;
            }
            try (BufferedReader reader = Files.newBufferedReader(file, StandardCharsets.UTF_8)) {
                loadFromReader(reader);
            }
        }

        private void loadFromReader(BufferedReader reader) throws IOException {
            Deque<SectionFrame> stack = new ArrayDeque<>();
            String rawLine;
            while ((rawLine = reader.readLine()) != null) {
                String stripped = stripInlineComment(rawLine);
                String trimmed = stripped.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                int indent = countIndent(rawLine);
                int colon = trimmed.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String key = trimmed.substring(0, colon).trim();
                String valPart = trimmed.substring(colon + 1).trim();
                while (!stack.isEmpty() && stack.peek().indent >= indent) {
                    stack.pop();
                }
                String fullPath = buildPath(stack, key);
                if (valPart.isEmpty()) {
                    stack.push(new SectionFrame(indent, key));
                } else {
                    values.put(fullPath, parseScalar(valPart));
                }
            }
        }

        /**
         * 将内置默认模板中新增但当前磁盘 config.yml 缺失的配置项同步补齐至磁盘文件：
         * - 仅当检测到至少 1 个缺失键时才写盘（幂等，无缺失则不改动原文件）；
         * - 写盘前自动备份旧配置至 config.yml.bak，并以模板注释与顺序渲染，完整保留用户已有值及额外自定义键；
         * - missingOverrides 可用于在老版本升级场景下覆盖特定新增键的默认值（例如 v0.2.0 升级沿用 sqlite）。
         *
         * @return 本次同步补齐的配置键路径列表（无变更时为空列表）
         */
        public List<String> syncMissingDefaults(Path file, String defaultResourcePath,
                                                Map<String, Object> missingOverrides) throws IOException {
            if (file == null || !Files.exists(file) || defaultResourcePath == null) {
                return Collections.emptyList();
            }
            List<String> templateLines = new ArrayList<>();
            YamlFileConfigStore defaults = new YamlFileConfigStore();
            try (InputStream in = YamlFileConfigStore.class.getResourceAsStream(defaultResourcePath)) {
                if (in == null) {
                    return Collections.emptyList();
                }
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        templateLines.add(line);
                    }
                }
            }
            defaults.loadLines(templateLines);

            List<String> addedKeys = new ArrayList<>();
            for (String key : defaults.values.keySet()) {
                if (!this.values.containsKey(key)) {
                    addedKeys.add(key);
                }
            }
            if (addedKeys.isEmpty()) {
                return Collections.emptyList();
            }

            Map<String, Object> merged = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : defaults.values.entrySet()) {
                String key = entry.getKey();
                if (this.values.containsKey(key)) {
                    merged.put(key, this.values.get(key));
                } else if (missingOverrides != null && missingOverrides.containsKey(key)) {
                    merged.put(key, missingOverrides.get(key));
                } else {
                    merged.put(key, entry.getValue());
                }
            }
            Map<String, Object> extras = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : this.values.entrySet()) {
                if (!defaults.values.containsKey(entry.getKey())) {
                    extras.put(entry.getKey(), entry.getValue());
                }
            }

            StringBuilder out = new StringBuilder();
            Deque<SectionFrame> stack = new ArrayDeque<>();
            for (String rawLine : templateLines) {
                String stripped = stripInlineComment(rawLine);
                String trimmed = stripped.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    out.append(rawLine).append('\n');
                    continue;
                }
                int indent = countIndent(rawLine);
                int colon = trimmed.indexOf(':');
                if (colon <= 0) {
                    out.append(rawLine).append('\n');
                    continue;
                }
                String key = trimmed.substring(0, colon).trim();
                String valPart = trimmed.substring(colon + 1).trim();
                while (!stack.isEmpty() && stack.peek().indent >= indent) {
                    stack.pop();
                }
                String fullPath = buildPath(stack, key);
                if (valPart.isEmpty()) {
                    stack.push(new SectionFrame(indent, key));
                    out.append(rawLine).append('\n');
                } else {
                    Object val = merged.get(fullPath);
                    for (int i = 0; i < indent; i++) {
                        out.append(' ');
                    }
                    out.append(key).append(": ").append(formatScalar(val)).append('\n');
                }
            }
            if (!extras.isEmpty()) {
                out.append("\n# 保留的自定义/旧版配置项\n");
                Map<String, Object> extraRoot = new LinkedHashMap<>();
                for (Map.Entry<String, Object> entry : extras.entrySet()) {
                    insertNested(extraRoot, entry.getKey().split("\\."), 0, entry.getValue());
                }
                writeMap(out, extraRoot, 0);
            }

            Path bak = file.resolveSibling(file.getFileName().toString() + ".bak");
            Files.copy(file, bak, StandardCopyOption.REPLACE_EXISTING);

            Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
            Files.write(tmp, out.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);

            this.values.clear();
            this.values.putAll(merged);
            this.values.putAll(extras);
            return addedKeys;
        }

        private void loadLines(List<String> lines) {
            values.clear();
            Deque<SectionFrame> stack = new ArrayDeque<>();
            for (String rawLine : lines) {
                String stripped = stripInlineComment(rawLine);
                String trimmed = stripped.trim();
                if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                    continue;
                }
                int indent = countIndent(rawLine);
                int colon = trimmed.indexOf(':');
                if (colon <= 0) {
                    continue;
                }
                String key = trimmed.substring(0, colon).trim();
                String valPart = trimmed.substring(colon + 1).trim();
                while (!stack.isEmpty() && stack.peek().indent >= indent) {
                    stack.pop();
                }
                String fullPath = buildPath(stack, key);
                if (valPart.isEmpty()) {
                    stack.push(new SectionFrame(indent, key));
                } else {
                    values.put(fullPath, parseScalar(valPart));
                }
            }
        }

        private static String formatScalar(Object val) {
            if (val instanceof Boolean || val instanceof Number) {
                return String.valueOf(val);
            }
            String s = val == null ? "" : String.valueOf(val);
            s = s.replace("\\", "\\\\").replace("\"", "\\\"");
            return "\"" + s + "\"";
        }

        public void save(Path file) throws IOException {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Map<String, Object> root = new LinkedHashMap<>();
            for (Map.Entry<String, Object> entry : values.entrySet()) {
                insertNested(root, entry.getKey().split("\\."), 0, entry.getValue());
            }
            StringBuilder sb = new StringBuilder();
            sb.append("# GBCServerPlugin configuration\n");
            writeMap(sb, root, 0);
            Path tmp = file.resolveSibling(file.getFileName().toString() + ".tmp");
            Files.write(tmp, sb.toString().getBytes(StandardCharsets.UTF_8));
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }

        @Override
        public String getString(String path) {
            Object v = values.get(path);
            return v == null ? null : String.valueOf(v);
        }

        @Override
        public String getString(String path, String def) {
            Object v = values.get(path);
            return v == null ? def : String.valueOf(v);
        }

        @Override
        public boolean getBoolean(String path, boolean def) {
            Object v = values.get(path);
            if (v instanceof Boolean) {
                return (Boolean) v;
            }
            if (v == null) {
                return def;
            }
            String s = String.valueOf(v).trim().toLowerCase();
            if ("true".equals(s) || "yes".equals(s) || "on".equals(s)) {
                return true;
            }
            if ("false".equals(s) || "no".equals(s) || "off".equals(s)) {
                return false;
            }
            return def;
        }

        @Override
        public int getInt(String path, int def) {
            Object v = values.get(path);
            if (v instanceof Number) {
                return ((Number) v).intValue();
            }
            if (v == null) {
                return def;
            }
            try {
                return Integer.parseInt(String.valueOf(v).trim());
            } catch (NumberFormatException ignored) {
                return def;
            }
        }

        @Override
        public long getLong(String path, long def) {
            Object v = values.get(path);
            if (v instanceof Number) {
                return ((Number) v).longValue();
            }
            if (v == null) {
                return def;
            }
            try {
                return Long.parseLong(String.valueOf(v).trim());
            } catch (NumberFormatException ignored) {
                return def;
            }
        }

        @Override
        public boolean isSet(String path) {
            return values.containsKey(path);
        }

        @Override
        public void set(String path, Object value) {
            if (value == null) {
                values.remove(path);
            } else {
                values.put(path, value);
            }
        }

        private static final class SectionFrame {
            final int indent;
            final String key;

            SectionFrame(int indent, String key) {
                this.indent = indent;
                this.key = key;
            }
        }

        private static int countIndent(String line) {
            int i = 0;
            while (i < line.length() && line.charAt(i) == ' ') {
                i++;
            }
            return i;
        }

        private static String buildPath(Deque<SectionFrame> stack, String key) {
            if (stack.isEmpty()) {
                return key;
            }
            StringBuilder sb = new StringBuilder();
            SectionFrame[] arr = stack.toArray(new SectionFrame[0]);
            for (int i = arr.length - 1; i >= 0; i--) {
                sb.append(arr[i].key).append('.');
            }
            sb.append(key);
            return sb.toString();
        }

        private static String stripInlineComment(String line) {
            boolean inSingle = false;
            boolean inDouble = false;
            for (int i = 0; i < line.length(); i++) {
                char c = line.charAt(i);
                if (c == '\'' && !inDouble) {
                    inSingle = !inSingle;
                } else if (c == '"' && !inSingle && (i == 0 || line.charAt(i - 1) != '\\')) {
                    inDouble = !inDouble;
                } else if (c == '#' && !inSingle && !inDouble) {
                    if (i == 0 || Character.isWhitespace(line.charAt(i - 1))) {
                        return line.substring(0, i);
                    }
                }
            }
            return line;
        }

        private static Object parseScalar(String raw) {
            if ((raw.startsWith("\"") && raw.endsWith("\"") && raw.length() >= 2)
                    || (raw.startsWith("'") && raw.endsWith("'") && raw.length() >= 2)) {
                return raw.substring(1, raw.length() - 1)
                        .replace("\\\"", "\"")
                        .replace("\\\\", "\\");
            }
            if ("true".equalsIgnoreCase(raw)) {
                return Boolean.TRUE;
            }
            if ("false".equalsIgnoreCase(raw)) {
                return Boolean.FALSE;
            }
            try {
                return Long.parseLong(raw);
            } catch (NumberFormatException ignored) {
                return raw;
            }
        }

        @SuppressWarnings("unchecked")
        private static void insertNested(Map<String, Object> map, String[] parts, int idx, Object value) {
            if (idx == parts.length - 1) {
                map.put(parts[idx], value);
                return;
            }
            Object existing = map.get(parts[idx]);
            Map<String, Object> child;
            if (existing instanceof Map) {
                child = (Map<String, Object>) existing;
            } else {
                child = new LinkedHashMap<>();
                map.put(parts[idx], child);
            }
            insertNested(child, parts, idx + 1, value);
        }

        @SuppressWarnings("unchecked")
        private static void writeMap(StringBuilder sb, Map<String, Object> map, int level) {
            StringBuilder indent = new StringBuilder();
            for (int i = 0; i < level; i++) {
                indent.append("  ");
            }
            for (Map.Entry<String, Object> entry : map.entrySet()) {
                Object val = entry.getValue();
                if (val instanceof Map) {
                    sb.append(indent).append(entry.getKey()).append(":\n");
                    writeMap(sb, (Map<String, Object>) val, level + 1);
                } else if (val instanceof Boolean || val instanceof Number) {
                    sb.append(indent).append(entry.getKey()).append(": ").append(val).append('\n');
                } else {
                    String s = String.valueOf(val).replace("\\", "\\\\").replace("\"", "\\\"");
                    sb.append(indent).append(entry.getKey()).append(": \"").append(s).append("\"\n");
                }
            }
        }
    }
}
