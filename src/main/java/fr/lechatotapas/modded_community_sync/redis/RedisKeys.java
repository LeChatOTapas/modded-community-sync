package fr.lechatotapas.modded_community_sync.redis;

import java.util.UUID;

/**
 * Central registry of all Redis key patterns used by the mod.
 *
 * <p>All keys are prefixed with {@code mcs:} (Modded Community Sync) to
 * avoid collisions with other applications sharing the same Redis instance.</p>
 *
 * <p>Key design:</p>
 * <pre>
 *  mcs:lock:{uuid}    → distributed lock, value = "{serverId}:{acquiredAt_ms}"
 *  mcs:state:{uuid}   → current sync state  (see {@link SyncState})
 *  mcs:data:{uuid}    → cached binary player state (written in a later step)
 * </pre>
 */
public final class RedisKeys {

    /** Common prefix for every key written by this mod. */
    private static final String PREFIX = "mcs:";

    private RedisKeys() {}

    // -------------------------------------------------------------------------
    // Key builders
    // -------------------------------------------------------------------------

    /**
     * Distributed lock key for a player.
     *
     * <p>A server holds this key while it is dumping the player's state.
     * The TTL on this key acts as a dead-man switch: if the server crashes
     * before it can release the lock, Redis will expire it automatically.</p>
     *
     * @param uuid the player's unique identifier
     * @return fully-qualified Redis key
     */
    public static String playerLock(UUID uuid) {
        return PREFIX + "lock:" + uuid;
    }

    /**
     * Sync-state key for a player (see {@link SyncState}).
     *
     * <p>This key is updated during the dump/load lifecycle so that
     * Server B can know whether the data is ready to be fetched.</p>
     *
     * @param uuid the player's unique identifier
     * @return fully-qualified Redis key
     */
    public static String syncState(UUID uuid) {
        return PREFIX + "state:" + uuid;
    }

    /**
     * Binary player-data cache key.
     *
     * <p>Stores the serialized player state (inventory, health, XP, ender chest)
     * as a byte array. Acts as a fast L1 cache in front of PostgreSQL.</p>
     *
     * @param uuid the player's unique identifier
     * @return fully-qualified Redis key
     */
    public static String playerData(UUID uuid) {
        return PREFIX + "data:" + uuid;
    }

    // -------------------------------------------------------------------------
    // Lock value helpers
    // -------------------------------------------------------------------------

    /**
     * Builds the value stored inside a lock key.
     *
     * <p>Format: {@code {serverId}:{System.currentTimeMillis()}}</p>
     *
     * @param serverId the identifier of the server acquiring the lock
     * @return string to store as the lock value
     */
    public static String buildLockValue(String serverId) {
        return serverId + ":" + System.currentTimeMillis();
    }

    /**
     * Extracts the server ID from a lock value produced by {@link #buildLockValue}.
     *
     * @param lockValue raw value read from Redis
     * @return server ID portion, or {@code "unknown"} if the format is unexpected
     */
    public static String parseLockOwner(String lockValue) {
        if (lockValue == null) return "unknown";
        int sep = lockValue.lastIndexOf(':');
        return sep > 0 ? lockValue.substring(0, sep) : lockValue;
    }
}

