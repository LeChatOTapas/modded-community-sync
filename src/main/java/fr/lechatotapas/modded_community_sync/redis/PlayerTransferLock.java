package fr.lechatotapas.modded_community_sync.redis;

import fr.lechatotapas.modded_community_sync.config.SyncConfig;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import redis.clients.jedis.JedisPooled;
import redis.clients.jedis.exceptions.JedisException;
import redis.clients.jedis.params.SetParams;

import java.util.UUID;

/**
 * Manages distributed player-transfer locks stored in Redis.
 *
 * <h3>Anti-duplication guarantee</h3>
 * <p>When a player disconnects from Server A, a lock is acquired before
 * any state is written. Server B will not apply any state until that lock
 * is released, ensuring that the most-recent inventory snapshot is always
 * the authoritative one.</p>
 *
 * <h3>Crash safety</h3>
 * <p>Every lock key carries a TTL ({@link SyncConfig#getLockTtlSec()} seconds,
 * default 45 s). If Server A crashes between lock acquisition and release,
 * Redis expires the key automatically — preventing Server B from being blocked
 * indefinitely.</p>
 *
 * <h3>Thread safety</h3>
 * <p>All public methods are safe to call from any thread.
 * {@link #waitForDumpCompletion} intentionally blocks its calling thread;
 * it is designed to be called from {@code AsyncPlayerPreLoginEvent} handlers
 * which run on a dedicated async thread.</p>
 */
public final class PlayerTransferLock {

    private static final Logger LOGGER = LogManager.getLogger();

    // -------------------------------------------------------------------------
    // Singleton
    // -------------------------------------------------------------------------

    private static final PlayerTransferLock INSTANCE = new PlayerTransferLock();

    private PlayerTransferLock() {}

    public static PlayerTransferLock getInstance() {
        return INSTANCE;
    }

    // -------------------------------------------------------------------------
    // Lock acquisition
    // -------------------------------------------------------------------------

    /**
     * Attempts to atomically acquire the distributed lock for a player.
     *
     * <p>Uses the Redis {@code SET key value NX PX ttl} command, which is
     * guaranteed to be atomic on a single Redis node. Only one server can
     * succeed for the same player UUID at any given moment.</p>
     *
     * @param uuid     the player's unique identifier
     * @param serverId the calling server's identifier (stored in the lock value)
     * @return {@code true} if the lock was acquired, {@code false} if it was
     *         already held by another server
     */
    public boolean tryAcquireLock(UUID uuid, String serverId) {
        if (!RedisManager.getInstance().isAvailable()) {
            LOGGER.warn("[Lock] Redis unavailable — skipping lock acquisition for {}", uuid);
            return true; // Fail-open: allow the dump to proceed without locking
        }

        String key   = RedisKeys.playerLock(uuid);
        String value = RedisKeys.buildLockValue(serverId);
        long   ttlMs = (long) SyncConfig.getInstance().getLockTtlSec() * 1000L;

        try {
            JedisPooled jedis = RedisManager.getInstance().getJedis();
            // NX = only set if not exists | PX = TTL in milliseconds (atomic)
            String result = jedis.set(key, value, SetParams.setParams().nx().px(ttlMs));
            boolean acquired = "OK".equals(result);

            if (acquired) {
                LOGGER.debug("[Lock] Acquired for {} by '{}'", uuid, serverId);
            } else {
                String owner = RedisKeys.parseLockOwner(jedis.get(key));
                LOGGER.debug("[Lock] Already held for {} by '{}'", uuid, owner);
            }
            return acquired;

        } catch (JedisException ex) {
            LOGGER.error("[Lock] Failed to acquire lock for {}: {}", uuid, ex.getMessage());
            return true; // Fail-open on Redis error
        }
    }

    /**
     * Releases the distributed lock for a player.
     *
     * <p>Best-effort — if Redis is unavailable the lock will expire via TTL.
     * Should always be called in a {@code finally} block.</p>
     *
     * @param uuid the player's unique identifier
     */
    public void releaseLock(UUID uuid) {
        if (!RedisManager.getInstance().isAvailable()) return;
        try {
            RedisManager.getInstance().getJedis().del(RedisKeys.playerLock(uuid));
            LOGGER.debug("[Lock] Released for {}", uuid);
        } catch (JedisException ex) {
            LOGGER.warn("[Lock] Could not explicitly release lock for {} (will expire via TTL): {}", uuid, ex.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // Lock inspection
    // -------------------------------------------------------------------------

    /**
     * Checks whether a lock is currently held for the given player.
     *
     * @param uuid the player's unique identifier
     * @return {@code true} if the lock key exists in Redis
     */
    public boolean isLocked(UUID uuid) {
        if (!RedisManager.getInstance().isAvailable()) return false;
        try {
            return RedisManager.getInstance().getJedis().exists(RedisKeys.playerLock(uuid));
        } catch (JedisException ex) {
            LOGGER.warn("[Lock] isLocked check failed for {}: {}", uuid, ex.getMessage());
            return false;
        }
    }

    /**
     * Returns the server ID that currently owns the lock for a player,
     * or {@code null} if no lock is held.
     *
     * @param uuid the player's unique identifier
     * @return server ID string or {@code null}
     */
    public String getLockOwner(UUID uuid) {
        if (!RedisManager.getInstance().isAvailable()) return null;
        try {
            String raw = RedisManager.getInstance().getJedis().get(RedisKeys.playerLock(uuid));
            return raw != null ? RedisKeys.parseLockOwner(raw) : null;
        } catch (JedisException ex) {
            LOGGER.warn("[Lock] getLockOwner failed for {}: {}", uuid, ex.getMessage());
            return null;
        }
    }

    // -------------------------------------------------------------------------
    // Sync state
    // -------------------------------------------------------------------------

    /**
     * Writes the sync state for a player into Redis with the lock TTL.
     *
     * @param uuid  the player's unique identifier
     * @param state the new sync state
     */
    public void setSyncState(UUID uuid, SyncState state) {
        if (!RedisManager.getInstance().isAvailable()) return;
        String key   = RedisKeys.syncState(uuid);
        long   ttlMs = (long) SyncConfig.getInstance().getLockTtlSec() * 1000L;
        try {
            RedisManager.getInstance().getJedis()
                    .set(key, state.name(), SetParams.setParams().px(ttlMs));
            LOGGER.debug("[SyncState] {} → {}", uuid, state);
        } catch (JedisException ex) {
            LOGGER.warn("[SyncState] Failed to set state {} for {}: {}", state, uuid, ex.getMessage());
        }
    }

    /**
     * @return the current {@link SyncState}, or {@code null} if absent / unavailable
     */
    public SyncState getSyncState(UUID uuid) {
        if (!RedisManager.getInstance().isAvailable()) return null;
        try {
            return SyncState.fromRedis(
                    RedisManager.getInstance().getJedis().get(RedisKeys.syncState(uuid)));
        } catch (JedisException ex) {
            LOGGER.warn("[SyncState] Failed to read state for {}: {}", uuid, ex.getMessage());
            return null;
        }
    }

    /**
     * Removes all Redis keys associated with a player's sync cycle.
     * The data cache key is intentionally kept for its own TTL.
     *
     * @param uuid the player's unique identifier
     */
    public void clearSyncKeys(UUID uuid) {
        if (!RedisManager.getInstance().isAvailable()) return;
        try {
            RedisManager.getInstance().getJedis()
                    .del(RedisKeys.playerLock(uuid), RedisKeys.syncState(uuid));
        } catch (JedisException ex) {
            LOGGER.warn("[SyncState] Failed to clear sync keys for {}: {}", uuid, ex.getMessage());
        }
    }

    // -------------------------------------------------------------------------
    // Blocking wait  (called on the async login thread — intentionally blocking)
    // -------------------------------------------------------------------------

    /**
     * Blocks the calling thread until Server A's dump is complete or timeout expires.
     *
     * <p>Designed to be called from {@code AsyncPlayerPreLoginEvent} on Mohist,
     * which runs on a dedicated async thread. Blocking it keeps the player on
     * the "Logging in…" screen without affecting the server tick.</p>
     *
     * <p>Returns {@code true} as soon as:</p>
     * <ul>
     *   <li>lock is gone <strong>AND</strong> state is {@link SyncState#DUMP_COMPLETE}, or</li>
     *   <li>lock is gone AND state is {@code null} (first join or already applied).</li>
     * </ul>
     *
     * @param uuid the player's unique identifier
     * @return {@code true} if data is ready within the timeout, {@code false} on timeout
     */
    public boolean waitForDumpCompletion(UUID uuid) {
        if (!RedisManager.getInstance().isAvailable()) {
            LOGGER.warn("[Lock] Redis unavailable during login wait for {} — proceeding directly", uuid);
            return true;
        }

        SyncConfig cfg     = SyncConfig.getInstance();
        long  deadline     = System.currentTimeMillis() + cfg.getSyncTimeoutMs();
        int   pollInterval = cfg.getLockPollIntervalMs();

        LOGGER.info("[Lock] Waiting for dump completion: {} (timeout={}ms)", uuid, cfg.getSyncTimeoutMs());

        while (System.currentTimeMillis() < deadline) {
            boolean   locked = isLocked(uuid);
            SyncState state  = getSyncState(uuid);

            // ✅ Lock released + data ready
            if (!locked && state == SyncState.DUMP_COMPLETE) {
                LOGGER.info("[Lock] Dump complete for {} — login allowed", uuid);
                return true;
            }
            // ✅ No lock + no state = first join or keys already expired
            if (!locked && state == null) {
                LOGGER.debug("[Lock] No pending sync for {} — login allowed (first join or already synced)", uuid);
                return true;
            }
            // ❌ ERROR state — no point waiting further
            if (state == SyncState.ERROR) {
                LOGGER.error("[Lock] Sync error for {} — aborting wait", uuid);
                return false;
            }

            long remaining = deadline - System.currentTimeMillis();
            LOGGER.debug("[Lock] Polling {} — locked={}, state={}, remaining={}ms", uuid, locked, state, remaining);

            try {
                Thread.sleep(pollInterval);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                LOGGER.warn("[Lock] Wait interrupted for {}", uuid);
                return false;
            }
        }

        LOGGER.warn("[Lock] Timeout waiting for dump completion for {} — player will be kicked", uuid);
        return false;
    }
}

