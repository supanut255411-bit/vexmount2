package dev.vexmount.mount;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.WorldSavePath;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** Saves/loads managed mounts and team formations as JSON in {@code <world>/vexmount/mounts.json}. Durable data only. */
public final class MountPersistence {
    public static final int FORMAT_VERSION = 2;

    public record Snapshot(int nextId, int happyGhastDefaultCapacity, List<ManagedMount> mounts, int skipped,
                           JsonArray formations, boolean withAppearance) {}

    private MountPersistence() {}

    public static Path file(MinecraftServer server) {
        return server.getSavePath(WorldSavePath.ROOT).resolve("vexmount").resolve("mounts.json");
    }

    public static Snapshot read(Path file, int defaultGhastCapacity) throws IOException {
        if (!Files.exists(file)) return new Snapshot(1, defaultGhastCapacity, new ArrayList<>(), 0, new JsonArray(), true);
        JsonObject root = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
        int nextId = root.has("nextId") ? root.get("nextId").getAsInt() : 1;
        int ghastCap = root.has("happyGhastDefaultCapacity") ? root.get("happyGhastDefaultCapacity").getAsInt() : defaultGhastCapacity;
        List<ManagedMount> out = new ArrayList<>();
        int skipped = 0;
        if (root.has("mounts")) {
            for (JsonElement e : root.getAsJsonArray("mounts")) {
                try {
                    out.add(ManagedMount.fromJson(e.getAsJsonObject()));
                } catch (RuntimeException ex) {
                    skipped++;
                }
            }
        }
        JsonArray formations = root.has("formations") ? root.getAsJsonArray("formations") : new JsonArray();
        return new Snapshot(nextId, ghastCap, out, skipped, formations, true);
    }

    public static void write(Path file, Snapshot s) throws IOException {
        JsonObject root = new JsonObject();
        root.addProperty("version", FORMAT_VERSION);
        root.addProperty("nextId", s.nextId());
        root.addProperty("happyGhastDefaultCapacity", s.happyGhastDefaultCapacity());
        JsonArray arr = new JsonArray();
        for (ManagedMount m : s.mounts()) arr.add(m.toJson(s.withAppearance()));
        root.add("mounts", arr);
        root.add("formations", s.formations());

        Files.createDirectories(file.getParent());
        Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
        Files.writeString(tmp, new GsonBuilder().setPrettyPrinting().create().toJson(root), StandardCharsets.UTF_8);
        try {
            Files.move(tmp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } catch (AtomicMoveNotSupportedException e) {
            Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
        }
    }
}
