package dev.vexmount.mount;

import net.minecraft.entity.Entity;
import net.minecraft.server.world.ServerWorld;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Keeps managed mounts alive when their jockey dies or is removed.
 *
 * A mount can vanish through {@code Entity.discard()} (despawn checks, bot cleanup, "remove the
 * vehicle with the rider"). Real deaths use {@code remove(KILLED)}, chunk unloads use UNLOADED_*, so
 * blocking only DISCARDED never stops a mount from genuinely dying or unloading. The mixin
 * {@code EntityDiscardMixin} asks this class; VexMount's own removals (despawn command, failed
 * spawns) go through {@link #discard(Entity)} so they still work.
 */
public final class MountProtection {
    private static final Set<UUID> PROTECTED = ConcurrentHashMap.newKeySet();
    private static volatile boolean ownRemoval;

    private MountProtection() {}

    public static void protect(UUID id) { PROTECTED.add(id); }
    public static void unprotect(UUID id) { PROTECTED.remove(id); }
    public static void clear() { PROTECTED.clear(); }
    public static int count() { return PROTECTED.size(); }

    /** Called from the mixin for every Entity.discard(); the common case is one empty-set check. */
    public static boolean blocksDiscard(Entity e) {
        if (ownRemoval || PROTECTED.isEmpty()) return false;
        if (!(e.getEntityWorld() instanceof ServerWorld)) return false;
        return PROTECTED.contains(e.getUuid());
    }

    /** Removal initiated by VexMount itself (despawn, rollback). */
    public static void discard(Entity e) {
        ownRemoval = true;
        try {
            PROTECTED.remove(e.getUuid());
            e.discard();
        } finally {
            ownRemoval = false;
        }
    }
}
