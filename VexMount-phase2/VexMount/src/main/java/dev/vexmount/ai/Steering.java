package dev.vexmount.ai;

import dev.vexmount.mount.MountProfile;
import net.minecraft.block.BlockState;
import net.minecraft.entity.Entity;
import net.minecraft.fluid.FluidState;
import net.minecraft.registry.tag.FluidTags;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Box;
import net.minecraft.util.math.MathHelper;
import net.minecraft.util.math.Vec3d;
import net.minecraft.world.Heightmap;
import net.minecraft.world.World;

/**
 * Shared geometry: forward probes (predictive obstacle detection), heading sweeps (curved avoidance
 * around what the probe found), surface and terrain lookups. The probes use the entity's real
 * bounding box, so wide mounts need wider gaps.
 */
public final class Steering {
    public enum Clear { FREE, STEP, BLOCKED }

    private static final double[] OFFSETS = {0, 20, 40, 60, 90, 120, 150};
    private static int pathBudget;

    private Steering() {}

    public static void resetPathBudget(int n) { pathBudget = n; }

    public static boolean takePath() {
        if (pathBudget <= 0) return false;
        pathBudget--;
        return true;
    }

    // ---------------------------------------------------------------- basic math

    public static Vec3d pos(Entity e) { return new Vec3d(e.getX(), e.getY(), e.getZ()); }

    public static double horizontal(Vec3d a, Vec3d b) {
        double dx = b.x - a.x, dz = b.z - a.z;
        return Math.sqrt(dx * dx + dz * dz);
    }

    public static float yawTo(Vec3d from, Vec3d to) {
        return (float) (MathHelper.atan2(-(to.x - from.x), to.z - from.z) * (180.0 / Math.PI));
    }

    public static Vec3d dir(double yawDeg) {
        double r = Math.toRadians(yawDeg);
        return new Vec3d(-Math.sin(r), 0, Math.cos(r));
    }

    public static float approachAngle(float current, float target, float maxStep) {
        float diff = MathHelper.wrapDegrees(target - current);
        if (diff > maxStep) diff = maxStep;
        if (diff < -maxStep) diff = -maxStep;
        return current + diff;
    }

    public static double clamp(double v, double lo, double hi) { return Math.max(lo, Math.min(hi, v)); }

    // ---------------------------------------------------------------- ground

    public static Clear groundClear(NavContext c, double yaw, double look) {
        Entity m = c.mount();
        World w = m.getEntityWorld();
        Vec3d d = dir(yaw);
        Box base = m.getBoundingBox();
        boolean lavaWalker = c.profile().surface() == MountProfile.Surface.LAVA;
        for (double s = 0.7; s <= look + 1e-6; s += 0.7) {
            Box moved = base.offset(d.x * s, 0, d.z * s);
            Vec3d pt = new Vec3d(m.getX() + d.x * s, m.getY(), m.getZ() + d.z * s);
            if (hazard(w, pt, lavaWalker)) return Clear.BLOCKED;
            if (!w.isSpaceEmpty(m, moved)) {
                if (w.isSpaceEmpty(m, moved.offset(0, 1.05, 0)) && w.isSpaceEmpty(m, base.offset(0, 1.05, 0))) return Clear.STEP;
                return Clear.BLOCKED;
            }
            if (!supported(w, m, moved, pt, lavaWalker)) return Clear.BLOCKED;
        }
        return Clear.FREE;
    }

    public static double sweepGround(NavContext c, double yaw, double look, boolean allowStep) {
        for (double off : OFFSETS) {
            for (int sign = 1; sign >= -1; sign -= 2) {
                if (off == 0 && sign == -1) continue;
                double y = yaw + sign * off;
                Clear cl = groundClear(c, y, look);
                if (cl == Clear.FREE || (allowStep && cl == Clear.STEP)) return y;
            }
        }
        return Double.NaN;
    }

    private static boolean hazard(World w, Vec3d pt, boolean lavaWalker) {
        BlockPos feet = BlockPos.ofFloored(pt.x, pt.y + 0.1, pt.z);
        FluidState f = w.getFluidState(feet);
        FluidState below = w.getFluidState(feet.down());
        if (!lavaWalker && (f.isIn(FluidTags.LAVA) || below.isIn(FluidTags.LAVA))) return true;
        if (lavaWalker && f.isIn(FluidTags.WATER)) return true;
        return !lavaWalker && f.isIn(FluidTags.WATER) && w.getFluidState(feet.up()).isIn(FluidTags.WATER);
    }

    private static boolean supported(World w, Entity m, Box moved, Vec3d pt, boolean lavaWalker) {
        if (!w.isSpaceEmpty(m, moved.offset(0, -3.01, 0))) return true;
        if (lavaWalker) {
            for (int dy = 0; dy <= 2; dy++) {
                if (w.getFluidState(BlockPos.ofFloored(pt.x, pt.y - 0.5 - dy, pt.z)).isIn(FluidTags.LAVA)) return true;
            }
        }
        return false;
    }

    // ---------------------------------------------------------------- water

    public static boolean waterAt(World w, double x, double y, double z) {
        return w.getFluidState(BlockPos.ofFloored(x, y - 0.35, z)).isIn(FluidTags.WATER);
    }

    public static Clear waterClear(NavContext c, double yaw, double look) {
        Entity m = c.mount();
        World w = m.getEntityWorld();
        Vec3d d = dir(yaw);
        Box base = m.getBoundingBox();
        for (double s = 1.0; s <= look + 1e-6; s += 1.0) {
            double x = m.getX() + d.x * s, z = m.getZ() + d.z * s;
            if (!waterAt(w, x, m.getY(), z)) return Clear.BLOCKED;
            if (!w.isSpaceEmpty(m, base.offset(d.x * s, 0.15, d.z * s))) return Clear.BLOCKED;
        }
        return Clear.FREE;
    }

    public static double sweepWater(NavContext c, double yaw, double look) {
        for (double off : OFFSETS) {
            for (int sign = 1; sign >= -1; sign -= 2) {
                if (off == 0 && sign == -1) continue;
                double y = yaw + sign * off;
                if (waterClear(c, y, look) == Clear.FREE) return y;
            }
        }
        return Double.NaN;
    }

    /** Top of the fluid column at (x,z) near y, or NaN if there is none. */
    public static double surfaceY(World w, double x, double y, double z, MountProfile.Surface surface) {
        var tag = surface == MountProfile.Surface.LAVA ? FluidTags.LAVA : FluidTags.WATER;
        int bx = MathHelper.floor(x), bz = MathHelper.floor(z);
        int top = MathHelper.floor(y) + 2;
        for (int by = top; by >= top - 6; by--) {
            BlockPos p = new BlockPos(bx, by, bz);
            FluidState fs = w.getFluidState(p);
            if (fs.isIn(tag) && !w.getFluidState(p.up()).isIn(tag)) {
                return by + fs.getHeight(w, p);
            }
        }
        return Double.NaN;
    }

    // ---------------------------------------------------------------- air

    public static Clear flyClear(NavContext c, double yaw, double look) {
        Entity m = c.mount();
        World w = m.getEntityWorld();
        Vec3d d = dir(yaw);
        Box base = m.getBoundingBox();
        for (double s = 1.0; s <= look + 1e-6; s += 1.0) {
            if (!w.isSpaceEmpty(m, base.offset(d.x * s, 0, d.z * s))) return Clear.BLOCKED;
        }
        return Clear.FREE;
    }

    public static double sweepFly(NavContext c, double yaw, double look) {
        for (double off : OFFSETS) {
            for (int sign = 1; sign >= -1; sign -= 2) {
                if (off == 0 && sign == -1) continue;
                double y = yaw + sign * off;
                if (flyClear(c, y, look) == Clear.FREE) return y;
            }
        }
        return Double.NaN;
    }

    /** Highest solid/building surface at (x,z), or Integer.MIN_VALUE when that chunk is not loaded. */
    public static int terrainTop(World w, double x, double z) {
        int bx = MathHelper.floor(x), bz = MathHelper.floor(z);
        if (!w.isChunkLoaded(bx >> 4, bz >> 4)) return Integer.MIN_VALUE;
        return w.getTopY(Heightmap.Type.MOTION_BLOCKING, bx, bz);
    }

    public static boolean isSolidBelow(World w, Entity e, double maxDrop) {
        BlockPos p = e.getBlockPos();
        for (int i = 0; i <= maxDrop; i++) {
            BlockState s = w.getBlockState(p.down(i));
            if (!s.isAir() && w.getFluidState(p.down(i)).isEmpty()) return true;
        }
        return false;
    }
}
