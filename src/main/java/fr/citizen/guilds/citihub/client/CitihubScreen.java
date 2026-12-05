package fr.citizen.guilds.citihub.client;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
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

import java.util.List;

/** Menu du Citihub : choix de la base, avancement, materiaux livres / restants, depot. */
public class CitihubScreen extends Screen {
    private static final int W = 316, H = 236;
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
        String msg = data.get("message").getAsString();
        if (!msg.isEmpty()) {
            boolean good = msg.startsWith("+");
            List<FormattedCharSequence> lines = font.split(Component.literal(msg.substring(1)), W - 20);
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
        g.fill(left + 10, top + 54, left + W - 10, top + H - 56, PARCH);
        int y = top + 58;
        g.drawString(font, b.get("label").getAsString() + "  —  " + b.get("size").getAsString() + " blocs", left + 16, y, INK, false);
        y += 11;
        for (FormattedCharSequence l : font.split(Component.literal(b.get("desc").getAsString()), W - 32)) {
            g.drawString(font, l, left + 16, y, MUTED, false);
            y += 10;
        }
        g.drawString(font, "Matériaux à apporter : " + b.get("total").getAsInt() + " blocs", left + 16, y + 2, INK, false);
        drawMaterials(g, mx, my, b.getAsJsonArray("materials"), y + 14, false);
        if (!data.get("manage").getAsBoolean())
            g.drawString(font, "Seuls le chef et les officiers peuvent lancer la construction.", left + 10, top + H - 40, MUTED, false);
    }

    private void renderProgress(GuiGraphics g, int mx, int my) {
        int placed = data.get("placed").getAsInt(), total = data.get("total").getAsInt();
        g.drawString(font, data.get("progress").getAsString(), left + 10, top + 26, GOLD, false);
        int bx = left + 10, by = top + 40, bw = W - 20;
        g.fill(bx, by, bx + bw, by + 10, 0xFF2B1B0E);
        g.fill(bx, by, bx + (int) ((long) bw * placed / Math.max(1, total)), by + 10, 0xFF4E9A2E);
        g.fill(bx, by, bx + (int) ((long) bw * placed / Math.max(1, total)), by + 2, 0x50FFFFFF);
        g.drawCenteredString(font, (placed * 100 / Math.max(1, total)) + " %", bx + bw / 2, by + 1, 0xFFFFFFFF);
        g.fill(left + 10, top + 56, left + W - 10, top + H - 56, PARCH);
        g.drawString(font, "Livré / nécessaire  (rouge = la construction attend ce bloc)", left + 16, top + 60, MUTED, false);
        drawMaterials(g, mx, my, data.getAsJsonArray("materials"), top + 74, true);
    }

    private void drawMaterials(GuiGraphics g, int mx, int my, JsonArray mats, int y0, boolean progress) {
        int cols = 4, cw = (W - 32) / cols;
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
