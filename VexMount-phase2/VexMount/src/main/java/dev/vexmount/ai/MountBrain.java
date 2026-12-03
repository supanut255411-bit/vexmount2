package dev.vexmount.ai;

import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.util.math.Vec3d;

/** Runtime-only movement state of ONE mount. Never shared between mounts, never persisted. */
public final class MountBrain {
    public enum Source { NONE, COMMAND, TEAM, FORMATION, REMOUNT, DROPOFF, COMBAT }

    // objective
    public Vec3d goal;
    public double arrive = 3.0;
    public Source source = Source.NONE;
    public boolean arrived;
    public long arrivedTick = -1;

    // motion
    public double speed;
    public double vy;

    // ground path
    public Path path;
    public int pathIndex;
    public long pathTick = -10000;
    public Vec3d pathGoal;
    public int failedPaths;

    // local avoidance
    public long avoidUntil;
    public double avoidYaw;

    // stuck / recovery
    public int stuckTicks;
    public int stuckStreak;
    public long lastStuckTick = -10000;
    public int recoverTicks;
    public float recoverYaw;

    public double stamina = -1;
    public boolean exhausted;

    public boolean aiDisabledByUs;
    public String note = "";

    public boolean active() { return goal != null; }

    public void setGoal(Vec3d g, double arriveRadius, Source s) {
        boolean sameGoal = goal != null && goal.squaredDistanceTo(g) < 1.0;
        goal = g;
        arrive = arriveRadius;
        source = s;
        if (!sameGoal) {
            path = null;
            pathGoal = null;
            failedPaths = 0;
            arrived = false;
            stuckTicks = 0;
            stuckStreak = 0;
            note = "";
        }
    }

    public void clearGoal() {
        goal = null;
        source = Source.NONE;
        path = null;
        pathGoal = null;
        arrived = false;
        recoverTicks = 0;
        stuckTicks = 0;
        stuckStreak = 0;
    }
}
