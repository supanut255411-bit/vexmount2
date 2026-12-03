package dev.vexmount.mount;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.vexmount.ai.MountBrain;
import net.minecraft.entity.Entity;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * One mount VexMount manages. Persistent fields go to disk; runtime fields (brain, cached entity,
 * state) never do, so no AI decision or path is ever saved. Seat 1 = index 0 = pilot/driver seat.
 */
public final class ManagedMount {
    // persistent
    private final String id;
    private final UUID entityUuid;
    private final Identifier typeId;
    private int capacity;
    private List<String> passengers = new ArrayList<>();
    private Identifier dimension;
    private int lastX, lastY, lastZ;
    private Appearance appearance = new Appearance();

    // runtime only
    private boolean loaded = true;
    private int missCount;
    private String lastPilot;
    private VehicleState vehicleState = VehicleState.UNASSIGNED;
    private MountBrain brain;
    private Entity entityRef;
    private String lastError = "";
    private boolean appearanceChecked;
    private final Map<String, SeatReservation> reservations = new HashMap<>();

    public ManagedMount(String id, UUID entityUuid, Identifier typeId, int capacity,
                        Identifier dimension, int x, int y, int z) {
        this.id = id;
        this.entityUuid = entityUuid;
        this.typeId = typeId;
        this.capacity = capacity;
        this.dimension = dimension;
        this.lastX = x;
        this.lastY = y;
        this.lastZ = z;
    }

    public String id() { return id; }
    public UUID entityUuid() { return entityUuid; }
    public Identifier typeId() { return typeId; }
    public int capacity() { return capacity; }
    public void setCapacity(int capacity) { this.capacity = capacity; }
    public List<String> passengers() { return passengers; }
    public void setPassengers(List<String> p) { this.passengers = new ArrayList<>(p); }
    public Identifier dimension() { return dimension; }
    public int lastX() { return lastX; }
    public int lastY() { return lastY; }
    public int lastZ() { return lastZ; }
    public Appearance appearance() { return appearance; }
    public void setAppearance(Appearance a) { this.appearance = a == null ? new Appearance() : a; }

    public void setLocation(Identifier dim, int x, int y, int z) {
        this.dimension = dim;
        this.lastX = x;
        this.lastY = y;
        this.lastZ = z;
    }

    public boolean loaded() { return loaded; }
    public void setLoaded(boolean loaded) { this.loaded = loaded; }
    public int missCount() { return missCount; }
    public void setMissCount(int n) { this.missCount = n; }
    public String lastPilot() { return lastPilot; }
    public void setLastPilot(String p) { this.lastPilot = p; }
    public VehicleState vehicleState() { return vehicleState; }
    public void setVehicleState(VehicleState s) { this.vehicleState = s; }
    public String lastError() { return lastError; }
    public void setLastError(String e) { this.lastError = e == null ? "" : e; }
    public boolean appearanceChecked() { return appearanceChecked; }
    public void setAppearanceChecked(boolean b) { this.appearanceChecked = b; }

    public Map<String, SeatReservation> reservations() { return reservations; }

    /** Someone is aboard, or a seat is being held for a rider who is coming back. */
    public boolean occupied() { return !passengers.isEmpty() || !reservations.isEmpty(); }

    public int reservedSeatsExcept(String bot) {
        int n = 0;
        for (String k : reservations.keySet()) if (!k.equalsIgnoreCase(bot)) n++;
        return n;
    }

    public Entity entityRef() { return entityRef; }
    public void setEntityRef(Entity e) { this.entityRef = e; }

    public MountBrain brain() {
        if (brain == null) brain = new MountBrain();
        return brain;
    }

    public String pilot() { return passengers.isEmpty() ? null : passengers.get(0); }
    public boolean isHappyGhast() { return "happy_ghast".equals(typeId.getPath()); }

    public JsonObject toJson(boolean withAppearance) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("entity", entityUuid.toString());
        o.addProperty("type", typeId.toString());
        o.addProperty("capacity", capacity);
        o.addProperty("dimension", dimension.toString());
        o.addProperty("x", lastX);
        o.addProperty("y", lastY);
        o.addProperty("z", lastZ);
        JsonArray arr = new JsonArray();
        for (String p : passengers) arr.add(p);
        o.add("passengers", arr);
        if (withAppearance && !appearance.isEmpty()) o.add("appearance", appearance.toJson());
        return o;
    }

    /** @throws IllegalArgumentException when the entry is malformed */
    public static ManagedMount fromJson(JsonObject o) {
        try {
            String id = o.get("id").getAsString();
            UUID uuid = UUID.fromString(o.get("entity").getAsString());
            Identifier type = Identifier.tryParse(o.get("type").getAsString());
            Identifier dim = Identifier.tryParse(o.get("dimension").getAsString());
            if (id.isBlank() || type == null || dim == null) throw new IllegalArgumentException("bad id/type/dimension");
            ManagedMount m = new ManagedMount(id, uuid, type, o.get("capacity").getAsInt(), dim,
                    o.get("x").getAsInt(), o.get("y").getAsInt(), o.get("z").getAsInt());
            List<String> seen = new ArrayList<>();
            for (JsonElement e : o.getAsJsonArray("passengers")) {
                String name = e.getAsString();
                boolean dup = false;
                for (String s : seen) if (s.equalsIgnoreCase(name)) dup = true;
                if (!dup) seen.add(name);
            }
            m.setPassengers(seen);
            if (o.has("appearance") && o.get("appearance").isJsonObject()) {
                m.setAppearance(Appearance.fromJson(o.getAsJsonObject("appearance")));
            }
            return m;
        } catch (RuntimeException e) {
            throw new IllegalArgumentException("malformed mount entry: " + e.getMessage(), e);
        }
    }
}
