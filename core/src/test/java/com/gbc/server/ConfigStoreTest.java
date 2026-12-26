package com.gbc.server;

import com.gbc.server.config.ConfigStore;
import com.gbc.server.config.PluginSettings;
import org.json.JSONObject;
import org.junit.Test;

import java.nio.file.Files;
import java.nio.file.Path;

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
        assertEquals(8080, defaults.webPort);

        JSONObject patch = new JSONObject();
        patch.put("serverName", "Sponge Test Server");
        patch.put("shopEnabled", true);
        patch.put("signBasePoints", 25);
        PluginSettings updated = PluginSettings.applyWebPatch(store, patch);
        store.save(cfgFile);

        assertEquals("Sponge Test Server", updated.serverName);
        assertTrue(updated.shopEnabled);
        assertEquals(25, updated.signBasePoints);

        ConfigStore.YamlFileConfigStore reloaded = new ConfigStore.YamlFileConfigStore();
        reloaded.load(cfgFile);
        PluginSettings afterReload = PluginSettings.fromConfig(reloaded);
        assertEquals("Sponge Test Server", afterReload.serverName);
        assertTrue(afterReload.shopEnabled);
        assertEquals(25, afterReload.signBasePoints);
        assertEquals(8080, afterReload.webPort);
    }
}
