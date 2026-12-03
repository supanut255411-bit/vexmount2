package dev.vexmount.ai;

import net.minecraft.entity.Entity;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/**
 * Boats and rafts. Never uses ground pathfinding: it steers over water cells only, curves around
 * shore and obstacles with a heading sweep, and stops safely when the water runs out near a land goal.
 */
public final class WaterNavigation implements MountNavigation {

    @Override
    public Steer step(NavContext c) {
        MountBrain b = c.brain();
        Entity m = c.mount();
        World w = m.getEntityWorld();
        var p = c.profile();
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
            return new Steer(b.recoverYaw, p.maxSpeed() * 0.5, 0, false, false, false, false, "recovering");
        }

        double yaw = Steering.yawTo(pos, goal);
        double look = (3 + b.speed * 15) * p.avoidLook();
        boolean avoiding = b.avoidUntil > c.tick();
        double useYaw = avoiding ? b.avoidYaw : yaw;
        Steering.Clear cl = Steering.waterClear(c, useYaw, look);
        if (avoiding && Steering.waterClear(c, yaw, look) == Steering.Clear.FREE) {
            avoiding = false;
            b.avoidUntil = 0;
            useYaw = yaw;
            cl = Steering.Clear.FREE;
        }

        if (cl != Steering.Clear.FREE) {
            boolean goalInWater = Steering.waterAt(w, goal.x, goal.y, goal.z);
            Vec3d ahead = Steering.dir(yaw);
            boolean waterAhead = Steering.waterAt(w, pos.x + ahead.x * 2.5, pos.y, pos.z + ahead.z * 2.5);
            if (!goalInWater && !waterAhead) {
                b.arrived = true;
                b.arrivedTick = c.tick();
                return Steer.arrivedAt("reached the shore " + (int) dist + " blocks from the goal");
            }
            double alt = Steering.sweepWater(c, yaw, look);
            if (Double.isNaN(alt)) return Steer.boxedIn((float) yaw, "no open water ahead");
            b.avoidYaw = alt;
            b.avoidUntil = c.tick() + p.avoidHold();
            useYaw = alt;
            avoiding = true;
        }

        double speed = p.maxSpeed() * Math.min(1.0, 0.2 + dist / (Math.max(1.0, b.arrive) * 7.0));
        return new Steer((float) useYaw, speed, 0, false, false, false, false, avoiding ? "avoiding" : "open water");
    }
}
