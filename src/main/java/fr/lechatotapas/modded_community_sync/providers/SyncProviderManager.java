package fr.lechatotapas.modded_community_sync.providers;

import java.util.ArrayList;
import java.util.List;
import net.minecraftforge.fml.ModList;

public class SyncProviderManager {

    private static final List<ISyncProvider> PROVIDERS = new ArrayList<>();

    static {
        // Enregistre les différents modules de synchronisation ici.
        PROVIDERS.add(new VanillaSyncProvider());

        // Add optional providers if the mod is present
        if (ModList.get().isLoaded("curios")) {
            PROVIDERS.add(new CuriosSyncProvider());
        }
    }

    public static List<ISyncProvider> getProviders() {
        return PROVIDERS;
    }
}
