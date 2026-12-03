package dev.vexmount.mount;

import net.minecraft.util.Identifier;

/** What a mount type can really do, plus its movement profile. */
public record MountCapability(
        Identifier entityId,
        String shortName,
        MountCategory category,
        int nativeCapacity,
        boolean canFly,
        boolean canSwim,
        boolean canTravelOnLand,
        boolean requiresSaddle,
        boolean requiresHarness,
        MountProfile profile) {

    /** Highest capacity a managed mount of this type may be configured to (native seats only). */
    public int maxConfigurableCapacity() {
        return Math.min(4, nativeCapacity);
    }
}
