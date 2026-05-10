package fr.lechatotapas.modded_community_sync.config;

import net.minecraftforge.fml.loading.FMLPaths;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/**
 * Centralized configuration for the Modded Community Sync mod.
 *
 * <p>On first launch, a default config file is generated at:
 * {@code config/modded_community_sync.properties}</p>
 *
 * <p>All values have safe defaults so the mod can start even when
 * the config file is missing or partially filled.</p>
 */
public final class SyncConfig {

    private static final Logger LOGGER = LogManager.getLogger();
    private static final String CONFIG_FILENAME = "modded_community_sync.properties";

    // -------------------------------------------------------------------------
    // Singleton
    // -------------------------------------------------------------------------

    private static SyncConfig instance;

    private SyncConfig() {}

    /**
     * Returns the singleton instance, loading configuration on first call.
     */
    public static SyncConfig getInstance() {
        if (instance == null) {
            instance = new SyncConfig();
            instance.load();
        }
        return instance;
    }

    // -------------------------------------------------------------------------
    // Fields — Redis
    // -------------------------------------------------------------------------

    private String redisHost           = "127.0.0.1";
    private int    redisPort           = 6379;
    private String redisPassword       = "";
    private int    redisDatabase       = 0;
    /** Timeout for individual Redis commands (ms). */
    private int    redisTimeoutMs      = 3000;
    /** TTL for cached player data in Redis (seconds). */
    private int    redisCacheTtlSec    = 300;

    // -------------------------------------------------------------------------
    // Fields — Lock & sync
    // -------------------------------------------------------------------------

    /**
     * TTL of a distributed player lock (seconds).
     * Acts as a safety net: if the server that acquired the lock crashes,
     * the lock is automatically released after this delay.
     */
    private int lockTtlSec         = 45;
    /**
     * Maximum time Server B will wait for a lock to be released before
     * kicking the connecting player (ms).
     */
    private int syncTimeoutMs      = 30_000;
    /** Polling interval when waiting for a lock to be released (ms). */
    private int lockPollIntervalMs = 500;

    // -------------------------------------------------------------------------
    // Fields — Server identity
    // -------------------------------------------------------------------------

    /**
     * Unique identifier of this server instance.
     * Must be distinct across all servers sharing the same Redis instance.
     * Example values: "survival-1", "creative-2", "lobby".
     */
    private String serverId = "server-default";

    // -------------------------------------------------------------------------
    // Fields — PostgreSQL (used in a later step)
    // -------------------------------------------------------------------------

    private String dbHost     = "127.0.0.1";
    private int    dbPort     = 5432;
    private String dbName     = "modded_sync";
    private String dbUser     = "mc";
    private String dbPassword = "";
    private int    dbPoolSize = 10;

    // -------------------------------------------------------------------------
    // Load / save
    // -------------------------------------------------------------------------

    private void load() {
        Path configDir  = FMLPaths.CONFIGDIR.get();
        Path configFile = configDir.resolve(CONFIG_FILENAME);

        if (!Files.exists(configFile)) {
            saveDefaults(configDir, configFile);
            LOGGER.info("[ModdedCommunitySync] Default config created at: {}", configFile);
            return;
        }

        Properties props = new Properties();
        try (InputStream is = Files.newInputStream(configFile)) {
            props.load(is);
        } catch (IOException ex) {
            LOGGER.error("[ModdedCommunitySync] Could not read config, using defaults: {}", ex.getMessage());
            return;
        }

        // Redis
        redisHost        = str(props, "redis.host",             redisHost);
        redisPort        = num(props, "redis.port",             redisPort);
        redisPassword    = str(props, "redis.password",         redisPassword);
        redisDatabase    = num(props, "redis.database",         redisDatabase);
        redisTimeoutMs   = num(props, "redis.timeout_ms",       redisTimeoutMs);
        redisCacheTtlSec = num(props, "redis.cache_ttl_sec",   redisCacheTtlSec);

        // Lock / sync
        lockTtlSec         = num(props, "lock.ttl_sec",            lockTtlSec);
        syncTimeoutMs      = num(props, "sync.timeout_ms",         syncTimeoutMs);
        lockPollIntervalMs = num(props, "lock.poll_interval_ms",   lockPollIntervalMs);

        // Server identity
        serverId = str(props, "server.id", serverId);

        // PostgreSQL
        dbHost     = str(props, "db.host",      dbHost);
        dbPort     = num(props, "db.port",       dbPort);
        dbName     = str(props, "db.name",       dbName);
        dbUser     = str(props, "db.user",       dbUser);
        dbPassword = str(props, "db.password",   dbPassword);
        dbPoolSize = num(props, "db.pool_size",  dbPoolSize);

        LOGGER.info("[ModdedCommunitySync] Config loaded — server.id={}", serverId);
    }

    private void saveDefaults(Path configDir, Path configFile) {
        try {
            Files.createDirectories(configDir);
        } catch (IOException ex) {
            LOGGER.error("[ModdedCommunitySync] Cannot create config dir: {}", ex.getMessage());
            return;
        }

        Properties props = new Properties();

        // Redis
        props.setProperty("redis.host",           "127.0.0.1");
        props.setProperty("redis.port",           "6379");
        props.setProperty("redis.password",       "");
        props.setProperty("redis.database",       "0");
        props.setProperty("redis.timeout_ms",     "3000");
        props.setProperty("redis.cache_ttl_sec",  "300");

        // Lock / sync
        props.setProperty("lock.ttl_sec",           "45");
        props.setProperty("sync.timeout_ms",         "30000");
        props.setProperty("lock.poll_interval_ms",   "500");

        // Server identity
        props.setProperty("server.id", "server-default");

        // PostgreSQL
        props.setProperty("db.host",      "127.0.0.1");
        props.setProperty("db.port",      "5432");
        props.setProperty("db.name",      "modded_sync");
        props.setProperty("db.user",      "mc");
        props.setProperty("db.password",  "");
        props.setProperty("db.pool_size", "10");

        try (OutputStream os = Files.newOutputStream(configFile)) {
            props.store(os,
                "Modded Community Sync — configuration\n" +
                "# server.id must be unique across all servers sharing the same Redis instance.");
        } catch (IOException ex) {
            LOGGER.error("[ModdedCommunitySync] Cannot write default config: {}", ex.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    private static String str(Properties p, String key, String def) {
        String v = p.getProperty(key);
        return (v != null && !v.isEmpty()) ? v.trim() : def;
    }

    private static int num(Properties p, String key, int def) {
        try {
            String v = p.getProperty(key);
            return (v != null && !v.isEmpty()) ? Integer.parseInt(v.trim()) : def;
        } catch (NumberFormatException ex) {
            LOGGER.warn("[ModdedCommunitySync] Invalid int for key '{}', using default {}", key, def);
            return def;
        }
    }

    // -------------------------------------------------------------------------
    // Getters
    // -------------------------------------------------------------------------

    public String getRedisHost()           { return redisHost; }
    public int    getRedisPort()           { return redisPort; }
    public String getRedisPassword()       { return redisPassword; }
    public int    getRedisDatabase()       { return redisDatabase; }
    public int    getRedisTimeoutMs()      { return redisTimeoutMs; }
    public int    getRedisCacheTtlSec()    { return redisCacheTtlSec; }
    public int    getLockTtlSec()          { return lockTtlSec; }
    public int    getSyncTimeoutMs()       { return syncTimeoutMs; }
    public int    getLockPollIntervalMs()  { return lockPollIntervalMs; }
    public String getServerId()            { return serverId; }
    public String getDbHost()              { return dbHost; }
    public int    getDbPort()              { return dbPort; }
    public String getDbName()              { return dbName; }
    public String getDbUser()              { return dbUser; }
    public String getDbPassword()          { return dbPassword; }
    public int    getDbPoolSize()          { return dbPoolSize; }
}

