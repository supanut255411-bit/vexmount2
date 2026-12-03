package dev.vexmount.ai;

import dev.vexmount.config.VexMountConfig;
import dev.vexmount.perf.MountPerformance;
import net.minecraft.entity.Entity;
import net.minecraft.entity.ai.pathing.Path;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

/**
 * Ground mounts (horses, camels, pigs, striders...). Routes come from the mount's own vanilla
 * pathfinder (so walls, narrow gaps and terrain are handled with the mount's real size); between
 * waypoints a forward probe + heading sweep curves around anything the route did not account for.
 * Each mount keeps its own path in its own MountBrain.
 */
public final class GroundNavigation implements MountNavigation {

    @Override
    public Steer step(NavContext c) {
        MountBrain b = c.brain();
        Entity m = c.mount();
        var p = c.profile();
        VexMountConfig cfg = VexMountConfig.get();
        Vec3d pos = Steering.pos(m);
        Vec3d goal = b.goal;
        double dist = Steering.horizontal(pos, goal);

        if (b.arrived) {
            if (dist > b.arrive * 1.6) b.arrived = false;
            else return Steer.arrivedAt("holding at goal");
        } else if (dist <= b.arrive) {
            b.arrived = true;
            b.arrivedTick = c.tick();
            b.stuckStreak = 0;
            return Steer.arrivedAt("arrived");
        }

        if (b.recoverTicks > 0) {
            b.recoverTicks--;
            return new Steer(b.recoverYaw, p.maxSpeed() * 0.6, 0, false, false, false, false, "recovering");
        }

        Vec3d aim = goal;
        String note = "direct";
        if (m instanceof MobEntity mob) {
            long age = c.tick() - b.pathTick;
            boolean goalMoved = b.pathGoal == null || b.pathGoal.squaredDistanceTo(goal) > 16;
            boolean need = (b.path == null && age >= cfg.navUpdateInterval) || (goalMoved && age >= cfg.navUpdateInterval / 2);
            if (need && Steering.takePath()) computePath(mob, b, goal, c.tick());
            if (b.path != null) {
                aim = waypoint(m, b, pos, goal);
                note = b.path == null ? "direct" : "path " + b.pathIndex + "/" + b.path.getLength();
            } else if (b.failedPaths >= 3) {
                return Steer.fail("no route to the goal (pathfinder returned nothing 3 times)");
            }
        }

        double yaw = Steering.yawTo(pos, aim);
        double look = (2.5 + b.speed * 12) * p.avoidLook();
        boolean avoiding = b.avoidUntil > c.tick();
        double useYaw = avoiding ? b.avoidYaw : yaw;
        Steering.Clear cl = Steering.groundClear(c, useYaw, look);
        if (avoiding && Steering.groundClear(c, yaw, look) == Steering.Clear.FREE) {
            avoiding = false;
            b.avoidUntil = 0;
            useYaw = yaw;
            cl = Steering.Clear.FREE;
        }

        boolean jump = false;
        if (cl == Steering.Clear.STEP && p.canJump()) {
            jump = true;
        } else if (cl != Steering.Clear.FREE) {
            double alt = Steering.sweepGround(c, yaw, look, p.canJump());
            if (Double.isNaN(alt)) return Steer.boxedIn((float) yaw, "boxed in");
            b.avoidYaw = alt;
            b.avoidUntil = c.tick() + p.avoidHold();
            useYaw = alt;
            avoiding = true;
        }

        double speed = p.maxSpeed() * Math.min(1.0, 0.25 + dist / (Math.max(1.0, b.arrive) * 6.0));
        return new Steer((float) useYaw, speed, 0, jump, false, false, false, avoiding ? note + ", avoiding" : note);
    }

    private static void computePath(MobEntity mob, MountBrain b, Vec3d goal, long tick) {
        b.pathTick = tick;
        b.pathGoal = goal;
        Path path = mob.getNavigation().findPathTo(BlockPos.ofFloored(goal.x, goal.y, goal.z), 1);
        MountPerformance.pathsComputed++;
        if (path == null || path.getLength() == 0) {
            b.path = null;
            b.failedPaths++;
            MountPerformance.pathFailures++;
        } else {
            b.path = path;
            b.pathIndex = 0;
            b.failedPaths = 0;
        }
    }

    private static Vec3d waypoint(Entity m, MountBrain b, Vec3d pos, Vec3d goal) {
        while (b.path != null && b.pathIndex < b.path.getLength()) {
            BlockPos np = b.path.getNode(b.pathIndex).getBlockPos();
            double dx = np.getX() + 0.5 - pos.x, dz = np.getZ() + 0.5 - pos.z;
            if (Math.sqrt(dx * dx + dz * dz) < 0.9 + m.getWidth() * 0.5) {
                b.pathIndex++;
            } else {
                return new Vec3d(np.getX() + 0.5, np.getY(), np.getZ() + 0.5);
            }
        }
        b.path = null; // finished or partial path ended: recompute on the next interval
        return goal;
    }
}
