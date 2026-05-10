package fr.lechatotapas.modded_community_sync.db;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import fr.lechatotapas.modded_community_sync.config.SyncConfig;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

public class DatabaseManager {

    private static final Logger LOGGER = LogManager.getLogger();
    private static DatabaseManager instance;

    private HikariDataSource dataSource;

    private DatabaseManager() {
    }

    public static DatabaseManager getInstance() {
        if (instance == null) {
            instance = new DatabaseManager();
        }
        return instance;
    }

    public void init() {
        // --- LOG PATCH: Hide Forge's false-positive NPE when PostgreSQL spawns its background thread ---
        try {
            org.apache.logging.log4j.core.LoggerContext ctx = (org.apache.logging.log4j.core.LoggerContext) LogManager.getContext(false);
            org.apache.logging.log4j.core.config.Configuration logConfig = ctx.getConfiguration();
            logConfig.addFilter(new org.apache.logging.log4j.core.filter.AbstractFilter() {
                @Override
                public Result filter(org.apache.logging.log4j.core.LogEvent event) {
                    if (event.getThrown() != null && event.getThrown() instanceof NullPointerException) {
                        StackTraceElement[] stack = event.getThrown().getStackTrace();
                        if (stack.length > 0 && stack[0].getClassName().contains("EventSubclassTransformer")) {
                            return Result.DENY;
                        }
                    }
                    return Result.NEUTRAL;
                }
            });
            ctx.updateLoggers();
        } catch (Throwable ignored) {}
        // ------------------------------------------------------------------------------------------------

        SyncConfig config = SyncConfig.getInstance();

        HikariConfig hkConfig = new HikariConfig();
        hkConfig.setJdbcUrl("jdbc:postgresql://" + config.getDbHost() + ":" + config.getDbPort() + "/" + config.getDbName());
        hkConfig.setUsername(config.getDbUser());
        hkConfig.setPassword(config.getDbPassword());
        hkConfig.setMaximumPoolSize(config.getDbPoolSize());
        
        // Forcer le driver PostgreSQL relocalisé par ShadowJar
        hkConfig.setDriverClassName("fr.lechatotapas.modded_community_sync.shadow.postgresql.Driver");

        // Recommended settings for PostgreSQL / HikariCP
        hkConfig.addDataSourceProperty("cachePrepStmts", "true");
        hkConfig.addDataSourceProperty("prepStmtCacheSize", "250");
        hkConfig.addDataSourceProperty("prepStmtCacheSqlLimit", "2048");

        try {
            LOGGER.info("[ModdedCommunitySync] Connecting to PostgreSQL at {}:{}...", config.getDbHost(), config.getDbPort());
            this.dataSource = new HikariDataSource(hkConfig);
            createTables();
            LOGGER.info("[ModdedCommunitySync] PostgreSQL connection established successfully.");
        } catch (Exception e) {
            LOGGER.error("[ModdedCommunitySync] Failed to connect to PostgreSQL: {}", e.getMessage(), e);
        }
    }

    private void createTables() {
        String sql = "CREATE TABLE IF NOT EXISTS player_data (" +
                "uuid VARCHAR(36) PRIMARY KEY, " +
                "nbt_data BYTEA, " +
                "last_updated TIMESTAMP DEFAULT CURRENT_TIMESTAMP" +
                ");";

        try (Connection conn = dataSource.getConnection();
             Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
        } catch (SQLException e) {
            LOGGER.error("[ModdedCommunitySync] Failed to create tables: {}", e.getMessage(), e);
        }
    }

    public void shutdown() {
        if (dataSource != null && !dataSource.isClosed()) {
            dataSource.close();
            LOGGER.info("[ModdedCommunitySync] PostgreSQL connection pool closed.");
        }
    }

    public void savePlayerData(UUID uuid, byte[] data) {
        if (dataSource == null) return;

        String sql = "INSERT INTO player_data (uuid, nbt_data, last_updated) " +
                "VALUES (?, ?, CURRENT_TIMESTAMP) " +
                "ON CONFLICT (uuid) DO UPDATE SET nbt_data = EXCLUDED.nbt_data, last_updated = CURRENT_TIMESTAMP;";

        try (Connection conn = dataSource.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, uuid.toString());
            pstmt.setBytes(2, data);
            pstmt.executeUpdate();

        } catch (SQLException e) {
            LOGGER.error("[ModdedCommunitySync] Failed to save DB player data for {}: {}", uuid, e.getMessage(), e);
        }
    }

    public byte[] loadPlayerData(UUID uuid) {
        if (dataSource == null) return null;

        String sql = "SELECT nbt_data FROM player_data WHERE uuid = ?;";

        try (Connection conn = dataSource.getConnection();
             PreparedStatement pstmt = conn.prepareStatement(sql)) {

            pstmt.setString(1, uuid.toString());
            try (ResultSet rs = pstmt.executeQuery()) {
                if (rs.next()) {
                    return rs.getBytes("nbt_data");
                }
            }
        } catch (SQLException e) {
            LOGGER.error("[ModdedCommunitySync] Failed to load DB player data for {}: {}", uuid, e.getMessage(), e);
        }
        return null;
    }
}
