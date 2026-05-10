package fr.lechatotapas.modded_community_sync.redis;

/**
 * Represents the lifecycle states of a player-sync operation.
 *
 * <p>This value is stored in Redis under {@link RedisKeys#syncState(java.util.UUID)}
 * and transitions as follows:</p>
 *
 * <pre>
 *  (player disconnects from Server A)
 *       │
 *       ▼
 *  PENDING_DUMP  ──►  DUMPING  ──►  DUMP_COMPLETE
 *                                        │
 *                    (Server B reads)    ▼
 *                                     LOADING  ──►  (done, key removed)
 *
 *  Any step can transition to ERROR on failure.
 * </pre>
 */
public enum SyncState {

    /**
     * The logout event was captured; serialization has not started yet.
     * This state is set synchronously on the main thread so that Server B
     * can detect in-flight logouts as early as possible.
     */
    PENDING_DUMP,

    /**
     * State is actively being serialized and written to PostgreSQL.
     * Server B must wait before loading.
     */
    DUMPING,

    /**
     * Serialization is complete; data is in PostgreSQL (and Redis cache).
     * Server B may now safely load the state.
     */
    DUMP_COMPLETE,

    /**
     * Server B is currently applying the loaded state to the player.
     * Prevents a third server from loading stale data during the window.
     */
    LOADING,

    /**
     * An unrecoverable error occurred during dump or load.
     * An admin must investigate; the player may have been kicked.
     */
    ERROR;

    // -------------------------------------------------------------------------
    // Helpers
    // -------------------------------------------------------------------------

    /**
     * Parses a {@link SyncState} from a Redis string value.
     *
     * @param value raw string read from Redis (may be {@code null})
     * @return matching enum constant, or {@code null} if not found / key missing
     */
    public static SyncState fromRedis(String value) {
        if (value == null || value.isEmpty()) return null;
        try {
            return SyncState.valueOf(value);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }
}

