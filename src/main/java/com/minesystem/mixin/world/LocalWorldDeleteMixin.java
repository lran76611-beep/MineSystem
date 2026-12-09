package com.minesystem.mixin.world;

import com.minesystem.AisysMod;
import com.minesystem.state.WorldCompanionCleanup;
import com.mojang.logging.LogUtils;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.level.storage.LevelStorageSource;
import net.minecraftforge.fml.loading.FMLPaths;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Client-only: a failed or cancelled vanilla delete never reaches the normal return. */
@Mixin(value = LevelStorageSource.LevelStorageAccess.class, remap = false)
public abstract class LocalWorldDeleteMixin {
    // Forge 1.20.1 official/dev and SRG/runtime names, verified against MCP's mapping table.
    // Explicit selectors avoid relying on an ungenerated refmap; ordinary accessor calls are reobfuscated by FG.
    @Inject(method = {"deleteLevel()V", "m_78311_()V"}, at = @At("RETURN"), remap = false, require = 1)
    private void aisys$afterSuccessfulDelete(CallbackInfo callback) {
        try {
            // getWorldDir() is the saves root in 1.20.1; ROOT is the individual deleted world.
            var world = ((LevelStorageSource.LevelStorageAccess) (Object) this).getLevelPath(LevelResource.ROOT);
            if (!java.nio.file.Files.notExists(world, java.nio.file.LinkOption.NOFOLLOW_LINKS)) return;
            AisysMod.onLocalWorldDeleted(world);
            WorldCompanionCleanup.deleteAfterWorldRemoval(FMLPaths.CONFIGDIR.get(), world);
        } catch (Throwable failure) {
            // The world is already gone; report a cleanup failure without disguising a successful delete.
            LogUtils.getLogger().warn("[minesystem] companion cleanup after world deletion failed", failure);
        }
    }
}
