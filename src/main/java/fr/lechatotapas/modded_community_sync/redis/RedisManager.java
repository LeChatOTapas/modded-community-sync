package fr.lechatotapas.modded_community_sync.redis;

import fr.lechatotapas.modded_community_sync.config.SyncConfig;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import redis.clients.jedis.ConnectionPoolConfig;
import redis.clients.jedis.DefaultJedisClientConfig;
import redis.clients.jedis.HostAndPort;
import redis.clients.jedis.JedisClientConfig;
import redis.clients.jedis.JedisPooled;
import redis.clients.jedis.exceptions.JedisException;

import java.time.Duration;

/**
 * Manages the Jedis connection pool used by the entire mod.
 *
 * <h3>Jedis 7.x API</h3>
 * <p>This implementation uses {@link JedisPooled} (the recommended Jedis 7 API)
 * instead of the deprecated {@code JedisPool}/{@code JedisPoolConfig} pair.
 * {@link JedisPooled} is thread-safe and manages connections internally —
 * callers do not need try-with-resources to borrow/return individual connections.</p>
 *
 * <h3>Usage pattern</h3>
 * <pre>{@code
 *   if (RedisManager.getInstance().isAvailable()) {
 *       JedisPooled jedis = RedisManager.getInstance().getJedis();
 *       jedis.set("key", "value");
 *   }
 * }</pre>
 *
 * <p>All code paths must call {@link #isAvailable()} before using the client —
 * Redis is treated as an optional L1 cache and the sync system degrades
 * gracefully when Redis is unreachable.</p>
 */
public final class RedisManager {

    private static final Logger LOGGER = LogManager.getLogger();

    // -------------------------------------------------------------------------
    // Singleton
    // -------------------------------------------------------------------------

    private static final RedisManager INSTANCE = new RedisManager();

    private RedisManager() {}

    public static RedisManager getInstance() {
        return INSTANCE;
    }

    // -------------------------------------------------------------------------
    // State
    // -------------------------------------------------------------------------

    private JedisPooled jedisPooled;
    private volatile boolean available = false;

    // -------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------

    /**
     * Initialises the {@link JedisPooled} client using the provided configuration.
     *
     * <p>A {@code PING} is issued immediately to verify connectivity.
     * If the ping fails the manager remains in "unavailable" state and
     * the rest of the mod continues to function without caching.</p>
     *
     * @param config mod configuration (never {@code null})
     */
    public void initialize(SyncConfig config) {
        ConnectionPoolConfig poolConfig = buildPoolConfig();

        boolean hasPassword = config.getRedisPassword() != null
                && !config.getRedisPassword().isEmpty();

        JedisClientConfig clientConfig = hasPassword
                ? DefaultJedisClientConfig.builder()
                        .password(config.getRedisPassword())
                        .database(config.getRedisDatabase())
                        .socketTimeoutMillis(config.getRedisTimeoutMs())
                        .connectionTimeoutMillis(config.getRedisTimeoutMs())
                        .build()
                : DefaultJedisClientConfig.builder()
                        .database(config.getRedisDatabase())
                        .socketTimeoutMillis(config.getRedisTimeoutMs())
                        .connectionTimeoutMillis(config.getRedisTimeoutMs())
                        .build();

        HostAndPort endpoint = new HostAndPort(config.getRedisHost(), config.getRedisPort());

        try {
            jedisPooled = new JedisPooled(endpoint, clientConfig, poolConfig);

            // Verify the connection is live before declaring success.
            String pong = jedisPooled.ping();
            if (!"PONG".equalsIgnoreCase(pong)) {
                throw new JedisException("Unexpected PING response: " + pong);
            }

            available = true;
            LOGGER.info("[ModdedCommunitySync] Redis connected → {}:{} (db {})",
                    config.getRedisHost(), config.getRedisPort(), config.getRedisDatabase());

        } catch (JedisException ex) {
            available = false;
            LOGGER.error("[ModdedCommunitySync] Redis connection failed — sync will run without cache: {}",
                    ex.getMessage());
        }
    }

    /**
     * Closes the {@link JedisPooled} client and its underlying connection pool.
     * Should be called from the server-stopping lifecycle event.
     */
    public void shutdown() {
        available = false;
        if (jedisPooled != null) {
            try {
                jedisPooled.close();
                LOGGER.info("[ModdedCommunitySync] Redis client closed.");
            } catch (Exception ex) {
                LOGGER.warn("[ModdedCommunitySync] Error while closing Redis client: {}", ex.getMessage());
            }
        }
    }

    // -------------------------------------------------------------------------
    // Client access
    // -------------------------------------------------------------------------

    /**
     * Returns the shared {@link JedisPooled} client.
     *
     * <p>{@link JedisPooled} is thread-safe. Callers do <strong>not</strong>
     * need try-with-resources — the client manages connection borrowing and
     * returning internally for every command.</p>
     *
     * @return the live Redis client
     * @throws JedisException if Redis is unavailable
     */
    public JedisPooled getJedis() {
        if (!available || jedisPooled == null) {
            throw new JedisException("Redis client is not available");
        }
        return jedisPooled;
    }

    /**
     * @return {@code true} if Redis is reachable and the client is initialised
     */
    public boolean isAvailable() {
        return available && jedisPooled != null;
    }

    // -------------------------------------------------------------------------
    // Pool configuration
    // -------------------------------------------------------------------------

    /**
     * Builds a {@link ConnectionPoolConfig} tuned for low-latency,
     * high-throughput server workloads.
     */
    private ConnectionPoolConfig buildPoolConfig() {
        ConnectionPoolConfig cfg = new ConnectionPoolConfig();

        // Maximum connections in the pool (idle + active).
        cfg.setMaxTotal(16);
        // Maximum idle connections kept warm.
        cfg.setMaxIdle(8);
        // Minimum idle connections always maintained.
        cfg.setMinIdle(2);

        // Validate connections on borrow to avoid using a stale one.
        cfg.setTestOnBorrow(true);
        cfg.setTestOnReturn(false);
        cfg.setTestWhileIdle(true);

        // Evict idle connections sitting for more than 60 seconds.
        cfg.setMinEvictableIdleDuration(Duration.ofSeconds(60));
        // Run the eviction thread every 30 seconds.
        cfg.setTimeBetweenEvictionRuns(Duration.ofSeconds(30));

        // Block callers when the pool is exhausted rather than throwing immediately.
        cfg.setBlockWhenExhausted(true);

        return cfg;
    }
}
