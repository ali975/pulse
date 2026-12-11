package dev.pulse.test.entity;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;

public final class EntityTest implements ModInitializer {
    public static final Identifier ID = Identifier.fromNamespaceAndPath("pulse_entitytest", "cube_critter");
    public static EntityType<CubeCritter> CUBE_CRITTER;

    @Override
    public void onInitialize() {
        ResourceKey<EntityType<?>> key = ResourceKey.create(Registries.ENTITY_TYPE, ID);
        CUBE_CRITTER = Registry.register(BuiltInRegistries.ENTITY_TYPE, key,
                EntityType.Builder.of(CubeCritter::new, MobCategory.CREATURE).sized(0.8F, 0.8F).eyeHeight(0.6F).build(key));
        FabricDefaultAttributeRegistry.register(CUBE_CRITTER, CubeCritter.createAttributes());

        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> server.execute(() -> {
            ServerPlayer player = handler.player;
            ServerLevel level = player.level();
            CubeCritter critter = CUBE_CRITTER.create(level, EntitySpawnReason.COMMAND);
            if (critter == null) return;
            BlockPos at = player.blockPosition().south(3).east(2);
            critter.snapTo(at.getX() + 0.5, at.getY(), at.getZ() + 0.5, 160.0F, 0.0F);
            critter.setNoAi(true);
            critter.setYBodyRot(160.0F);
            critter.setYHeadRot(160.0F);
            level.addFreshEntity(critter);
        }));
        System.setProperty("pulsetest.entity.registered", String.valueOf(BuiltInRegistries.ENTITY_TYPE.containsKey(ID)));
    }
}
