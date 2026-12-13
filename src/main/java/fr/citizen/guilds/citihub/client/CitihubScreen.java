package fr.citizen.guilds.citihub.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.blaze3d.platform.Lighting;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import fr.citizen.guilds.citihub.BasePlan;
import fr.citizen.guilds.citihub.BaseType;
import fr.citizen.guilds.citihub.CitihubWorld;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.world.level.block.state.BlockState;
import fr.citizen.guilds.citihub.CitihubNetwork;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemStack;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Menu du Citihub : choix de la base, avancement, materiaux livres / restants, depot. */
public class CitihubScreen extends Screen {
    private static final int W = 476, H = 236;
    /** Largeur de la partie gauche (choix / materiaux) ; l'apercu 3D occupe la droite. */
    private static final int LW = 316;
    /** Blocs visibles de chaque plan (au moins une face a l'air libre), calcules une fois. */
    private static final Map<BaseType, int[]> VISIBLE = new EnumMap<>(BaseType.class);
    private static final int BG = 0xF0150F0A, FRAME = 0xFFB8933F, GOLD = 0xFFE3C27A, PARCH = 0xFFE6D5AC, INK = 0xFF3B2A1A,
            OK = 0xFF2E6B2E, MISSING = 0xFF9A2020, MUTED = 0xFF7A6548;

    private final BlockPos pos;
    private JsonObject data;
    private int left, top;
    private int selected; // base affichee dans le choix
    private boolean confirmCancel;
    private int tick;

    public CitihubScreen(BlockPos pos, String json) {
        super(Component.literal("Citihub"));
        this.pos = pos;
        this.data = JsonParser.parseString(json).getAsJsonObject();
    }

    public BlockPos pos() { return pos; }

    public void update(String json) {
        data = JsonParser.parseString(json).getAsJsonObject();
        rebuildWidgets();
    }

    @Override
    public boolean isPauseScreen() { return false; }

    private void send(String action, String arg) {
        PacketDistributor.sendToServer(new CitihubNetwork.Action(pos, action, arg == null ? "" : arg));
    }

    @Override
    protected void init() {
        left = (width - W) / 2;
        top = (height - H) / 2;
        boolean manage = data.get("manage").getAsBoolean();
        boolean member = data.get("member").getAsBoolean();
        if (data.has("bases")) {
            JsonArray bases = data.getAsJsonArray("bases");
            for (int i = 0; i < bases.size(); i++) {
                final int idx = i;
                JsonObject b = bases.get(i).getAsJsonObject();
                int x = left + 10 + i * 100;
                addRenderableWidget(Button.builder(Component.literal(b.get("label").getAsString()), btn -> selected = idx)
                        .bounds(x, top + 30, 96, 18).build());
            }
            JsonObject sel = bases.get(Math.min(selected, bases.size() - 1)).getAsJsonObject();
            addRenderableWidget(Button.builder(Component.literal("Voir le contour"), b -> send("preview", sel.get("type").getAsString()))
                    .bounds(left + 10, top + H - 28, 96, 18).build());
            Button build = addRenderableWidget(Button.builder(Component.literal("Construire cette base"),
                    b -> send("choose", sel.get("type").getAsString())).bounds(left + 110, top + H - 28, 130, 18).build());
            build.active = manage;
        } else {
            int phase = data.get("phase").getAsInt();
            Button dep = addRenderableWidget(Button.builder(Component.literal("Déposer mes matériaux"), b -> send("deposit", ""))
                    .bounds(left + 10, top + H - 28, 140, 18).build());
            dep.active = (member || manage) && phase != 3;
            if (manage && phase != 3) {
                addRenderableWidget(Button.builder(Component.literal(confirmCancel ? "Confirmer l'annulation" : "Annuler"), b -> {
                    if (confirmCancel) { send("cancel", ""); confirmCancel = false; } else { confirmCancel = true; rebuildWidgets(); }
                }).bounds(left + 156, top + H - 28, 100, 18).build());
            }
        }
        addRenderableWidget(Button.builder(Component.literal("Fermer"), b -> onClose()).bounds(left + W - 54, top + H - 28, 44, 18).build());
    }

    @Override
    public void tick() {
        if (++tick % 20 == 0) send("refresh", "");
    }

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float pt) {
        super.renderBackground(g, mx, my, pt);
        g.fill(left - 2, top - 2, left + W + 2, top + H + 2, FRAME);
        g.fill(left, top, left + W, top + H, BG);
        g.fill(left + 4, top + 4, left + W - 4, top + 5, 0x60B8933F);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        super.render(g, mx, my, pt);
        String guild = data.get("guild").getAsString();
        g.drawCenteredString(font, "✦ Citihub" + (guild.isBlank() ? "" : " — " + guild) + " ✦", left + W / 2, top + 9, GOLD);
        String protection = data.has("protection") ? data.get("protection").getAsString() : "";
        if (!protection.isEmpty()) {
            int color = protection.startsWith("✔") ? 0xFF8FD47A : protection.startsWith("⚠") ? 0xFFFFB347 : 0xFFFF7A6A;
            String shown = font.width(protection) > W - 20 ? font.plainSubstrByWidth(protection, W - 26) + "…" : protection;
            g.drawCenteredString(font, shown, left + W / 2, top + H + 6, color);
        }
        String msg = data.get("message").getAsString();
        if (!msg.isEmpty()) {
            boolean good = msg.startsWith("+");
            List<FormattedCharSequence> lines = font.split(Component.literal(msg.substring(1)), LW - 20);
            int y = top + H - 52;
            for (FormattedCharSequence l : lines.subList(0, Math.min(2, lines.size()))) {
                g.drawString(font, l, left + 10, y, good ? 0xFF8FD47A : 0xFFFF7A6A, false);
                y += 10;
            }
        }
        if (data.has("bases")) renderChoice(g, mx, my); else renderProgress(g, mx, my);
    }

    private void renderChoice(GuiGraphics g, int mx, int my) {
        JsonArray bases = data.getAsJsonArray("bases");
        JsonObject b = bases.get(Math.min(selected, bases.size() - 1)).getAsJsonObject();
        int x0 = left + 10 + selected * 100;
        g.renderOutline(x0 - 1, top + 29, 98, 20, GOLD);
        g.fill(left + 10, top + 54, left + LW - 10, top + H - 56, PARCH);
        int y = top + 58;
        g.drawString(font, b.get("label").getAsString() + "  —  " + b.get("size").getAsString() + " blocs", left + 16, y, INK, false);
        y += 11;
        for (FormattedCharSequence l : font.split(Component.literal(b.get("desc").getAsString()), LW - 32)) {
            g.drawString(font, l, left + 16, y, MUTED, false);
            y += 10;
        }
        g.drawString(font, "Matériaux à apporter : " + b.get("total").getAsInt() + " blocs", left + 16, y + 2, INK, false);
        drawMaterials(g, mx, my, b.getAsJsonArray("materials"), y + 14, false);
        renderPreview(g, BaseType.parse(b.get("type").getAsString()));
        if (!data.get("manage").getAsBoolean())
            g.drawString(font, "Seuls le chef et les officiers peuvent lancer la construction.", left + 10, top + H - 40, MUTED, false);
    }

    private void renderProgress(GuiGraphics g, int mx, int my) {
        int placed = data.get("placed").getAsInt(), total = data.get("total").getAsInt();
        g.drawString(font, data.get("progress").getAsString(), left + 10, top + 26, GOLD, false);
        int bx = left + 10, by = top + 40, bw = LW - 20;
        g.fill(bx, by, bx + bw, by + 10, 0xFF2B1B0E);
        g.fill(bx, by, bx + (int) ((long) bw * placed / Math.max(1, total)), by + 10, 0xFF4E9A2E);
        g.fill(bx, by, bx + (int) ((long) bw * placed / Math.max(1, total)), by + 2, 0x50FFFFFF);
        g.drawCenteredString(font, (placed * 100 / Math.max(1, total)) + " %", bx + bw / 2, by + 1, 0xFFFFFFFF);
        g.fill(left + 10, top + 56, left + LW - 10, top + H - 56, PARCH);
        g.drawString(font, "Livré / nécessaire  (rouge = la construction attend ce bloc)", left + 16, top + 60, MUTED, false);
        drawMaterials(g, mx, my, data.getAsJsonArray("materials"), top + 74, true);
        renderPreview(g, BaseType.parse(data.get("type").getAsString()));
    }

    /** Apercu 3D de la base (maquette qui tourne lentement), a droite du menu. */
    private void renderPreview(GuiGraphics g, BaseType type) {
        if (type == null) return;
        int px = left + LW, py = top + 30, pw = W - LW - 10, ph = H - 30 - 34;
        g.fill(px, py, px + pw, py + ph, 0xFF0D0906);
        g.renderOutline(px, py, pw, ph, 0xFF6E5A3A);
        g.drawCenteredString(font, "Aperçu", px + pw / 2, py + 3, GOLD);

        CitihubWorld.Resolved r;
        try { r = CitihubWorld.resolve(type); } catch (RuntimeException e) { return; }
        BasePlan plan = r.plan();
        int[] visible = VISIBLE.computeIfAbsent(type, t -> visibleIndices(plan));
        float sx = plan.maxX() - plan.minX() + 1, sy = plan.maxY() - plan.minY() + 1, sz = plan.maxZ() - plan.minZ() + 1;
        float extent = (float) Math.sqrt(sx * sx + sz * sz);
        float scale = Math.min((pw - 12) / extent, (ph - 22) / (sy + extent * 0.45F));
        float angle = 225F + (System.currentTimeMillis() % 36000L) / 100F; // un tour en 36 s

        g.enableScissor(px + 1, py + 12, px + pw - 1, py + ph - 1);
        PoseStack ps = g.pose();
        ps.pushPose();
        ps.translate(px + pw / 2F, py + 12 + (ph - 12) / 2F + 4, 300F);
        ps.scale(scale, -scale, scale);
        ps.mulPose(Axis.XP.rotationDegrees(28F));
        ps.mulPose(Axis.YP.rotationDegrees(angle));
        ps.translate(-(plan.minX() + sx / 2F), -(plan.minY() + sy / 2F), -(plan.minZ() + sz / 2F));
        Lighting.setupFor3DItems();
        BlockRenderDispatcher dispatcher = Minecraft.getInstance().getBlockRenderer();
        List<BasePlan.Placement> list = plan.placements();
        for (int i : visible) {
            BasePlan.Placement p = list.get(i);
            BlockState state = r.states()[i];
            ps.pushPose();
            ps.translate(p.x(), p.y(), p.z());
            dispatcher.renderSingleBlock(state, ps, g.bufferSource(), 0xF000F0, OverlayTexture.NO_OVERLAY);
            ps.popPose();
        }
        g.flush();
        ps.popPose();
        Lighting.setupForFlatItems();
        g.disableScissor();
    }

    /** Ne garde que les blocs dont au moins une face donne sur l'exterieur (le reste est invisible). */
    private static int[] visibleIndices(BasePlan plan) {
        Set<Long> filled = new HashSet<>();
        for (BasePlan.Placement p : plan.placements()) filled.add(key(p.x(), p.y(), p.z()));
        int[] tmp = new int[plan.size()];
        int n = 0;
        List<BasePlan.Placement> list = plan.placements();
        for (int i = 0; i < list.size(); i++) {
            BasePlan.Placement p = list.get(i);
            if (!filled.contains(key(p.x() + 1, p.y(), p.z())) || !filled.contains(key(p.x() - 1, p.y(), p.z()))
                    || !filled.contains(key(p.x(), p.y() + 1, p.z())) || !filled.contains(key(p.x(), p.y() - 1, p.z()))
                    || !filled.contains(key(p.x(), p.y(), p.z() + 1)) || !filled.contains(key(p.x(), p.y(), p.z() - 1)))
                tmp[n++] = i;
        }
        return java.util.Arrays.copyOf(tmp, n);
    }

    private static long key(int x, int y, int z) { return ((long) (x + 512) << 40) | ((long) (y + 512) << 20) | (z + 512); }

    private void drawMaterials(GuiGraphics g, int mx, int my, JsonArray mats, int y0, boolean progress) {
        int cols = 4, cw = (LW - 32) / cols;
        ItemStack hover = ItemStack.EMPTY;
        for (int i = 0; i < mats.size(); i++) {
            JsonObject m = mats.get(i).getAsJsonObject();
            ItemStack icon = new ItemStack(BuiltInRegistries.ITEM.get(ResourceLocation.parse(m.get("id").getAsString())));
            int x = left + 16 + (i % cols) * cw, y = y0 + (i / cols) * 20;
            int total = m.get("total").getAsInt();
            String txt;
            int color = INK;
            if (progress) {
                int delivered = m.get("placed").getAsInt() + m.get("stock").getAsInt();
                txt = delivered + "/" + total;
                if (delivered >= total) color = OK;
                else if (m.get("waiting").getAsBoolean()) color = MISSING;
            } else txt = "x" + total;
            g.renderItem(icon, x, y);
            g.drawString(font, txt, x + 18, y + 4, color, false);
            if (mx >= x && mx < x + 16 && my >= y && my < y + 16) hover = icon;
        }
        if (!hover.isEmpty()) g.renderTooltip(font, hover, mx, my);
    }
}
