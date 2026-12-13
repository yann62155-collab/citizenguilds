package fr.citizen.guilds.citihub;

import fr.citizen.guilds.GuildSavedData;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.Containers;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;

import java.util.*;

/**
 * Etat d'un Citihub : guilde proprietaire, base choisie, materiaux deposes et avancement.
 * Construction : degagement du terrain naturel, puis pose bloc par bloc, couche par couche, avec les materiaux deposes.
 */
public class CitihubBlockEntity extends BlockEntity {
    public static final int PHASE_NONE = 0, PHASE_CLEARING = 1, PHASE_BUILDING = 2, PHASE_DONE = 3;
    private static final int BLOCKS_PER_TICK = 2;
    private static final int CLEAR_PER_TICK = 192;

    String guildId = "";
    String guildName = "";
    BaseType type;
    Rotation rotation = Rotation.NONE;
    int phase = PHASE_NONE;
    int clearCursor;
    int layerStart;
    BitSet placed = new BitSet();
    final Map<String, Integer> stock = new LinkedHashMap<>();
    /** Materiaux manquants pour terminer la couche en cours (pour l'affichage). */
    final Set<String> waitingFor = new LinkedHashSet<>();
    int previewTicks;
    BaseType previewType;
    private int ticks;

    public CitihubBlockEntity(BlockPos pos, BlockState state) {
        super(CitihubRegistry.CITIHUB_BE.get(), pos, state);
    }

    // ================================================================== cycle de vie

    void onPlaced(ServerPlayer player, ItemStack stack) {
        GuildSavedData data = GuildSavedData.get(player.getServer());
        GuildSavedData.Guild g = data.guildOf(player);
        String uuid = player.getUUID().toString();
        String refuse = null;
        if (g == null) refuse = "Vous devez appartenir à une guilde pour poser un Citihub.";
        else if (!g.canManage(uuid)) refuse = "Seuls le chef et les officiers de la guilde peuvent poser le Citihub.";
        else if (!g.citihub.isBlank()) refuse = "Votre guilde a déjà un Citihub (" + describe(g.citihub) + "). Une seule base par guilde.";
        if (refuse != null) {
            player.displayClientMessage(Component.literal(refuse).withStyle(ChatFormatting.RED), false);
            level.removeBlock(worldPosition, false);
            if (!player.isCreative()) player.getInventory().placeItemBackInInventory(new ItemStack(CitihubRegistry.CITIHUB_ITEM.get()));
            return;
        }
        guildId = g.id;
        guildName = g.name;
        Direction entrance = player.getDirection().getOpposite();
        rotation = CitihubWorld.rotationFor(entrance);
        g.citihub = level.dimension().location() + ";" + worldPosition.getX() + ";" + worldPosition.getY() + ";" + worldPosition.getZ();
        g.log(player.getGameProfile().getName() + " a posé le Citihub de la guilde.");
        data.setDirty();
        setChanged();
        syncClaim();
        player.displayClientMessage(Component.literal("Citihub posé pour la guilde " + g.name
                + ". Ouvrez-le (clic droit) pour choisir votre base. L'entrée fera face à cette direction.").withStyle(ChatFormatting.GOLD), false);
    }

    void onBroken() {
        if (level == null || level.isClientSide()) return;
        for (Map.Entry<String, Integer> e : stock.entrySet()) {
            Item item = item(e.getKey());
            int left = e.getValue();
            while (left > 0) {
                int n = Math.min(left, item.getDefaultMaxStackSize());
                Containers.dropItemStack(level, worldPosition.getX() + 0.5, worldPosition.getY() + 0.5, worldPosition.getZ() + 0.5, new ItemStack(item, n));
                left -= n;
            }
        }
        stock.clear();
        GuildSavedData.Guild g = guild();
        if (g != null && g.citihub.endsWith(";" + worldPosition.getX() + ";" + worldPosition.getY() + ";" + worldPosition.getZ())) {
            g.citihub = "";
            g.log("Le Citihub de la guilde a été retiré" + (phase == PHASE_DONE ? " (la base reste debout)." : "."));
            GuildSavedData.get(level.getServer()).setDirty();
        }
    }

    // ================================================================== acces

    GuildSavedData.Guild guild() {
        if (level == null || level.getServer() == null || guildId.isBlank()) return null;
        return GuildSavedData.get(level.getServer()).guild(guildId);
    }

    boolean isMember(ServerPlayer p) {
        GuildSavedData.Guild g = guild();
        return g != null && g.members.containsKey(p.getUUID().toString());
    }

    boolean canManage(ServerPlayer p) {
        GuildSavedData.Guild g = guild();
        return (g != null && g.canManage(p.getUUID().toString())) || p.hasPermissions(2);
    }

    // ================================================================== choix de la base

    /** @return message d'erreur, ou null si la base est lancee. */
    String choose(ServerPlayer p, BaseType t) {
        if (!canManage(p)) return "Seuls le chef et les officiers peuvent choisir la base.";
        if (type != null) return "La base est déjà choisie (" + type.label() + ").";
        String problem = checkArea(t);
        if (problem != null) return problem;
        type = t;
        syncClaim();
        phase = PHASE_CLEARING;
        clearCursor = 0;
        layerStart = 0;
        placed = new BitSet();
        GuildSavedData.Guild g = guild();
        if (g != null) { g.log(p.getGameProfile().getName() + " a lancé la construction : " + t.label() + "."); GuildSavedData.get(level.getServer()).setDirty(); }
        setChanged();
        level.playSound(null, worldPosition, SoundEvents.BELL_BLOCK, SoundSource.BLOCKS, 1.5F, 0.8F);
        return null;
    }

    /** Verifie que l'emplacement ne contient que du terrain naturel et qu'il est a peu pres plat. */
    String checkArea(BaseType t) {
        CitihubWorld.Resolved r = CitihubWorld.resolve(t);
        BasePlan plan = r.plan();
        BlockPos.MutableBlockPos m = new BlockPos.MutableBlockPos();
        for (int x = plan.minX(); x <= plan.maxX(); x++)
            for (int y = plan.minY(); y <= plan.maxY(); y++)
                for (int z = plan.minZ(); z <= plan.maxZ(); z++) {
                    if (x == 0 && y == 0 && z == 0) continue;
                    BlockPos wp = CitihubWorld.worldPos(worldPosition, x, y, z, rotation);
                    if (level.isOutsideBuildHeight(wp)) return "La base dépasserait la hauteur du monde.";
                    BlockState s = level.getBlockState(wp);
                    if (!CitihubWorld.natural(s))
                        return "Emplacement occupé par une construction (" + s.getBlock().getName().getString() + " en "
                                + wp.getX() + " " + wp.getY() + " " + wp.getZ() + "). Choisissez un terrain libre ou une base plus petite.";
                }
        int holes = 0, total = 0;
        for (BasePlan.Placement p : plan.placements()) {
            if (p.y() != plan.minY()) continue;
            total++;
            BlockPos below = CitihubWorld.worldPos(worldPosition, p.x(), p.y() - 1, p.z(), rotation);
            BlockState s = level.getBlockState(below);
            if (s.isAir() || s.canBeReplaced()) holes++;
        }
        if (total > 0 && holes * 100 / total > 35) return "Terrain trop accidenté sous la base (" + (holes * 100 / total) + " % de vide). Aplanissez d'abord.";
        return null;
    }

    String cancel(ServerPlayer p) {
        if (!canManage(p)) return "Seuls le chef et les officiers peuvent annuler.";
        if (type == null) return "Aucune construction en cours.";
        if (phase == PHASE_DONE) return "La base est terminée.";
        onBroken(); // rend les materiaux en stock
        GuildSavedData.Guild g = guild();
        if (g != null) { g.citihub = level.dimension().location() + ";" + worldPosition.getX() + ";" + worldPosition.getY() + ";" + worldPosition.getZ(); g.log(p.getGameProfile().getName() + " a annulé la construction."); GuildSavedData.get(level.getServer()).setDirty(); }
        type = null;
        syncClaim();
        phase = PHASE_NONE;
        placed = new BitSet();
        waitingFor.clear();
        setChanged();
        return null;
    }

    void preview(BaseType t) { previewType = t; previewTicks = 200; }

    // ================================================================== depot des materiaux

    /** Reste a apporter pour cet objet (total - deja pose - deja en stock). */
    int remaining(String item) {
        if (type == null) return 0;
        CitihubWorld.Resolved r = CitihubWorld.resolve(type);
        int total = r.totals().getOrDefault(item, 0);
        return Math.max(0, total - placedCount(item) - stock.getOrDefault(item, 0));
    }

    int placedCount(String item) {
        if (type == null) return 0;
        String[] items = CitihubWorld.resolve(type).items();
        int n = 0;
        for (int i = placed.nextSetBit(0); i >= 0; i = placed.nextSetBit(i + 1)) if (items[i].equals(item)) n++;
        return n;
    }

    /** Prend dans l'inventaire du joueur tout ce dont la base a encore besoin. */
    int depositAll(ServerPlayer p) {
        if (!isMember(p) && !p.hasPermissions(2)) return -1;
        if (type == null || phase == PHASE_DONE) return 0;
        int moved = 0;
        for (int i = 0; i < p.getInventory().getContainerSize(); i++) moved += take(p.getInventory().getItem(i));
        if (moved > 0) afterDeposit(p, moved);
        return moved;
    }

    void depositHand(ServerPlayer p, InteractionHand hand) {
        if (!isMember(p) && !p.hasPermissions(2)) {
            p.displayClientMessage(Component.literal("Ce Citihub appartient à la guilde " + guildName + ".").withStyle(ChatFormatting.RED), true);
            return;
        }
        if (type == null) { CitihubNetwork.sendView(p, this, null); return; }
        int moved = take(p.getItemInHand(hand));
        if (moved > 0) afterDeposit(p, moved);
        else p.displayClientMessage(Component.literal("La base n'a pas (ou plus) besoin de cet objet.").withStyle(ChatFormatting.GRAY), true);
    }

    private int take(ItemStack stack) {
        if (stack.isEmpty() || stack.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME)) return 0;
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).toString();
        int need = remaining(id);
        if (need <= 0) return 0;
        int n = Math.min(need, stack.getCount());
        stack.shrink(n);
        stock.merge(id, n, Integer::sum);
        return n;
    }

    private void afterDeposit(ServerPlayer p, int moved) {
        setChanged();
        p.displayClientMessage(Component.literal(moved + " bloc(s) déposé(s) dans le Citihub.").withStyle(ChatFormatting.GREEN), true);
        level.playSound(null, worldPosition, SoundEvents.ITEM_PICKUP, SoundSource.BLOCKS, 0.8F, 0.9F);
    }

    // ================================================================== construction

    void serverTick() {
        if (!(level instanceof ServerLevel sl)) return;
        ticks++;
        if (ticks % 100 == 1) syncClaim();
        if (previewTicks > 0) { previewTicks--; if (previewTicks % 10 == 0) drawPreview(sl); }
        if (type == null) return;
        if (phase == PHASE_CLEARING) clearStep(sl);
        else if (phase == PHASE_BUILDING) buildStep(sl);
        if (ticks % 40 == 0 && phase != PHASE_DONE) announce(sl);
    }

    private void clearStep(ServerLevel sl) {
        BasePlan plan = CitihubWorld.resolve(type).plan();
        int sx = plan.maxX() - plan.minX() + 1, sz = plan.maxZ() - plan.minZ() + 1;
        int height = plan.maxY() + 1; // on degage de y = 0 a maxY (le sol reste pour les fondations)
        int volume = sx * sz * height;
        int done = 0;
        while (clearCursor < volume && done < CLEAR_PER_TICK) {
            int idx = clearCursor++;
            int y = plan.maxY() - idx / (sx * sz); // du haut vers le bas (pas d'arbres flottants)
            int rest = idx % (sx * sz);
            int x = plan.minX() + rest / sz, z = plan.minZ() + rest % sz;
            if (x == 0 && y == 0 && z == 0) continue;
            BlockPos wp = CitihubWorld.worldPos(worldPosition, x, y, z, rotation);
            BlockState s = sl.getBlockState(wp);
            if (!s.isAir() && CitihubWorld.natural(s)) sl.setBlock(wp, Blocks.AIR.defaultBlockState(), Block.UPDATE_CLIENTS);
            done++;
        }
        if (clearCursor >= volume) { phase = PHASE_BUILDING; setChanged(); }
    }

    private void buildStep(ServerLevel sl) {
        CitihubWorld.Resolved r = CitihubWorld.resolve(type);
        List<BasePlan.Placement> list = r.plan().placements();
        while (layerStart < list.size() && placed.get(layerStart)) layerStart++;
        if (layerStart >= list.size()) { finish(sl); return; }
        int layerY = list.get(layerStart).y();
        int budget = BLOCKS_PER_TICK;
        waitingFor.clear();
        for (int i = layerStart; i < list.size() && list.get(i).y() == layerY; i++) {
            if (placed.get(i)) continue;
            String item = r.items()[i];
            int have = stock.getOrDefault(item, 0);
            if (have <= 0) { waitingFor.add(item); continue; }
            if (budget <= 0) continue;
            budget--;
            BasePlan.Placement p = list.get(i);
            BlockPos wp = CitihubWorld.worldPos(worldPosition, p.x(), p.y(), p.z(), rotation);
            BlockState target = r.states()[i].rotate(rotation);
            BlockState current = sl.getBlockState(wp);
            if (!current.isAir() && !CitihubWorld.natural(current)) sl.destroyBlock(wp, true); // bloc pose depuis : rendu au joueur
            if (p.y() == r.plan().minY()) support(sl, wp);
            target = Block.updateFromNeighbourShapes(target, sl, wp);
            sl.setBlock(wp, target, Block.UPDATE_ALL);
            if (have == 1) stock.remove(item); else stock.put(item, have - 1);
            placed.set(i);
            if ((i & 3) == 0) sl.sendParticles(ParticleTypes.HAPPY_VILLAGER, wp.getX() + 0.5, wp.getY() + 1.0, wp.getZ() + 0.5, 2, 0.3, 0.2, 0.3, 0);
        }
        setChanged();
    }

    /** Fondations sur terrain en pente : piliers de pierre (gratuits) jusqu'au sol, 8 blocs maximum. */
    private void support(ServerLevel sl, BlockPos foundation) {
        BlockPos.MutableBlockPos m = foundation.mutable();
        for (int i = 0; i < 8; i++) {
            m.move(Direction.DOWN);
            BlockState s = sl.getBlockState(m);
            if (!(s.isAir() || s.canBeReplaced())) break;
            sl.setBlock(m, Blocks.COBBLESTONE.defaultBlockState(), Block.UPDATE_ALL);
        }
    }

    private void finish(ServerLevel sl) {
        phase = PHASE_DONE;
        waitingFor.clear();
        setChanged();
        sl.playSound(null, worldPosition, SoundEvents.UI_TOAST_CHALLENGE_COMPLETE, SoundSource.BLOCKS, 2.0F, 1.0F);
        sl.sendParticles(ParticleTypes.TOTEM_OF_UNDYING, worldPosition.getX() + 0.5, worldPosition.getY() + 3, worldPosition.getZ() + 0.5, 150, 4, 3, 4, 0.3);
        GuildSavedData.Guild g = guild();
        if (g != null) {
            g.log("La base de guilde est terminée : " + type.label() + " !");
            GuildSavedData.get(sl.getServer()).setDirty();
            for (ServerPlayer p : sl.getServer().getPlayerList().getPlayers())
                if (g.members.containsKey(p.getUUID().toString()))
                    p.sendSystemMessage(Component.literal("[Guilde] Votre base (" + type.label() + ") est terminée !").withStyle(ChatFormatting.GOLD));
        }
    }

    private void announce(ServerLevel sl) {
        GuildSavedData.Guild g = guild();
        if (g == null) return;
        String text = progressText();
        for (ServerPlayer p : sl.players())
            if (g.members.containsKey(p.getUUID().toString()) && p.distanceToSqr(worldPosition.getCenter()) < 64 * 64)
                p.displayClientMessage(Component.literal(text).withStyle(ChatFormatting.GOLD), true);
    }

    String progressText() {
        if (type == null) return "Citihub de " + guildName + " : base non choisie";
        if (phase == PHASE_CLEARING) return "⚒ " + type.label() + " : dégagement du terrain…";
        if (phase == PHASE_DONE) return "✔ " + type.label() + " terminée";
        int total = CitihubWorld.resolve(type).plan().size();
        int done = placed.cardinality();
        String s = "⚒ " + type.label() + " : " + (done * 100 / total) + " % (" + done + " / " + total + " blocs)";
        if (!waitingFor.isEmpty() && stockEmptyForLayer()) s += " — en attente de matériaux";
        return s;
    }

    private boolean stockEmptyForLayer() {
        for (String w : waitingFor) if (stock.getOrDefault(w, 0) > 0) return false;
        return true;
    }

    private void drawPreview(ServerLevel sl) {
        if (previewType == null) return;
        BasePlan plan = CitihubWorld.resolve(previewType).plan();
        for (int x = plan.minX(); x <= plan.maxX(); x++)
            for (int z = plan.minZ(); z <= plan.maxZ(); z++) {
                boolean edge = x == plan.minX() || x == plan.maxX() || z == plan.minZ() || z == plan.maxZ();
                if (!edge) continue;
                BlockPos wp = CitihubWorld.worldPos(worldPosition, x, 0, z, rotation);
                sl.sendParticles(ParticleTypes.END_ROD, wp.getX() + 0.5, wp.getY() + 0.2, wp.getZ() + 0.5, 1, 0, 0.05, 0, 0);
            }
        // entree
        BlockPos door = CitihubWorld.worldPos(worldPosition, 0, 0, plan.maxZ(), rotation);
        sl.sendParticles(ParticleTypes.FLAME, door.getX() + 0.5, door.getY() + 0.5, door.getZ() + 0.5, 6, 0.2, 0.4, 0.2, 0);
    }

    // ================================================================== zone protegee

    /** Declare (ou met a jour) la zone protegee : emprise de la base choisie, sinon le Citihub seul. */
    void syncClaim() {
        if (!(level instanceof ServerLevel sl) || guildId.isBlank()) return;
        CitihubClaims claims = CitihubClaims.get(sl.getServer());
        GuildSavedData.Guild g = guild();
        if (g == null) { claims.remove(sl, worldPosition); return; }
        int minX = worldPosition.getX(), maxX = minX, minZ = worldPosition.getZ(), maxZ = minZ;
        if (type != null) {
            BasePlan plan = CitihubWorld.resolve(type).plan();
            for (int x : new int[]{plan.minX(), plan.maxX()})
                for (int z : new int[]{plan.minZ(), plan.maxZ()}) {
                    BlockPos wp = CitihubWorld.worldPos(worldPosition, x, 0, z, rotation);
                    minX = Math.min(minX, wp.getX()); maxX = Math.max(maxX, wp.getX());
                    minZ = Math.min(minZ, wp.getZ()); maxZ = Math.max(maxZ, wp.getZ());
                }
        }
        claims.upsert(sl, worldPosition, g.id, g.name, minX, minZ, maxX, maxZ);
    }

    String protectionText() {
        if (!(level instanceof ServerLevel sl)) return "";
        CitihubClaims claims = CitihubClaims.get(sl.getServer());
        return claims.status(claims.at(sl, worldPosition), sl.getServer().overworld().getGameTime());
    }

    // ================================================================== utilitaires

    static Item item(String id) { return BuiltInRegistries.ITEM.get(ResourceLocation.parse(id)); }

    private static String describe(String loc) {
        String[] p = loc.split(";");
        return p.length == 4 ? p[1] + " " + p[2] + " " + p[3] : loc;
    }

    // ================================================================== sauvegarde

    @Override
    protected void saveAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.saveAdditional(tag, registries);
        tag.putString("guild", guildId);
        tag.putString("guildName", guildName);
        tag.putString("type", type == null ? "" : type.name());
        tag.putInt("rotation", rotation.ordinal());
        tag.putInt("phase", phase);
        tag.putInt("clear", clearCursor);
        tag.putLongArray("placed", placed.toLongArray());
        CompoundTag st = new CompoundTag();
        stock.forEach(st::putInt);
        tag.put("stock", st);
    }

    @Override
    protected void loadAdditional(CompoundTag tag, HolderLookup.Provider registries) {
        super.loadAdditional(tag, registries);
        guildId = tag.getString("guild");
        guildName = tag.getString("guildName");
        type = BaseType.parse(tag.getString("type"));
        rotation = Rotation.values()[Math.floorMod(tag.getInt("rotation"), Rotation.values().length)];
        phase = tag.getInt("phase");
        clearCursor = tag.getInt("clear");
        placed = BitSet.valueOf(tag.getLongArray("placed"));
        stock.clear();
        CompoundTag st = tag.getCompound("stock");
        for (String k : st.getAllKeys()) stock.put(k, st.getInt(k));
        layerStart = 0;
    }
}
