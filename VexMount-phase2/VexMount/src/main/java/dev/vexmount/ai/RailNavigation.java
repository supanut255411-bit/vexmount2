package dev.vexmount.ai;

import net.minecraft.block.AbstractRailBlock;
import net.minecraft.block.BlockState;
import net.minecraft.block.PoweredRailBlock;
import net.minecraft.block.enums.RailShape;
import net.minecraft.entity.Entity;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.World;

/**
 * Minecarts. Never uses ground navigation: it reads the rail block under the cart, takes the exit of
 * that rail shape that leads toward the goal (never reversing while moving), brakes to a stop near
 * the goal and reports invalid or unpowered track instead of pushing blindly.
 * The returned yaw is the travel direction; the driver turns it into a velocity along the rail.
 */
public final class RailNavigation implements MountNavigation {

    @Override
    public Steer step(NavContext c) {
        MountBrain b = c.brain();
        Entity m = c.mount();
        World w = m.getEntityWorld();
        var p = c.profile();
        Vec3d pos = Steering.pos(m);
        Vec3d goal = b.goal;
        double dist = Steering.horizontal(pos, goal);

        if (dist <= b.arrive) {
            if (!b.arrived) {
                b.arrived = true;
                b.arrivedTick = c.tick();
            }
            return Steer.arrivedAt("stopped near goal");
        }
        b.arrived = false;

        BlockPos bp = m.getBlockPos();
        BlockState st = w.getBlockState(bp);
        if (!(st.getBlock() instanceof AbstractRailBlock)) {
            bp = bp.down();
            st = w.getBlockState(bp);
        }
        if (!(st.getBlock() instanceof AbstractRailBlock rail)) {
            return Steer.fail("the cart is not on a rail");
        }
        RailShape shape = st.get(rail.getShapeProperty());
        int[][] exits = exitsOf(shape);

        Vec3d v = m.getVelocity();
        double hv = Math.sqrt(v.x * v.x + v.z * v.z);
        int[] best = null;
        double bestDist = Double.MAX_VALUE;
        for (int[] e : exits) {
            if (hv > 0.03 && (v.x * e[0] + v.z * e[1]) < 0) continue; // do not reverse while moving
            double nx = bp.getX() + 0.5 + e[0], nz = bp.getZ() + 0.5 + e[1];
            double dd = Math.sqrt((goal.x - nx) * (goal.x - nx) + (goal.z - nz) * (goal.z - nz));
            if (dd < bestDist) {
                bestDist = dd;
                best = e;
            }
        }
        if (best == null) return Steer.boxedIn(m.getYaw(), "dead end");

        String note = "rail " + shape.asString();
        if (st.getBlock() instanceof PoweredRailBlock && !st.get(PoweredRailBlock.POWERED) && hv < 0.02) {
            note = "unpowered rail, the cart may stall";
        }
        float yaw = (float) (MathHelper.atan2(-best[0], best[1]) * (180.0 / Math.PI));
        double speed = p.maxSpeed() * Math.min(1.0, 0.3 + dist / 12.0);
        return new Steer(yaw, speed, 0, false, false, false, false, note);
    }

    private static int[][] exitsOf(RailShape s) {
        int[] n = {0, -1}, so = {0, 1}, e = {1, 0}, wst = {-1, 0};
        return switch (s) {
            case NORTH_SOUTH, ASCENDING_NORTH, ASCENDING_SOUTH -> new int[][]{n, so};
            case EAST_WEST, ASCENDING_EAST, ASCENDING_WEST -> new int[][]{e, wst};
            case SOUTH_EAST -> new int[][]{so, e};
            case SOUTH_WEST -> new int[][]{so, wst};
            case NORTH_WEST -> new int[][]{n, wst};
            case NORTH_EAST -> new int[][]{n, e};
        };
    }
}
