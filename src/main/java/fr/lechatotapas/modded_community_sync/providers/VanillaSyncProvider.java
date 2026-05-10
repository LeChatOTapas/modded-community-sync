package fr.lechatotapas.modded_community_sync.providers;

import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.nbt.CompoundNBT;
import net.minecraft.nbt.ListNBT;
import net.minecraft.world.GameType;

public class VanillaSyncProvider implements ISyncProvider {

    private static final String TAG_VANILLA = "VanillaData";

    @Override
    public void write(ServerPlayerEntity player, CompoundNBT rootNBT) {
        CompoundNBT vanillaTag = new CompoundNBT();

        // 1. Inventaire principal (La méthode 'save' sauvegarde TOUS les NBT d'items moddés avec)
        ListNBT inventoryTag = new ListNBT();
        player.inventory.save(inventoryTag);
        vanillaTag.put("Inventory", inventoryTag);

        // 2. Enderchest (Même garantie de sauvegarde intégrale des NBT internes)
        vanillaTag.put("EnderChest", player.getEnderChestInventory().createTag());

        // 3. Stats Vitales
        vanillaTag.putFloat("Health", player.getHealth());
        CompoundNBT foodNbt = new CompoundNBT();
        player.getFoodData().addAdditionalSaveData(foodNbt);
        vanillaTag.put("FoodStats", foodNbt);

        // 4. XP
        vanillaTag.putInt("XpLevel", player.experienceLevel);
        vanillaTag.putInt("XpTotal", player.totalExperience);
        vanillaTag.putFloat("XpProgress", player.experienceProgress);
        vanillaTag.putInt("Score", player.getScore());

        // 5. Effets de potions / statut
        ListNBT effectsTag = new ListNBT();
        player.getActiveEffects().forEach(effect -> {
            CompoundNBT effectNbt = new CompoundNBT();
            effect.save(effectNbt);
            effectsTag.add(effectNbt);
        });
        vanillaTag.put("ActiveEffects", effectsTag);

        // 6. GameMode
        vanillaTag.putInt("GameMode", player.gameMode.getGameModeForPlayer().getId());

        // On range tout ce "tiroir" Vanilla dans le "grand meuble" rootNBT
        rootNBT.put(TAG_VANILLA, vanillaTag);
    }

    @Override
    public void read(ServerPlayerEntity player, CompoundNBT rootNBT) {
        if (!rootNBT.contains(TAG_VANILLA)) return;
        CompoundNBT vanillaTag = rootNBT.getCompound(TAG_VANILLA);

        // 1. Restaurer l'inventaire (10 == index du type NBT 'CompoundNBT' en Forge)
        player.inventory.load(vanillaTag.getList("Inventory", 10));

        // 2. Restaurer l'Enderchest
        player.getEnderChestInventory().fromTag(vanillaTag.getList("EnderChest", 10));

        // 3. Restaurer Stats Vitales
        player.setHealth(vanillaTag.getFloat("Health"));
        if (vanillaTag.contains("FoodStats")) {
            player.getFoodData().readAdditionalSaveData(vanillaTag.getCompound("FoodStats"));
        } else {
            // Rétrocompatibilité avec l'ancien format temporaire de test
            player.getFoodData().setFoodLevel(vanillaTag.getInt("FoodLevel"));
            // (La saturation plantait sur Mohist via le setter direct, d'où le passage par NBT)
        }

        // 4. Restaurer l'XP et forcer l'update
        player.experienceLevel = vanillaTag.getInt("XpLevel");
        player.totalExperience = vanillaTag.getInt("XpTotal");
        player.experienceProgress = vanillaTag.getFloat("XpProgress");
        player.setScore(vanillaTag.getInt("Score"));

        // 5. Restaurer Effets Actifs
        player.removeAllEffects(); // Nettoyer les vieux effets
        ListNBT effectsTag = vanillaTag.getList("ActiveEffects", 10);
        for (int i = 0; i < effectsTag.size(); i++) {
            CompoundNBT effectNbt = effectsTag.getCompound(i);
            net.minecraft.potion.EffectInstance effect = net.minecraft.potion.EffectInstance.load(effectNbt);
            player.addEffect(effect);
        }

        // 6. Restaurer GameMode
        if (vanillaTag.contains("GameMode")) {
            GameType gameMode = GameType.byId(vanillaTag.getInt("GameMode"));
            player.setGameMode(gameMode);
        }
    }
}
