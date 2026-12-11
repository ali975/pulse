package dev.pulse.test.block;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;

public final class BlockTest implements ModInitializer {
    public static final Identifier ID = Identifier.fromNamespaceAndPath("pulse_blocktest", "glow_cube");
    public static Block GLOW_CUBE;
    public static Item GLOW_CUBE_ITEM;

    @Override
    public void onInitialize() {
        ResourceKey<Block> blockKey = ResourceKey.create(Registries.BLOCK, ID);
        GLOW_CUBE = Blocks.register(blockKey, Block::new, BlockBehaviour.Properties.of()
                .mapColor(MapColor.COLOR_CYAN).strength(0.6F).sound(SoundType.GLASS).lightLevel(state -> 15));

        ResourceKey<Item> itemKey = ResourceKey.create(Registries.ITEM, ID);
        GLOW_CUBE_ITEM = Registry.register(BuiltInRegistries.ITEM, itemKey,
                new BlockItem(GLOW_CUBE, new Item.Properties().setId(itemKey).useBlockDescriptionPrefix()));

        // On the server: build a small wall of the new block in front of every joining player.
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> server.execute(() -> {
            ServerPlayer player = handler.player;
            BlockPos base = player.blockPosition().south(4);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dy = 0; dy <= 1; dy++) {
                    player.level().setBlock(base.offset(dx, dy, 0), GLOW_CUBE.defaultBlockState(), Block.UPDATE_ALL, 512);
                }
            }
            player.getInventory().add(new ItemStack(GLOW_CUBE_ITEM, 16));
        }));
        System.setProperty("pulsetest.block.registered", String.valueOf(BuiltInRegistries.BLOCK.containsKey(ID)));
    }
}
