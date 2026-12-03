package dev.vexmount.mount;

import com.google.gson.JsonObject;

/** Persistent per-mount customization choices. Null means "not set / vanilla". */
public final class Appearance {
    public String armor;       // leather | iron | gold | diamond | copper
    public String coat;        // horse coat color
    public String marking;     // horse marking
    public String leatherDye;  // dye color applied to leather horse armor
    public String harness;     // happy ghast harness color

    public boolean isEmpty() {
        return armor == null && coat == null && marking == null && leatherDye == null && harness == null;
    }

    public JsonObject toJson() {
        JsonObject o = new JsonObject();
        if (armor != null) o.addProperty("armor", armor);
        if (coat != null) o.addProperty("coat", coat);
        if (marking != null) o.addProperty("marking", marking);
        if (leatherDye != null) o.addProperty("leatherDye", leatherDye);
        if (harness != null) o.addProperty("harness", harness);
        return o;
    }

    public static Appearance fromJson(JsonObject o) {
        Appearance a = new Appearance();
        if (o == null) return a;
        a.armor = str(o, "armor");
        a.coat = str(o, "coat");
        a.marking = str(o, "marking");
        a.leatherDye = str(o, "leatherDye");
        a.harness = str(o, "harness");
        return a;
    }

    private static String str(JsonObject o, String k) {
        return o.has(k) && !o.get(k).isJsonNull() ? o.get(k).getAsString() : null;
    }
}
