package fr.lechatotapas.modded_community_sync.handler;

import fr.lechatotapas.modded_community_sync.config.SyncConfig;
import fr.lechatotapas.modded_community_sync.redis.PlayerTransferLock;
import fr.lechatotapas.modded_community_sync.redis.SyncState;
import fr.lechatotapas.modded_community_sync.providers.SyncProviderManager;
import fr.lechatotapas.modded_community_sync.redis.RedisManager;
import fr.lechatotapas.modded_community_sync.redis.RedisKeys;
import fr.lechatotapas.modded_community_sync.db.DatabaseManager;
import redis.clients.jedis.JedisPooled;

import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.nbt.CompoundNBT;
import net.minecraft.nbt.CompressedStreamTools;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;

import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ConcurrentHashMap;
import java.util.Map;
import java.io.ByteArrayOutputStream;
import java.io.ByteArrayInputStream;

/**
 * Handles all player connection lifecycle events for the sync system.
 *
 * <h3>Logout (Server A)</h3>
 * <ol>
 *   <li>Captured by {@link #onPlayerLogOut} (Forge, main thread).</li>
 *   <li>Immediately sets state to {@link SyncState#PENDING_DUMP} and acquires
 *       the Redis lock — synchronously — so Server B detects the in-flight
 *       logout as early as possible.</li>
 *   <li>Heavy I/O (serialization + PostgreSQL write) is offloaded to
 *       {@link #DUMP_EXECUTOR} so the main thread is not blocked.</li>
 *   <li>On success: state → {@link SyncState#DUMP_COMPLETE}, lock released.</li>
 *   <li>On failure: state → {@link SyncState#ERROR}, lock released.</li>
 * </ol>
 *
 * <h3>Login (Server B)</h3>
 * <ol>
 *   <li>Captured by {@link #onAsyncPreLogin} (Bukkit, async thread — Mohist only).</li>
 *   <li>Calls {@link PlayerTransferLock#waitForDumpCompletion}, which blocks
 *       the async thread (and therefore holds the player on the "Logging in…"
 *       screen) until data is ready or the timeout expires.</li>
 *   <li>On timeout: disallows login with an explanatory kick message.</li>
 *   <li>On success: the player proceeds; {@link #onPlayerLogIn} applies the
 *       loaded state once the entity exists.</li>
 * </ol>
 *
 * <p>This class is registered both as a Forge event listener (via
 * {@code MinecraftForge.EVENT_BUS.register()}) and as a Bukkit {@link Listener}
 * (via {@code Bukkit.getPluginManager().registerEvents()}).
 * On vanilla Forge (non-Mohist), the Bukkit listener is silently unused.</p>
 */
public final class PlayerConnectionHandler implements Listener {

    private static final Logger LOGGER = LogManager.getLogger();
    private static boolean isShuttingDown = false;

    private final Map<UUID, ServerPlayerEntity> onlinePlayers = new ConcurrentHashMap<>();

    /**
     * Dedicated thread pool for async state-dump operations.
     * Kept separate from the server's general async pool to avoid
     * starvation during peak player activity.
     */
    private static final ExecutorService DUMP_EXECUTOR =
            Executors.newFixedThreadPool(
                    4,
                    r -> {
                        Thread t = new Thread(r, "mcs-dump-worker");
                        t.setDaemon(true);
                        return t;
                    }
            );

    // -------------------------------------------------------------------------
    // Forge — Logout (Server A)
    // -------------------------------------------------------------------------

    /**
     * Triggered when a player disconnects from this server.
     *
     * <p>Runs on the <strong>main server thread</strong>. Lock acquisition
     * and state transitions are fast Redis calls performed inline. The slower
     * serialization + DB write is submitted to {@link #DUMP_EXECUTOR}.</p>
     *
     * @param event Forge player-logged-out event
     */
    @SubscribeEvent
    public void onPlayerLogOut(PlayerEvent.PlayerLoggedOutEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayerEntity)) return;

        // Si le serveur est en train de s'arrêter, le dump a déjà été fait
        // de manière forcée dans handleServerStopping(). On ignore l'event.
        if (isShuttingDown) return;

        ServerPlayerEntity player = (ServerPlayerEntity) event.getPlayer();
        UUID               uuid   = player.getUUID();
        String             server = SyncConfig.getInstance().getServerId();

        onlinePlayers.remove(uuid);

        LOGGER.info("[Sync] Player {} ({}) disconnecting from '{}' — initiating dump",
                player.getName().getString(), uuid, server);

        PlayerTransferLock lock = PlayerTransferLock.getInstance();

        // Step 1 — Immediately mark as PENDING_DUMP so Server B detects it.
        lock.setSyncState(uuid, SyncState.PENDING_DUMP);

        // Step 2 — Acquire distributed lock (fast, atomic Redis SET NX).
        boolean acquired = lock.tryAcquireLock(uuid, server);
        if (!acquired) {
            LOGGER.warn("[Sync] Could not acquire lock for {} — another server holds it. Dump skipped.", uuid);
            return;
        }

        // Step 3 — Transition to DUMPING and offload heavy work.
        lock.setSyncState(uuid, SyncState.DUMPING);

        // Snapshot player state on the main thread before the entity is removed.
        CompoundNBT rootNBT = new CompoundNBT();
        try {
            SyncProviderManager.getProviders().forEach(provider -> provider.write(player, rootNBT));
            // LOGGER.info("[Sync-Test-Logout] Root NBT snapshot on logout for {}: {}", player.getName().getString(), rootNBT.toString());
        } catch (Exception e) {
            LOGGER.error("[Sync-Test-Logout] Error snapshotting NBT on logout", e);
        }

        DUMP_EXECUTOR.submit(() -> performDump(uuid, rootNBT, lock));
    }

    /**
     * Performs the actual serialization and database write off the main thread.
     *
     * @param uuid    player UUID
     * @param rootNBT the captured player data snapshot
     * @param lock    lock manager reference
     */
    private void performDump(UUID uuid, CompoundNBT rootNBT, PlayerTransferLock lock) {
        try {
            lock.setSyncState(uuid, SyncState.DUMPING);

            // Serialization GZIP du NBT en Bytes
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            CompressedStreamTools.writeCompressed(rootNBT, baos);
            byte[] nbtData = baos.toByteArray();

            // Cache dans Redis
            if (RedisManager.getInstance().isAvailable()) {
                JedisPooled jedis = RedisManager.getInstance().getJedis();
                jedis.set(RedisKeys.playerData(uuid).getBytes(), nbtData);
                LOGGER.info("[Sync] Data saved to Redis for {}", uuid);
            } else {
                LOGGER.warn("[Sync] Redis not available, caching skipped for {}", uuid);
            }

            DatabaseManager.getInstance().savePlayerData(uuid, nbtData);
            LOGGER.info("[Sync] Data saved to PostgreSQL for {}", uuid);

            lock.setSyncState(uuid, SyncState.DUMP_COMPLETE);

        } catch (Exception ex) {
            LOGGER.error("[Sync] Dump failed for {}: {}", uuid, ex.getMessage(), ex);
            lock.setSyncState(uuid, SyncState.ERROR);
        } finally {
            // Always release the lock, even on failure.
            lock.releaseLock(uuid);
        }
    }

    // -------------------------------------------------------------------------
    // Bukkit/Mohist — Pre-login blocking (Server B)
    // -------------------------------------------------------------------------

    /**
     * Triggered asynchronously on <strong>Mohist</strong> when a player
     * initiates a connection, before their entity is created.
     *
     * <p>Because this event fires on a dedicated async thread, blocking it
     * keeps the player on the "Logging in…" screen — exactly the desired UX —
     * without affecting the server tick.</p>
     *
     * <p>{@link EventPriority#HIGH} ensures we run before other plugins but
     * after authentication checks (LOWEST/LOW).</p>
     *
     * @param event Bukkit async pre-login event
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void onAsyncPreLogin(AsyncPlayerPreLoginEvent event) {
        UUID uuid = event.getUniqueId();

        LOGGER.info("[Sync] Player {} ({}) attempting to connect — checking sync state",
                event.getName(), uuid);

        // --- MITIGATION RACE CONDITION VELOCITY ---
        // Velocity transfère le joueur en quelques ms. Donne le temps au Serveur A
        // d'écrire "PENDING_DUMP" et de poser son Lock Redis avant d'inspecter l'état.
        try {
            Thread.sleep(250);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        // ----------------------------------------

        PlayerTransferLock lock = PlayerTransferLock.getInstance();

        // Fast path: no sync in progress for this player (first join or already synced).
        if (!lock.isLocked(uuid) && lock.getSyncState(uuid) == null) {
            LOGGER.debug("[Sync] No pending sync for {} — allowing login immediately", uuid);
            return;
        }

        // Slow path: another server is dumping, wait for completion.
        String owner = lock.getLockOwner(uuid);
        LOGGER.info("[Sync] Sync in progress for {} (held by '{}') — holding connection…", uuid, owner);

        boolean ready = lock.waitForDumpCompletion(uuid);

        if (!ready) {
            // Timeout or error — kick the player with a clear message.
            event.disallow(
                    AsyncPlayerPreLoginEvent.Result.KICK_OTHER,
                    "§c[Modded Sync] Inventory synchronization timed out.\n§7Please reconnect in a few seconds."
            );
            LOGGER.warn("[Sync] Login denied for {} — sync did not complete in time", uuid);
            return;
        }

        LOGGER.info("[Sync] Sync ready for {} — proceeding with login", uuid);
    }

    // -------------------------------------------------------------------------
    // Forge — Post-login state application (Server B)
    // -------------------------------------------------------------------------

    /**
     * Triggered after the player entity has been added to the world.
     * At this point it is safe to modify inventory, health, and XP.
     *
     * @param event Forge player-logged-in event
     */
    @SubscribeEvent
    public void onPlayerLogIn(PlayerEvent.PlayerLoggedInEvent event) {
        if (!(event.getPlayer() instanceof ServerPlayerEntity)) return;

        ServerPlayerEntity player = (ServerPlayerEntity) event.getPlayer();
        UUID               uuid   = player.getUUID();

        onlinePlayers.put(uuid, player);

        LOGGER.info("[Sync] Applying state for {} ({}) on server '{}'",
                player.getName().getString(), uuid,
                SyncConfig.getInstance().getServerId());

        try {
            byte[] nbtData = null;

            if (RedisManager.getInstance().isAvailable()) {
                JedisPooled jedis = RedisManager.getInstance().getJedis();
                nbtData = jedis.get(RedisKeys.playerData(uuid).getBytes());
            }

            if (nbtData == null || nbtData.length == 0) {
                nbtData = DatabaseManager.getInstance().loadPlayerData(uuid);
                if (nbtData != null && nbtData.length > 0) {
                    LOGGER.info("[Sync] Loaded state from PostgreSQL for {}", uuid);
                    if (RedisManager.getInstance().isAvailable()) {
                        RedisManager.getInstance().getJedis().set(RedisKeys.playerData(uuid).getBytes(), nbtData);
                    }
                }
            } else {
                LOGGER.info("[Sync] Loaded state from Redis for {}", uuid);
            }

            if (nbtData != null && nbtData.length > 0) {
                java.io.ByteArrayInputStream bais = new java.io.ByteArrayInputStream(nbtData);
                java.util.zip.GZIPInputStream gzip = new java.util.zip.GZIPInputStream(bais);
                java.io.DataInputStream dis = new java.io.DataInputStream(gzip);

                CompoundNBT loadedNBT = CompressedStreamTools.read(dis, net.minecraft.nbt.NBTSizeTracker.UNLIMITED);

                // Application des NBT dans l'entit
                SyncProviderManager.getProviders().forEach(provider -> provider.read(player, loadedNBT));
                LOGGER.info("[Sync] State applied successfully for {}", uuid);
            } else {
                LOGGER.info("[Sync] No sync data found for {}, assuming empty/first join", uuid);
            }

            // Libération de tous les verrous Redis (fin du processus)
            if (RedisManager.getInstance().isAvailable()) {
                PlayerTransferLock.getInstance().clearSyncKeys(uuid);
            }
        } catch (Exception e) {
            LOGGER.error("[Sync] Error loading state for {}", uuid, e);
        }
    }

    public void handleServerStopping() {
        isShuttingDown = true;

        // On itère directement sur notre propre liste de joueurs connus
        for (Map.Entry<UUID, ServerPlayerEntity> entry : onlinePlayers.entrySet()) {
            UUID uuid = entry.getKey();
            ServerPlayerEntity player = entry.getValue();

            String serverId = SyncConfig.getInstance().getServerId();
            PlayerTransferLock lock = PlayerTransferLock.getInstance();

            LOGGER.info("[Sync] Forced dump on shutdown for {} ({})", player.getName().getString(), uuid);

            lock.setSyncState(uuid, SyncState.PENDING_DUMP);
            if (lock.tryAcquireLock(uuid, serverId)) {
                // Snapshot synchrone forçée
                CompoundNBT rootNBT = new CompoundNBT();
                try {
                    SyncProviderManager.getProviders().forEach(provider -> provider.write(player, rootNBT));
                    // LOGGER.info("[Sync-Test-Shutdown] Root NBT snapshot on shutdown for {}: {}", player.getName().getString(), rootNBT.toString());
                } catch (Exception e) {
                    LOGGER.error("[Sync-Test-Shutdown] Error snapshotting NBT on shutdown", e);
                }

                // Sauvegarde synchrone forçée
                performDump(uuid, rootNBT, lock);
            }
        }

        // Nettoie la liste
        onlinePlayers.clear();
    }

    // -------------------------------------------------------------------------
    // Shutdown
    // -------------------------------------------------------------------------

    /**
     * Shuts down the dump executor cleanly.
     * Called from the server-stopping lifecycle event.
     */
    public static void shutdown() {
        isShuttingDown = true;
        DUMP_EXECUTOR.shutdown();
        LOGGER.info("[Sync] Dump executor shut down.");
    }
}
