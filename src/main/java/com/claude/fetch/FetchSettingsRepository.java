package com.claude.fetch;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/** 插件专属设置表。 */
public final class FetchSettingsRepository {

    private static final String TABLE = "fetch_settings";
    private final DataSource dataSource;

    public FetchSettingsRepository(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    public void ensureSchema() throws SQLException {
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     CREATE TABLE IF NOT EXISTS fetch_settings (
                       setting_key VARCHAR(191) NOT NULL PRIMARY KEY,
                       setting_value MEDIUMTEXT NOT NULL,
                       updated_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
                     ) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci
                     """)) {
            statement.execute();
        }
        Map<String, String> defaults = FetchConfig.defaults();
        Map<String, String> existing = loadAll();
        for (Map.Entry<String, String> entry : defaults.entrySet()) {
            if (!existing.containsKey(entry.getKey())) {
                save(entry.getKey(), entry.getValue());
            }
        }
    }

    public Map<String, String> loadAll() throws SQLException {
        Map<String, String> values = new LinkedHashMap<>();
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT setting_key, setting_value FROM " + TABLE);
             ResultSet resultSet = statement.executeQuery()) {
            while (resultSet.next()) {
                values.put(resultSet.getString(1), resultSet.getString(2));
            }
        }
        return values;
    }

    public void saveAll(Map<String, String> updates) throws SQLException {
        if (updates == null || updates.isEmpty()) {
            return;
        }
        try (Connection connection = dataSource.getConnection();
             PreparedStatement statement = connection.prepareStatement("""
                     INSERT INTO fetch_settings (setting_key, setting_value)
                     VALUES (?, ?)
                     ON DUPLICATE KEY UPDATE setting_value = VALUES(setting_value)
                     """)) {
            for (Map.Entry<String, String> entry : updates.entrySet()) {
                statement.setString(1, entry.getKey());
                statement.setString(2, entry.getValue() == null ? "" : entry.getValue());
                statement.addBatch();
            }
            statement.executeBatch();
        }
    }

    private void save(String key, String value) throws SQLException {
        saveAll(Map.of(key, value == null ? "" : value));
    }
}
