package fr.lechatotapas.modded_community_sync.providers;

import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.nbt.CompoundNBT;

/**
 * Définit le contrat que chaque module de synchronisation doit respecter.
 * Un "Provider" gère une partie spécifique des données du joueur (Vanilla, Curios, etc.).
 */
public interface ISyncProvider {

    /**
     * Lit les données actuelles du joueur en jeu et les stocke dans le NBT parent.
     *
     * @param player Le joueur dont on extrait les données.
     * @param rootNBT Le "sac" global (CompoundNBT) dans lequel ce Provider va
     *                créer son propre petit "tiroir" pour ranger ses infos.
     */
    void write(ServerPlayerEntity player, CompoundNBT rootNBT);

    /**
     * Ouvre le NBT contenant la sauvegarde et applique les données sur le joueur.
     *
     * @param player Le joueur cible.
     * @param rootNBT Le "sac" global de la sauvegarde depuis lequel ce Provider
     *                va extraire son "tiroir" pour restaurer les infos.
     */
    void read(ServerPlayerEntity player, CompoundNBT rootNBT);

}
