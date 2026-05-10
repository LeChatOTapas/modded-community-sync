package fr.lechatotapas.modded_community_sync.providers;

import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.nbt.CompoundNBT;
import net.minecraft.nbt.INBT;
import top.theillusivec4.curios.api.CuriosApi;

public class CuriosSyncProvider implements ISyncProvider {

    @Override
    public void write(ServerPlayerEntity player, CompoundNBT rootNBT) {
        CuriosApi.getCuriosHelper().getCuriosHandler(player).ifPresent(handler -> {
            CompoundNBT curiosData = handler.writeNBT();
            if (curiosData != null) {
                rootNBT.put("CuriosData", curiosData);
            }
        });
    }

    @Override
    public void read(ServerPlayerEntity player, CompoundNBT rootNBT) {
        if (rootNBT.contains("CuriosData", net.minecraftforge.common.util.Constants.NBT.TAG_COMPOUND)) {
            CompoundNBT curiosData = rootNBT.getCompound("CuriosData");
            CuriosApi.getCuriosHelper().getCuriosHandler(player).ifPresent(handler -> {
                handler.readNBT(curiosData);
            });
        }
    }
}

