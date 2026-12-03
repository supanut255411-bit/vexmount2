package dev.vexmount.ai;

/** What a navigator wants this tick. Speed is horizontal blocks/tick; yaw in Minecraft degrees. */
public record Steer(float yaw, double speed, double vy, boolean jump,
                    boolean arrived, boolean failed, boolean blocked, String note) {

    public static Steer idle() { return new Steer(Float.NaN, 0, 0, false, false, false, false, ""); }

    public static Steer arrivedAt(String note) { return new Steer(Float.NaN, 0, 0, false, true, false, false, note); }

    public static Steer fail(String note) { return new Steer(Float.NaN, 0, 0, false, false, true, false, note); }

    public static Steer boxedIn(float yaw, String note) { return new Steer(yaw, 0, 0, false, false, false, true, note); }
}
