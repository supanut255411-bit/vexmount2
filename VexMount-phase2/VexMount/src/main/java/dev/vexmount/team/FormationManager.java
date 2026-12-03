package dev.vexmount.team;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.vexmount.ai.Steering;
import dev.vexmount.config.VexMountConfig;
import net.minecraft.util.math.Vec3d;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Formation state per team and the slot geometry. Slots are offsets in a frame where +z is forward and
 * +x is to the right of the formation heading; each mount gets its own slot and navigates to it
 * independently. Spacing is added to the widest mount's width so large mounts get clearance.
 */
public final class FormationManager {
    public enum Type {
        LINE, COLUMN, DOUBLE_COLUMN, CIRCLE, SQUARE, WEDGE, DIAMOND, SPREAD, DEFENSIVE, LOOSE, CUSTOM;

        public String id() { return name().toLowerCase(Locale.ROOT); }

        public static Type parse(String s) {
            if (s == null) return null;
            for (Type t : values()) if (t.id().equals(s.toLowerCase(Locale.ROOT))) return t;
            return null;
        }
    }

    public static final class State {
        public Type type = Type.LOOSE;
        public double spacing = 6.0;
        public int rotation;                       // degrees, multiples of 90 via "rotate"
        public List<double[]> custom = new ArrayList<>();
    }

    private final Map<String, State> states = new HashMap<>();

    public State get(String team) {
        return states.computeIfAbsent(team.toLowerCase(Locale.ROOT), k -> {
            State s = new State();
            s.spacing = VexMountConfig.get().defaultFormationSpacing;
            return s;
        });
    }

    public void reset(String team) { states.remove(team.toLowerCase(Locale.ROOT)); }

    public static List<String> typeNames() {
        List<String> out = new ArrayList<>();
        for (Type t : Type.values()) out.add(t.id());
        return out;
    }

    // ---------------------------------------------------------------- geometry

    /** Local offsets (x = right, z = forward) for n slots. */
    public static List<double[]> offsets(State st, int n, double extraWidth) {
        double s = st.spacing + extraWidth;
        List<double[]> out = new ArrayList<>(n);
        switch (st.type) {
            case LINE -> { for (int i = 0; i < n; i++) out.add(new double[]{(i - (n - 1) / 2.0) * s, 0}); }
            case COLUMN -> { for (int i = 0; i < n; i++) out.add(new double[]{0, -i * s}); }
            case DOUBLE_COLUMN -> { for (int i = 0; i < n; i++) out.add(new double[]{(i % 2 == 0 ? -s / 2 : s / 2), -(i / 2) * s}); }
            case CIRCLE -> {
                double r = Math.max(s, s * n / (2 * Math.PI));
                for (int i = 0; i < n; i++) {
                    double a = 2 * Math.PI * i / Math.max(1, n);
                    out.add(new double[]{r * Math.sin(a), r * Math.cos(a)});
                }
            }
            case SQUARE -> {
                int k = Math.max(1, (int) Math.ceil(n / 4.0));
                double half = k * s / 2;
                for (int i = 0; i < n; i++) {
                    int side = Math.min(i / k, 3);
                    int idx = i - side * k;
                    switch (side) {
                        case 0 -> out.add(new double[]{-half + idx * s, half});
                        case 1 -> out.add(new double[]{half, half - idx * s});
                        case 2 -> out.add(new double[]{half - idx * s, -half});
                        default -> out.add(new double[]{-half, -half + idx * s});
                    }
                }
            }
            case WEDGE -> {
                for (int i = 0; i < n; i++) {
                    if (i == 0) {
                        out.add(new double[]{0, 0});
                        continue;
                    }
                    int row = (i + 1) / 2;
                    int sign = i % 2 == 1 ? 1 : -1;
                    out.add(new double[]{sign * row * s, -row * s});
                }
            }
            case DIAMOND -> {
                double r = Math.max(s, s * n / 8.0);
                for (int i = 0; i < n; i++) {
                    double t = 4.0 * i / Math.max(1, n);
                    int side = (int) Math.floor(t);
                    double u = t - side;
                    switch (side) {
                        case 0 -> out.add(new double[]{r * u, r * (1 - u)});
                        case 1 -> out.add(new double[]{r * (1 - u), -r * u});
                        case 2 -> out.add(new double[]{-r * u, -r * (1 - u)});
                        default -> out.add(new double[]{-r * (1 - u), r * u});
                    }
                }
            }
            case SPREAD -> grid(out, n, s * 2, s * 0.25);
            case LOOSE -> grid(out, n, s * 1.5, s * 0.2);
            case DEFENSIVE -> {
                int outer = (int) Math.ceil(n * 0.6);
                double r1 = Math.max(s, s * outer / (2 * Math.PI));
                int inner = n - outer;
                for (int i = 0; i < outer; i++) {
                    double a = 2 * Math.PI * i / Math.max(1, outer);
                    out.add(new double[]{r1 * Math.sin(a), r1 * Math.cos(a)});
                }
                for (int i = 0; i < inner; i++) {
                    double a = 2 * Math.PI * i / Math.max(1, inner);
                    out.add(new double[]{r1 * 0.5 * Math.sin(a), r1 * 0.5 * Math.cos(a)});
                }
            }
            case CUSTOM -> {
                for (int i = 0; i < n; i++) {
                    if (i < st.custom.size()) out.add(st.custom.get(i));
                    else out.add(new double[]{0, -(i - st.custom.size() + 1) * s});
                }
            }
        }
        return out;
    }

    private static void grid(List<double[]> out, int n, double step, double jitter) {
        int cols = Math.max(1, (int) Math.ceil(Math.sqrt(n)));
        for (int i = 0; i < n; i++) {
            int c = i % cols, r = i / cols;
            double jx = ((i * 2654435761L) % 1000) / 1000.0 * 2 - 1;
            double jz = ((i * 40503L + 17) % 1000) / 1000.0 * 2 - 1;
            out.add(new double[]{(c - (cols - 1) / 2.0) * step + jx * jitter, -r * step + jz * jitter});
        }
    }

    public static Vec3d toWorld(Vec3d anchor, double[] off, double headingDeg) {
        Vec3d f = Steering.dir(headingDeg);
        Vec3d r = Steering.dir(headingDeg + 90);
        return new Vec3d(anchor.x + f.x * off[1] + r.x * off[0], anchor.y, anchor.z + f.z * off[1] + r.z * off[0]);
    }

    /** Offsets of the given world positions relative to their centroid, in the heading frame. */
    public static List<double[]> capture(List<Vec3d> positions, double headingDeg) {
        List<double[]> out = new ArrayList<>();
        if (positions.isEmpty()) return out;
        double cx = 0, cz = 0;
        for (Vec3d p : positions) {
            cx += p.x;
            cz += p.z;
        }
        cx /= positions.size();
        cz /= positions.size();
        Vec3d f = Steering.dir(headingDeg);
        Vec3d r = Steering.dir(headingDeg + 90);
        for (Vec3d p : positions) {
            double dx = p.x - cx, dz = p.z - cz;
            out.add(new double[]{dx * r.x + dz * r.z, dx * f.x + dz * f.z});
        }
        return out;
    }

    // ---------------------------------------------------------------- persistence

    public JsonArray toJson() {
        JsonArray arr = new JsonArray();
        for (Map.Entry<String, State> e : states.entrySet()) {
            JsonObject o = new JsonObject();
            State s = e.getValue();
            o.addProperty("team", e.getKey());
            o.addProperty("type", s.type.id());
            o.addProperty("spacing", s.spacing);
            o.addProperty("rotation", s.rotation);
            JsonArray c = new JsonArray();
            for (double[] d : s.custom) {
                JsonArray p = new JsonArray();
                p.add(d[0]);
                p.add(d[1]);
                c.add(p);
            }
            o.add("custom", c);
            arr.add(o);
        }
        return arr;
    }

    public void fromJson(JsonArray arr) {
        states.clear();
        if (arr == null) return;
        for (JsonElement el : arr) {
            try {
                JsonObject o = el.getAsJsonObject();
                State s = new State();
                Type t = Type.parse(o.get("type").getAsString());
                s.type = t == null ? Type.LOOSE : t;
                s.spacing = Math.max(2.0, Math.min(64.0, o.get("spacing").getAsDouble()));
                s.rotation = o.get("rotation").getAsInt();
                if (o.has("custom")) {
                    for (JsonElement ce : o.getAsJsonArray("custom")) {
                        JsonArray p = ce.getAsJsonArray();
                        s.custom.add(new double[]{p.get(0).getAsDouble(), p.get(1).getAsDouble()});
                    }
                }
                states.put(o.get("team").getAsString().toLowerCase(Locale.ROOT), s);
            } catch (RuntimeException ignored) {
                // skip a malformed entry, keep the rest
            }
        }
    }
}
