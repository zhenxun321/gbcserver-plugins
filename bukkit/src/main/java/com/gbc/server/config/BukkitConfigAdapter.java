package com.gbc.server.config;

import org.bukkit.configuration.file.FileConfiguration;

/**
 * 将 Bukkit FileConfiguration 适配为平台无关的 ConfigStore。
 */
public final class BukkitConfigAdapter implements ConfigStore {
    private final FileConfiguration config;

    public BukkitConfigAdapter(FileConfiguration config) {
        this.config = config;
    }

    public static ConfigStore wrap(FileConfiguration config) {
        return new BukkitConfigAdapter(config);
    }

    @Override
    public String getString(String path) {
        return config.getString(path);
    }

    @Override
    public String getString(String path, String def) {
        return config.getString(path, def);
    }

    @Override
    public boolean getBoolean(String path, boolean def) {
        return config.getBoolean(path, def);
    }

    @Override
    public int getInt(String path, int def) {
        return config.getInt(path, def);
    }

    @Override
    public long getLong(String path, long def) {
        return config.getLong(path, def);
    }

    @Override
    public boolean isSet(String path) {
        return config.isSet(path);
    }

    @Override
    public void set(String path, Object value) {
        config.set(path, value);
    }
}
