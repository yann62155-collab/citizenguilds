package fr.citizen.guilds.citihub;

import com.mojang.brigadier.exceptions.CommandSyntaxException;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;

import java.util.*;

/** Passage du plan (texte) au monde Minecraft : etats de blocs, objets necessaires, rotation, terrain naturel. */
public final class CitihubWorld {
    public record Resolved(BasePlan plan, BlockState[] states, String[] items, Map<String, Integer> totals) { }

    private static final Map<BaseType, Resolved> CACHE = new EnumMap<>(BaseType.class);

    private CitihubWorld() { }

    public static synchronized Resolved resolve(BaseType type) {
        return CACHE.computeIfAbsent(type, t -> {
            BasePlan plan = BasePlans.get(t);
            int n = plan.size();
            BlockState[] states = new BlockState[n];
            String[] items = new String[n];
            Map<String, Integer> totals = new LinkedHashMap<>();
            Map<String, BlockState> parsed = new HashMap<>();
            for (int i = 0; i < n; i++) {
                String b = plan.placements().get(i).block();
                BlockState st = parsed.computeIfAbsent(b, CitihubWorld::parse);
                states[i] = st;
                Item item = st.getBlock().asItem();
                ResourceLocation id = BuiltInRegistries.ITEM.getKey(item);
                items[i] = id.toString();
                totals.merge(items[i], 1, Integer::sum);
            }
            return new Resolved(plan, states, items, totals);
        });
    }

    private static BlockState parse(String s) {
        try {
            return BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK.asLookup(), s, false).blockState();
        } catch (CommandSyntaxException e) {
            throw new IllegalStateException("Bloc invalide dans un plan de base : " + s, e);
        }
    }

    /** Rotation pour que l'entree (plan : +Z) regarde vers la ou se tenait le joueur. */
    static Rotation rotationFor(net.minecraft.core.Direction entrance) {
        return switch (entrance) {
            case WEST -> Rotation.CLOCKWISE_90;
            case NORTH -> Rotation.CLOCKWISE_180;
            case EAST -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        };
    }

    static BlockPos worldPos(BlockPos origin, int x, int y, int z, Rotation r) {
        return origin.offset(new BlockPos(x, y, z).rotate(r));
    }

    /** Terrain « naturel » : peut etre degage ou remplace sans abimer une construction de joueur. */
    static boolean natural(BlockState s) {
        if (s.isAir() || s.canBeReplaced()) return true;
        if (s.getBlock() instanceof LiquidBlock) return true;
        return s.is(BlockTags.LEAVES) || s.is(BlockTags.LOGS) || s.is(BlockTags.DIRT) || s.is(BlockTags.SAND)
                || s.is(BlockTags.BASE_STONE_OVERWORLD) || s.is(BlockTags.SWORD_EFFICIENT) || s.is(BlockTags.FLOWERS)
                || s.is(BlockTags.SAPLINGS) || s.is(BlockTags.SNOW) || s.is(BlockTags.ICE) || s.is(BlockTags.TERRACOTTA)
                || s.is(BlockTags.STONE_ORE_REPLACEABLES) || s.is(BlockTags.COAL_ORES) || s.is(BlockTags.IRON_ORES)
                || s.is(BlockTags.COPPER_ORES) || s.is(Blocks.GRAVEL) || s.is(Blocks.CLAY) || s.is(Blocks.CACTUS)
                || s.is(Blocks.SUGAR_CANE) || s.is(Blocks.BAMBOO) || s.is(Blocks.PUMPKIN) || s.is(Blocks.MELON)
                || s.is(Blocks.MOSS_BLOCK) || s.is(Blocks.MUD) || s.is(Blocks.SANDSTONE) || s.is(Blocks.RED_SANDSTONE)
                || s.is(Blocks.BEE_NEST) || s.is(Blocks.MUSHROOM_STEM) || s.is(Blocks.RED_MUSHROOM_BLOCK) || s.is(Blocks.BROWN_MUSHROOM_BLOCK);
    }
}
