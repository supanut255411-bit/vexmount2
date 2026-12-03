package dev.vexmount.util;

import net.minecraft.entity.Entity;
import net.minecraft.server.world.ServerWorld;

/**
 * Single place for Minecraft API calls whose names shifted around 1.21.9+.
 * If the first compile flags a method here, fix it in this one file.
 */
public final class Compat {
    private Compat() {}

    /** The server world an entity currently lives in. Only valid for server-side entities. */
    public static ServerWorld worldOf(Entity entity) {
        return (ServerWorld) entity.getEntityWorld();
    }
}
