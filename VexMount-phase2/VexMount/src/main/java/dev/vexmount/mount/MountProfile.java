package dev.vexmount.mount;

/**
 * Movement tuning for one mount type. Design constants chosen for believable motion (and, for the horse
 * family, taken from config), not measured vanilla values. Speeds are blocks per tick.
 */
public record MountProfile(
        double maxSpeed,
        double accel,
        double decel,
        double turnRate,       // degrees per tick
        double arriveRadius,   // blocks
        Surface surface,
        boolean canJump,
        double clearance,      // preferred flight clearance above terrain (blocks)
        double jumpImpulse,    // vertical impulse used to hop up one block
        double avoidLook,      // multiplier on the forward obstacle probe
        int avoidHold,         // ticks a detour heading is kept
        int staminaTicks,      // 0 = no stamina model
        double exhaustedFraction,
        int staminaRegen) {

    public enum Surface { NONE, WATER, LAVA }

    public static MountProfile of(double maxSpeed, double accel, double decel, double turn, double arrive,
                                  Surface surface, boolean canJump, double clearance) {
        return new MountProfile(maxSpeed, accel, decel, turn, arrive, surface, canJump, clearance,
                0.42, 1.0, 15, 0, 0.55, 2);
    }

    public static MountProfile ground(double speed, double turn) {
        return of(speed, 0.02, 0.04, turn, 3.0, Surface.NONE, true, 0);
    }
}
