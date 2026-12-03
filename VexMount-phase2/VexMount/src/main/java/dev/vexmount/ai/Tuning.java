package dev.vexmount.ai;

import dev.vexmount.config.VexMountConfig;
import dev.vexmount.mount.MountCapability;
import dev.vexmount.mount.MountRegistry;

/** Picks the rider/mount tuning that applies to a mount: config.horse for the horse family, defaults otherwise. */
public final class Tuning {
    private static final VexMountConfig.HorseSettings OTHER = new VexMountConfig.HorseSettings();

    private Tuning() {}

    public static VexMountConfig.HorseSettings of(MountCapability cap) {
        return cap != null && MountRegistry.isHorseFamily(cap.shortName()) ? VexMountConfig.get().horse : OTHER;
    }

    /** How close a mount closes in on a melee target. */
    public static double approachDistance(MountCapability cap) {
        if (cap != null && MountRegistry.isHorseFamily(cap.shortName())) return VexMountConfig.get().horse.targetApproachDistance;
        double speed = cap == null ? 0.2 : cap.profile().maxSpeed();
        return 3.5 + speed * 20 * 0.35;
    }

    public static double maxJockeyDistance(MountCapability cap) {
        return of(cap).maxJockeyDistance;
    }
}
