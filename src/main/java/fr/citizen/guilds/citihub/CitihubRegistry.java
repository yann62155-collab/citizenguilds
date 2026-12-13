package fr.citizen.guilds.citihub;

import fr.citizen.guilds.CitizenGuilds;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Rarity;
import net.minecraft.world.level.block.SoundType;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Citihub et Citizen Pilleur. Aucune recette vanilla : ils ne se fabriquent qu'a l'etabli de menuiserie (Citizen Menuiserie). */
public final class CitihubRegistry {
    public static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(CitizenGuilds.MOD_ID);
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(CitizenGuilds.MOD_ID);
    public static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, CitizenGuilds.MOD_ID);

    public static final DeferredBlock<CitihubBlock> CITIHUB = BLOCKS.register("citihub",
            () -> new CitihubBlock(BlockBehaviour.Properties.of().mapColor(MapColor.GOLD)
                    .strength(6.0F, 3600000.0F).sound(SoundType.LODESTONE).lightLevel(s -> 10)));

    public static final DeferredItem<BlockItem> CITIHUB_ITEM = ITEMS.register("citihub",
            () -> new BlockItem(CITIHUB.get(), new Item.Properties().stacksTo(1).rarity(Rarity.EPIC)));

    public static final DeferredBlock<PilleurBlock> PILLEUR = BLOCKS.register("citizenpilleur",
            () -> new PilleurBlock(BlockBehaviour.Properties.of().mapColor(MapColor.COLOR_PURPLE)
                    .strength(25.0F, 1200.0F).sound(SoundType.LODESTONE).lightLevel(s -> 7).noLootTable()));

    public static final DeferredItem<BlockItem> PILLEUR_ITEM = ITEMS.register("citizenpilleur",
            () -> new BlockItem(PILLEUR.get(), new Item.Properties().stacksTo(16).rarity(Rarity.RARE)));

    @SuppressWarnings("DataFlowIssue")
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<CitihubBlockEntity>> CITIHUB_BE =
            BLOCK_ENTITIES.register("citihub", () -> BlockEntityType.Builder.of(CitihubBlockEntity::new, CITIHUB.get()).build(null));

    private CitihubRegistry() { }

    public static void register(IEventBus modBus) {
        BLOCKS.register(modBus);
        ITEMS.register(modBus);
        BLOCK_ENTITIES.register(modBus);
    }
}
