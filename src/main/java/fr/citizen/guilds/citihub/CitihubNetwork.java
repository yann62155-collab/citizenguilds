package fr.citizen.guilds.citihub;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import fr.citizen.guilds.CitizenGuilds;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.BlockPos;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;

import java.util.Map;

/** Menu du Citihub : le serveur envoie un instantane JSON, le client renvoie l'action cliquee (tout est reverifie). */
@EventBusSubscriber(modid = CitizenGuilds.MOD_ID, bus = EventBusSubscriber.Bus.MOD)
public final class CitihubNetwork {
    private CitihubNetwork() { }

    public record View(BlockPos pos, String json) implements CustomPacketPayload {
        public static final Type<View> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(CitizenGuilds.MOD_ID, "citihub_view"));
        public static final StreamCodec<ByteBuf, View> CODEC = StreamCodec.composite(
                BlockPos.STREAM_CODEC, View::pos, ByteBufCodecs.stringUtf8(262144), View::json, View::new);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public record Action(BlockPos pos, String action, String arg) implements CustomPacketPayload {
        public static final Type<Action> TYPE = new Type<>(ResourceLocation.fromNamespaceAndPath(CitizenGuilds.MOD_ID, "citihub_action"));
        public static final StreamCodec<ByteBuf, Action> CODEC = StreamCodec.composite(
                BlockPos.STREAM_CODEC, Action::pos, ByteBufCodecs.stringUtf8(32), Action::action, ByteBufCodecs.stringUtf8(64), Action::arg, Action::new);
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    @SubscribeEvent
    public static void register(RegisterPayloadHandlersEvent event) {
        var r = event.registrar("citihub-1");
        r.playToServer(Action.TYPE, Action.CODEC, CitihubNetwork::onAction);
        r.playToClient(View.TYPE, View.CODEC, (payload, ctx) -> ctx.enqueueWork(() -> {
            if (!FMLEnvironment.dist.isClient()) return;
            try {
                Class.forName("fr.citizen.guilds.citihub.client.CitihubClient")
                        .getMethod("open", BlockPos.class, String.class).invoke(null, payload.pos(), payload.json());
            } catch (ReflectiveOperationException e) {
                throw new IllegalStateException("Impossible d'ouvrir le menu du Citihub", e);
            }
        }));
    }

    private static void onAction(Action a, IPayloadContext ctx) {
        ctx.enqueueWork(() -> {
            if (!(ctx.player() instanceof ServerPlayer p)) return;
            if (p.distanceToSqr(a.pos().getCenter()) > 10 * 10) return;
            if (!(p.level().getBlockEntity(a.pos()) instanceof CitihubBlockEntity be)) return;
            String msg = null;
            boolean ok = true;
            switch (a.action()) {
                case "choose" -> {
                    BaseType t = BaseType.parse(a.arg());
                    msg = t == null ? "Base inconnue." : be.choose(p, t);
                    if (msg == null) msg = "Construction lancée : " + t.label() + ". Apportez les matériaux !"; else ok = false;
                }
                case "preview" -> {
                    BaseType t = BaseType.parse(a.arg());
                    if (t != null) {
                        be.preview(t);
                        String problem = be.checkArea(t);
                        if (problem == null) msg = "Contour de la " + t.label().toLowerCase() + " affiché pendant 10 secondes (flammes = entrée).";
                        else { msg = problem; ok = false; }
                    }
                }
                case "deposit" -> {
                    int n = be.depositAll(p);
                    if (n < 0) { msg = "Seuls les membres de la guilde peuvent déposer des matériaux."; ok = false; }
                    else if (n == 0) { msg = "Vous n'avez aucun matériau dont la base a encore besoin."; ok = false; }
                    else msg = n + " bloc(s) déposé(s).";
                }
                case "cancel" -> {
                    msg = be.cancel(p);
                    if (msg == null) msg = "Construction annulée : les matériaux en réserve sont tombés au pied du Citihub."; else ok = false;
                }
                default -> { }
            }
            sendView(p, be, msg == null ? null : (ok ? "+" : "-") + msg);
        });
    }

    /** Envoie l'etat du Citihub au joueur (ouvre ou met a jour son menu). */
    public static void sendView(ServerPlayer p, CitihubBlockEntity be, String message) {
        JsonObject o = new JsonObject();
        o.addProperty("guild", be.guildName);
        o.addProperty("member", be.isMember(p));
        o.addProperty("manage", be.canManage(p));
        o.addProperty("phase", be.phase);
        o.addProperty("progress", be.progressText());
        o.addProperty("protection", be.protectionText());
        o.addProperty("message", message == null ? "" : message);
        if (be.type == null) {
            JsonArray bases = new JsonArray();
            for (BaseType t : BaseType.values()) {
                CitihubWorld.Resolved r = CitihubWorld.resolve(t);
                JsonObject b = new JsonObject();
                b.addProperty("type", t.name());
                b.addProperty("label", t.label());
                b.addProperty("desc", t.description());
                b.addProperty("total", r.plan().size());
                b.addProperty("size", (r.plan().maxX() - r.plan().minX() + 1) + " x " + (r.plan().maxZ() - r.plan().minZ() + 1)
                        + " x " + (r.plan().maxY() - r.plan().minY() + 1));
                JsonArray mats = new JsonArray();
                for (Map.Entry<String, Integer> e : r.totals().entrySet()) {
                    JsonObject m = new JsonObject();
                    m.addProperty("id", e.getKey());
                    m.addProperty("total", e.getValue());
                    mats.add(m);
                }
                b.add("materials", mats);
                bases.add(b);
            }
            o.add("bases", bases);
        } else {
            CitihubWorld.Resolved r = CitihubWorld.resolve(be.type);
            o.addProperty("type", be.type.name());
            o.addProperty("label", be.type.label());
            o.addProperty("placed", be.placed.cardinality());
            o.addProperty("total", r.plan().size());
            JsonArray mats = new JsonArray();
            for (Map.Entry<String, Integer> e : r.totals().entrySet()) {
                JsonObject m = new JsonObject();
                m.addProperty("id", e.getKey());
                m.addProperty("total", e.getValue());
                m.addProperty("placed", be.placedCount(e.getKey()));
                m.addProperty("stock", be.stock.getOrDefault(e.getKey(), 0));
                m.addProperty("waiting", be.waitingFor.contains(e.getKey()));
                mats.add(m);
            }
            o.add("materials", mats);
        }
        PacketDistributor.sendToPlayer(p, new View(be.getBlockPos(), o.toString()));
    }
}
