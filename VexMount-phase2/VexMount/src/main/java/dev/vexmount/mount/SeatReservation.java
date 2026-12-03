package dev.vexmount.mount;

import dev.vexmount.ai.MountBrain;
import net.minecraft.util.math.Vec3d;

/**
 * A seat held for a bot that left its mount unexpectedly (typically VexBot crouching to use a potion).
 * While it exists the seat cannot be taken by anyone else, the mount holds still, and the bot is
 * returned to THIS mount, not to any other. Runtime only.
 */
public final class SeatReservation {
    public final String bot;
    public final int seat;
    public final long since;
    public final boolean potion;
    public final String reason;
    public long notBefore;
    public int attempts;
    public long lastAttempt;
    // the mount's objective before we interrupted it, restored after the bot is back on
    public Vec3d savedGoal;
    public double savedArrive;
    public MountBrain.Source savedSource = MountBrain.Source.NONE;

    public SeatReservation(String bot, int seat, long since, boolean potion, String reason) {
        this.bot = bot;
        this.seat = seat;
        this.since = since;
        this.potion = potion;
        this.reason = reason;
    }
}
