package dev.vexmount.ai;

import net.minecraft.entity.Entity;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/**
 * Happy Ghast flight. Three-dimensional: it picks a cruise altitude from the terrain/buildings along
 * the route (MOTION_BLOCKING heightmap plus the profile's clearance), climbs before it commits to
 * horizontal travel, curves around anything the forward probe hits, descends on final approach and
 * hovers on arrival.
 */
public final class FlightNavigation implements MountNavigation {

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
            else return Steer.arrivedAt("hovering at goal");
        } else if (dist <= b.arrive && Math.abs(goal.y - pos.y) <= (b.source == MountBrain.Source.DROPOFF ? 1.2 : 4.0)) {
            b.arrived = true;
            b.arrivedTick = c.tick();
            b.stuckStreak = 0;
            return Steer.arrivedAt("arrived");
        }

        if (b.recoverTicks > 0) {
            b.recoverTicks--;
            return new Steer(b.recoverYaw, p.maxSpeed() * 0.4, p.maxSpeed() * 0.5, false, false, false, false, "recovering (climbing)");
        }

        double yaw = Steering.yawTo(pos, goal);

        // terrain along the route
        int terrain = Steering.terrainTop(w, pos.x, pos.z);
        Vec3d d = Steering.dir(yaw);
        double reach = Math.min(dist, 48);
        for (double s = 6; s <= reach; s += 6) {
            terrain = Math.max(terrain, Steering.terrainTop(w, pos.x + d.x * s, pos.z + d.z * s));
        }
        int worldTop = w.getBottomY() + w.getHeight() - 4;
        double want;
        if (dist < b.arrive * 3) {
            want = goal.y; // final approach: go to the goal altitude
        } else {
            double cruise = terrain == Integer.MIN_VALUE ? pos.y : terrain + p.clearance();
            want = Math.max(cruise, goal.y + 2);
        }
        want = Math.min(want, worldTop);
        double vmax = p.maxSpeed() * 0.6;
        double vy = Steering.clamp((want - pos.y) * 0.12, -vmax, vmax);

        double look = (4 + b.speed * 14) * p.avoidLook();
        boolean avoiding = b.avoidUntil > c.tick();
        double useYaw = avoiding ? b.avoidYaw : yaw;
        Steering.Clear cl = Steering.flyClear(c, useYaw, look);
        if (avoiding && Steering.flyClear(c, yaw, look) == Steering.Clear.FREE) {
            avoiding = false;
            b.avoidUntil = 0;
            useYaw = yaw;
            cl = Steering.Clear.FREE;
        }

        double speed = p.maxSpeed() * Math.min(1.0, 0.2 + dist / (Math.max(1.0, b.arrive) * 7.0));
        if (cl != Steering.Clear.FREE) {
            double alt = Steering.sweepFly(c, yaw, look);
            if (Double.isNaN(alt)) {
                // nothing clear in any direction at this height: stop and climb over it
                return new Steer((float) yaw, 0, vmax, false, false, false, true, "climbing over an obstacle");
            }
            b.avoidYaw = alt;
            b.avoidUntil = c.tick() + p.avoidHold();
            useYaw = alt;
            avoiding = true;
            speed *= 0.6;
        }
        // do not race ahead while far below the altitude the route needs
        if (terrain != Integer.MIN_VALUE && pos.y < terrain + 2 && dist >= b.arrive * 3) speed *= 0.2;

        double wrapped = MathHelper.wrapDegrees((float) useYaw);
        return new Steer((float) wrapped, speed, vy, false, false, false, false, avoiding ? "avoiding" : "cruise y=" + (int) want);
    }
}
