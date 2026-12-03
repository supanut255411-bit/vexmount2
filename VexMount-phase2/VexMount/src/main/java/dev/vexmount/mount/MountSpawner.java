package dev.vexmount.mount;

import dev.vexmount.VexMountInitializer;
import dev.vexmount.config.VexMountConfig;
import net.minecraft.entity.Entity;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.EquipmentSlot;
import net.minecraft.entity.LivingEntity;
import net.minecraft.entity.SpawnReason;
import net.minecraft.entity.attribute.EntityAttributeInstance;
import net.minecraft.entity.attribute.EntityAttributes;
import net.minecraft.entity.mob.MobEntity;
import net.minecraft.entity.passive.AbstractHorseEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.item.Items;
import net.minecraft.registry.Registries;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.Vec3d;

/**
 * Creates a mount entity and makes it rideable: tame + saddle for steerable animals, harness for Happy
 * Ghast, configured health/jump for the horse family, and persistence so it never despawns.
 */
public final class MountSpawner {
    private MountSpawner() {}

    /** @return the spawned entity, or null if Minecraft could not create or add it */
    public static Entity spawn(ServerWorld world, MountCapability cap, Vec3d pos, float yaw) {
        EntityType<?> type = Registries.ENTITY_TYPE.get(cap.entityId());
        Entity entity = type.create(world, SpawnReason.COMMAND);
        if (entity == null) return null;
        entity.setPosition(pos.x, pos.y, pos.z);
        entity.setYaw(yaw);
        prepare(entity, cap);
        return world.spawnEntity(entity) ? entity : null;
    }

    public static void prepare(Entity entity, MountCapability cap) {
        if (entity instanceof MobEntity mob) mob.setPersistent(); // a managed mount must never despawn
        if (entity instanceof AbstractHorseEntity horse) {
            horse.setTame(true); // untamed horses throw their rider
        }
        if (entity instanceof LivingEntity living) {
            if (MountRegistry.isHorseFamily(cap.shortName())) applyHorseSettings(living);
            if (cap.requiresSaddle() && living.getEquippedStack(EquipmentSlot.SADDLE).isEmpty()) {
                living.equipStack(EquipmentSlot.SADDLE, new ItemStack(Items.SADDLE));
            }
            if (cap.requiresHarness() && living.getEquippedStack(EquipmentSlot.BODY).isEmpty()) {
                Identifier harness = Identifier.of("minecraft", "white_harness");
                if (Registries.ITEM.containsId(harness)) {
                    living.equipStack(EquipmentSlot.BODY, new ItemStack(Registries.ITEM.get(harness)));
                } else {
                    VexMountInitializer.LOG.warn("[VexMount] Item {} not found; the {} will have no harness and cannot be ridden.", harness, cap.shortName());
                }
            }
        }
    }

    private static void applyHorseSettings(LivingEntity living) {
        VexMountConfig.HorseSettings h = VexMountConfig.get().horse;
        EntityAttributeInstance hp = living.getAttributeInstance(EntityAttributes.MAX_HEALTH);
        if (hp != null) {
            hp.setBaseValue(h.maxHealth);
            living.setHealth((float) h.maxHealth);
        }
        EntityAttributeInstance jump = living.getAttributeInstance(EntityAttributes.JUMP_STRENGTH);
        if (jump != null) jump.setBaseValue(h.jumpStrength);
    }
}
