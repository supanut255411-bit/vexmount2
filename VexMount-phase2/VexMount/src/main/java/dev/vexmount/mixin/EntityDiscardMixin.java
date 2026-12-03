package dev.vexmount.mixin;

import dev.vexmount.mount.MountProtection;
import net.minecraft.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The only mixin in VexMount. It cancels Entity.discard() for entities listed in MountProtection
 * (managed mounts) unless VexMount itself is removing them. Nothing else about removal is touched:
 * deaths, chunk unloads and dimension changes use other removal reasons and are unaffected.
 */
@Mixin(Entity.class)
public abstract class EntityDiscardMixin {
    @Inject(method = "discard", at = @At("HEAD"), cancellable = true)
    private void vexmount$keepManagedMounts(CallbackInfo ci) {
        if (MountProtection.blocksDiscard((Entity) (Object) this)) {
            ci.cancel();
        }
    }
}
