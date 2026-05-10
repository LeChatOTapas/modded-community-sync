package fr.lechatotapas.modded_community_sync;

import fr.lechatotapas.modded_community_sync.config.SyncConfig;
import fr.lechatotapas.modded_community_sync.handler.PlayerConnectionHandler;
import fr.lechatotapas.modded_community_sync.redis.RedisManager;
import fr.lechatotapas.modded_community_sync.db.DatabaseManager;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.ExtensionPoint;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.FMLCommonSetupEvent;
import net.minecraftforge.fml.event.server.FMLServerStartingEvent;
import net.minecraftforge.fml.event.server.FMLServerStoppingEvent;
import net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext;
import net.minecraftforge.fml.network.FMLNetworkConstants;
import org.apache.commons.lang3.tuple.Pair;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

@Mod(ModdedCommunitySync.MOD_ID)
public class ModdedCommunitySync {

    public static final String MOD_ID   = "modded_community_sync";
    public static final String MOD_NAME = "Modded Community Sync";

    private static final Logger LOGGER = LogManager.getLogger();

    /** Shared handler instance registered on both Forge and Bukkit buses. */
    private final PlayerConnectionHandler connectionHandler = new PlayerConnectionHandler();

    public ModdedCommunitySync() {
        // Declare SERVER-SIDE ONLY for Forge 36.x (1.16.5).
        // Clients without this mod can still connect.
        ModLoadingContext.get().registerExtensionPoint(
                ExtensionPoint.DISPLAYTEST,
                () -> Pair.of(
                        () -> FMLNetworkConstants.IGNORESERVERONLY,
                        (remoteVersion, isServer) -> true
                )
        );

        IEventBus modBus = FMLJavaModLoadingContext.get().getModEventBus();
        modBus.addListener(this::onCommonSetup);

        MinecraftForge.EVENT_BUS.addListener(this::onServerStarting);
        MinecraftForge.EVENT_BUS.addListener(this::onServerStopping);

        // Register Forge player events (logout / login)
        MinecraftForge.EVENT_BUS.register(connectionHandler);
    }

    // -------------------------------------------------------------------------
    // Lifecycle
    // -------------------------------------------------------------------------

    private void onCommonSetup(FMLCommonSetupEvent event) {
        LOGGER.info("[{}] Loading configuration…", MOD_NAME);
        SyncConfig.getInstance(); // triggers lazy load + default file creation
        LOGGER.info("[{}] Setup complete.", MOD_NAME);
    }

    private void onServerStarting(FMLServerStartingEvent event) {
        LOGGER.info("[{}] Server starting — initializing Redis…", MOD_NAME);
        RedisManager.getInstance().initialize(SyncConfig.getInstance());
        DatabaseManager.getInstance().init();
    }


    private void onServerStopping(FMLServerStoppingEvent event) {
        LOGGER.info("[{}] Server stopping — intercepting connected players for dump…", MOD_NAME);

        connectionHandler.handleServerStopping();

        PlayerConnectionHandler.shutdown();
        RedisManager.getInstance().shutdown();
        DatabaseManager.getInstance().shutdown();
        LOGGER.info("[{}] Shutdown complete.", MOD_NAME);
    }
}