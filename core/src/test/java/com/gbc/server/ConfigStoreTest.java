package com.gbc.server;

import com.gbc.server.config.ConfigStore;
import com.gbc.server.config.PluginSettings;
import com.gbc.server.storage.StorageFactory;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.*;

public class ConfigStoreTest {
    @Test
    public void testYamlConfigStoreLoadSaveAndPatch() throws Exception {
        Path tmpDir = Files.createTempDirectory("gbc-server-core-test");
        Path cfgFile = tmpDir.resolve("config.yml");

        ConfigStore.YamlFileConfigStore store =
                ConfigStore.YamlFileConfigStore.loadOrCreate(cfgFile, "/default-config.yml");
        PluginSettings defaults = PluginSettings.fromConfig(store);
        assertEquals(PluginSettings.WhitelistMode.WEB_AUTH, defaults.whitelistMode);
        assertTrue(defaults.webEnabled);
        assertFalse(defaults.shopEnabled);
        assertTrue(defaults.webRequireActivation);
        assertEquals(8080, defaults.webPort);

        JSONObject patch = new JSONObject();
        patch.put("serverName", "Sponge Test Server");
        patch.put("shopEnabled", true);
        patch.put("signBasePoints", 25);
        patch.put("requireActivation", false);
        PluginSettings updated = PluginSettings.applyWebPatch(store, patch);
        store.save(cfgFile);

        assertEquals("Sponge Test Server", updated.serverName);
        assertTrue(updated.shopEnabled);
        assertEquals(25, updated.signBasePoints);
        assertFalse(updated.webRequireActivation);

        ConfigStore.YamlFileConfigStore reloaded = new ConfigStore.YamlFileConfigStore();
        reloaded.load(cfgFile);
        PluginSettings afterReload = PluginSettings.fromConfig(reloaded);
        assertEquals("Sponge Test Server", afterReload.serverName);
        assertTrue(afterReload.shopEnabled);
        assertEquals(25, afterReload.signBasePoints);
        assertFalse(afterReload.webRequireActivation);
        assertEquals(8080, afterReload.webPort);
    }

    @Test
    public void testSyncMissingDefaultsUpgradesLegacyV020ConfigPreservingSqlite() throws Exception {
        Path tmpDir = Files.createTempDirectory("gbc-server-config-sync-sqlite");
        Path cfgFile = tmpDir.resolve("config.yml");
        String legacyYaml = ""
                + "server-name: \"My Old SMP\"\n"
                + "database:\n"
                + "  filename: \"gbcserver.db\"\n"
                + "whitelist:\n"
                + "  mode: \"static\"\n"
                + "signin:\n"
                + "  enabled: true\n"
                + "web:\n"
                + "  port: 9090\n"
                + "custom:\n"
                + "  note: \"keep-me\"\n";
        Files.write(cfgFile, legacyYaml.getBytes(StandardCharsets.UTF_8));
        Files.write(tmpDir.resolve("gbcserver.db"), "legacy-sqlite-bytes".getBytes(StandardCharsets.UTF_8));

        ConfigStore.YamlFileConfigStore store = new ConfigStore.YamlFileConfigStore();
        store.load(cfgFile);
        PluginSettings initial = PluginSettings.fromConfig(store);
        assertFalse(initial.databaseTypeExplicit);

        Map<String, Object> overrides = StorageFactory.buildConfigSyncOverrides(tmpDir.toFile(), initial);
        assertEquals("sqlite", overrides.get("database.type"));

        List<String> synced = store.syncMissingDefaults(cfgFile, "/default-config.yml", overrides);
        assertTrue(synced.contains("database.type"));
        assertTrue(synced.contains("database.json-dir"));
        assertTrue(synced.contains("database.sqlite.driver-dir"));
        assertTrue(synced.contains("database.sqlite.auto-download"));
        assertTrue(synced.contains("database.sqlite.driver-url"));
        assertTrue(Files.exists(tmpDir.resolve("config.yml.bak")));

        ConfigStore.YamlFileConfigStore reloaded = new ConfigStore.YamlFileConfigStore();
        reloaded.load(cfgFile);
        PluginSettings after = PluginSettings.fromConfig(reloaded);
        assertEquals("My Old SMP", after.serverName);
        assertEquals(PluginSettings.DatabaseType.SQLITE, after.databaseType);
        assertTrue(after.databaseTypeExplicit);
        assertEquals("data", after.databaseJsonDir);
        assertEquals("libs", after.sqliteDriverDir);
        assertFalse(after.sqliteAutoDownload);
        assertEquals(PluginSettings.WhitelistMode.STATIC, after.whitelistMode);
        assertTrue(after.signInEnabled);
        assertEquals(9090, after.webPort);
        assertEquals("keep-me", reloaded.getString("custom.note"));

        String content = new String(Files.readAllBytes(cfgFile), StandardCharsets.UTF_8);
        assertTrue(content.contains("# 数据库配置"));

        // 幂等性校验：再次同步应无新增项
        List<String> secondPass = reloaded.syncMissingDefaults(cfgFile, "/default-config.yml", overrides);
        assertTrue(secondPass.isEmpty());
    }

    @Test
    public void testSyncMissingDefaultsWithoutLegacyDbDefaultsToJson() throws Exception {
        Path tmpDir = Files.createTempDirectory("gbc-server-config-sync-json");
        Path cfgFile = tmpDir.resolve("config.yml");
        String legacyYaml = "server-name: \"Fresh Upgrade\"\ndatabase:\n  filename: \"gbcserver.db\"\n";
        Files.write(cfgFile, legacyYaml.getBytes(StandardCharsets.UTF_8));

        ConfigStore.YamlFileConfigStore store = new ConfigStore.YamlFileConfigStore();
        store.load(cfgFile);
        PluginSettings initial = PluginSettings.fromConfig(store);
        Map<String, Object> overrides = StorageFactory.buildConfigSyncOverrides(tmpDir.toFile(), initial);
        assertTrue(overrides.isEmpty());

        List<String> synced = store.syncMissingDefaults(cfgFile, "/default-config.yml", overrides);
        assertTrue(synced.contains("database.type"));

        ConfigStore.YamlFileConfigStore reloaded = new ConfigStore.YamlFileConfigStore();
        reloaded.load(cfgFile);
        PluginSettings after = PluginSettings.fromConfig(reloaded);
        assertEquals("Fresh Upgrade", after.serverName);
        assertEquals(PluginSettings.DatabaseType.JSON, after.databaseType);
        assertTrue(after.databaseTypeExplicit);
        assertTrue(synced.contains("announcement.enabled"));
        assertTrue(synced.contains("announcement.level"));
        assertFalse(after.announcementEnabled);
        assertEquals("info", after.announcementLevel);
    }

    @Test
    public void testAnnouncementWebPatchAndPublicConfig() throws Exception {
        Path tmpDir = Files.createTempDirectory("gbc-server-announcement-test");
        Path cfgFile = tmpDir.resolve("config.yml");
        ConfigStore.YamlFileConfigStore store =
                ConfigStore.YamlFileConfigStore.loadOrCreate(cfgFile, "/default-config.yml");

        JSONObject patch = new JSONObject();
        patch.put("announcementEnabled", true);
        patch.put("announcementLevel", "WARNING");
        patch.put("announcementTitle", "维护公告");
        patch.put("announcementContent", "今晚 23:00 维护 10 分钟");
        PluginSettings updated = PluginSettings.applyWebPatch(store, patch);
        store.save(cfgFile);

        assertTrue(updated.announcementEnabled);
        assertEquals("warning", updated.announcementLevel);
        assertEquals("维护公告", updated.announcementTitle);
        assertEquals("今晚 23:00 维护 10 分钟", updated.announcementContent);

        JSONObject pub = updated.toPublicConfigJson();
        assertTrue(pub.has("announcement"));
        assertTrue(pub.getJSONObject("announcement").getBoolean("enabled"));
        assertEquals("warning", pub.getJSONObject("announcement").getString("level"));
        assertEquals("维护公告", pub.getJSONObject("announcement").getString("title"));
    }
}
