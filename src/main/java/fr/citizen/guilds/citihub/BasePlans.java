package fr.citizen.guilds.citihub;

import java.util.EnumMap;
import java.util.HashMap;
import java.util.Map;

/**
 * Generation des trois bases medievales. Le Citihub est au centre du rez-de-chaussee (0,0,0), sur le plancher (y = -1).
 * Les fondations (y = -2) et le plancher (y = -1) remplacent le sol ; tout le reste est construit au-dessus.
 */
public final class BasePlans {
    private static final Map<BaseType, BasePlan> CACHE = new EnumMap<>(BaseType.class);

    private BasePlans() { }

    public static synchronized BasePlan get(BaseType t) {
        return CACHE.computeIfAbsent(t, k -> switch (k) {
            case AVANT_POSTE -> outpost();
            case MAISON -> guildHouse();
            case FORTERESSE -> fortress();
        });
    }

    // ------------------------------------------------------------------ outils de dessin

    private static final class Draw {
        final Map<Long, BasePlan.Placement> map = new HashMap<>();

        static long key(int x, int y, int z) { return ((long) (x + 512) << 40) | ((long) (y + 512) << 20) | (z + 512); }

        void set(int x, int y, int z, String b) {
            if (x == 0 && y == 0 && z == 0) return; // place du Citihub
            map.put(key(x, y, z), new BasePlan.Placement(x, y, z, b));
        }

        void clear(int x, int y, int z) { map.remove(key(x, y, z)); }

        void fill(int x1, int y1, int z1, int x2, int y2, int z2, String b) {
            for (int x = Math.min(x1, x2); x <= Math.max(x1, x2); x++)
                for (int y = Math.min(y1, y2); y <= Math.max(y1, y2); y++)
                    for (int z = Math.min(z1, z2); z <= Math.max(z1, z2); z++) set(x, y, z, b);
        }

        void hollow(int x1, int y1, int z1, int x2, int y2, int z2) {
            for (int x = x1; x <= x2; x++) for (int y = y1; y <= y2; y++) for (int z = z1; z <= z2; z++) clear(x, y, z);
        }

        /** Anneau rectangulaire (murs) entre x1..x2 / z1..z2 sur les hauteurs y1..y2. */
        void ring(int x1, int z1, int x2, int z2, int y1, int y2, String b) {
            for (int y = y1; y <= y2; y++) {
                for (int x = x1; x <= x2; x++) { set(x, y, z1, b); set(x, y, z2, b); }
                for (int z = z1; z <= z2; z++) { set(x1, y, z, b); set(x2, y, z, b); }
            }
        }

        /** Merlons : un bloc sur deux autour d'un anneau. */
        void crenels(int x1, int z1, int x2, int z2, int y, String b) {
            for (int x = x1; x <= x2; x++) {
                if (((x - x1) & 1) == 0) { set(x, y, z1, b); set(x, y, z2, b); }
            }
            for (int z = z1; z <= z2; z++) {
                if (((z - z1) & 1) == 0) { set(x1, y, z, b); set(x2, y, z, b); }
            }
        }

        /**
         * Toit a deux pans, faitage parallele a X. Murs de -hz a +hz ; le toit deborde d'un bloc.
         * baseY = hauteur de la premiere rangee de marches.
         */
        void gableRoof(int x1, int x2, int hz, int baseY, String stairs, String slab, String gableFill) {
            for (int k = 0; k <= hz; k++) {
                int y = baseY + k;
                int zn = -(hz + 1) + k, zs = (hz + 1) - k;
                for (int x = x1 - 1; x <= x2 + 1; x++) {
                    set(x, y, zn, stairs + "[facing=south,half=bottom]");
                    set(x, y, zs, stairs + "[facing=north,half=bottom]");
                }
                // pignons : on remplit le triangle sous le toit aux deux extremites
                if (k >= 1) for (int z = -(hz - k); z <= hz - k; z++) { set(x1, y, z, gableFill); set(x2, y, z, gableFill); }
            }
            for (int x = x1 - 1; x <= x2 + 1; x++) set(x, baseY + hz + 1, 0, slab + "[type=bottom]");
        }
    }

    // ------------------------------------------------------------------ avant-poste (9 x 9)

    private static BasePlan outpost() {
        Draw d = new Draw();
        int h = 4;
        d.fill(-h, -2, -h, h, -2, h, "minecraft:cobblestone");
        d.fill(-h, -1, -h, h, -1, h, "minecraft:stone_bricks");
        d.fill(-h + 1, -1, -h + 1, h - 1, -1, h - 1, "minecraft:spruce_planks");
        // murs
        d.ring(-h, -h, h, h, 0, 0, "minecraft:cobblestone");
        d.ring(-h, -h, h, h, 1, 3, "minecraft:spruce_planks");
        for (int sx : new int[]{-h, h}) for (int sz : new int[]{-h, h}) d.fill(sx, 0, sz, sx, 4, sz, "minecraft:oak_log[axis=y]");
        // sabliere
        for (int x = -h + 1; x <= h - 1; x++) { d.set(x, 4, -h, "minecraft:stripped_oak_log[axis=x]"); d.set(x, 4, h, "minecraft:stripped_oak_log[axis=x]"); }
        for (int z = -h + 1; z <= h - 1; z++) { d.set(-h, 4, z, "minecraft:stripped_oak_log[axis=z]"); d.set(h, 4, z, "minecraft:stripped_oak_log[axis=z]"); }
        // porte (ouverture 1 x 2 au sud) et fenetres
        d.clear(0, 0, h); d.clear(0, 1, h);
        for (int y = 1; y <= 2; y++) {
            d.set(-h, y, 0, "minecraft:glass_pane"); d.set(h, y, 0, "minecraft:glass_pane");
            d.set(-2, y, -h, "minecraft:glass_pane"); d.set(2, y, -h, "minecraft:glass_pane");
        }
        d.gableRoof(-h, h, h, 4, "minecraft:dark_oak_stairs", "minecraft:dark_oak_slab", "minecraft:spruce_planks");
        // eclairage
        d.set(-h + 1, 0, -h + 1, "minecraft:lantern[hanging=false]");
        d.set(h - 1, 0, -h + 1, "minecraft:lantern[hanging=false]");
        d.set(-1, 0, h + 1, "minecraft:lantern[hanging=false]");
        d.set(1, 0, h + 1, "minecraft:lantern[hanging=false]");
        d.set(-1, -1, h + 1, "minecraft:cobblestone"); d.set(1, -1, h + 1, "minecraft:cobblestone");
        d.set(0, -1, h + 1, "minecraft:cobblestone");
        return new BasePlan(BaseType.AVANT_POSTE, d.map);
    }

    // ------------------------------------------------------------------ maison de guilde (15 x 11, deux etages)

    private static BasePlan guildHouse() {
        Draw d = new Draw();
        int hx = 7, hz = 5;
        d.fill(-hx, -2, -hz, hx, -2, hz, "minecraft:cobblestone");
        d.fill(-hx, -1, -hz, hx, -1, hz, "minecraft:stone_bricks");
        d.fill(-hx + 1, -1, -hz + 1, hx - 1, -1, hz - 1, "minecraft:oak_planks");
        // rez-de-chaussee : soubassement pierre puis torchis
        d.ring(-hx, -hz, hx, hz, 0, 0, "minecraft:stone_bricks");
        d.ring(-hx, -hz, hx, hz, 1, 3, "minecraft:white_terracotta");
        // plancher de l'etage + poutres
        d.fill(-hx + 1, 4, -hz + 1, hx - 1, 4, hz - 1, "minecraft:spruce_planks");
        for (int x = -hx; x <= hx; x++) { d.set(x, 4, -hz, "minecraft:dark_oak_log[axis=x]"); d.set(x, 4, hz, "minecraft:dark_oak_log[axis=x]"); }
        for (int z = -hz + 1; z <= hz - 1; z++) { d.set(-hx, 4, z, "minecraft:dark_oak_log[axis=z]"); d.set(hx, 4, z, "minecraft:dark_oak_log[axis=z]"); }
        d.ring(-hx, -hz, hx, hz, 5, 7, "minecraft:white_terracotta");
        for (int x = -hx; x <= hx; x++) { d.set(x, 8, -hz, "minecraft:dark_oak_log[axis=x]"); d.set(x, 8, hz, "minecraft:dark_oak_log[axis=x]"); }
        for (int z = -hz + 1; z <= hz - 1; z++) { d.set(-hx, 8, z, "minecraft:dark_oak_log[axis=z]"); d.set(hx, 8, z, "minecraft:dark_oak_log[axis=z]"); }
        // poteaux du colombage
        int[] postsX = {-hx, -3, 3, hx};
        for (int x : postsX) for (int z : new int[]{-hz, hz}) { d.fill(x, 1, z, x, 3, z, "minecraft:dark_oak_log[axis=y]"); d.fill(x, 5, z, x, 7, z, "minecraft:dark_oak_log[axis=y]"); }
        for (int x : new int[]{-hx, hx}) { d.fill(x, 1, 0, x, 3, 0, "minecraft:dark_oak_log[axis=y]"); d.fill(x, 5, 0, x, 7, 0, "minecraft:dark_oak_log[axis=y]"); }
        // fenetres entre les poteaux
        for (int y : new int[]{1, 2, 5, 6}) {
            for (int x : new int[]{-5, 5}) { d.set(x, y, -hz, "minecraft:glass_pane"); d.set(x, y, hz, "minecraft:glass_pane"); }
            for (int x : new int[]{-1, 1}) d.set(x, y, -hz, "minecraft:glass_pane");
            for (int z : new int[]{-3, 3}) { d.set(-hx, y, z, "minecraft:glass_pane"); d.set(hx, y, z, "minecraft:glass_pane"); }
        }
        // grande entree (3 x 3) au sud + fenetres de l'etage au-dessus
        for (int x = -1; x <= 1; x++) for (int y = 0; y <= 2; y++) d.clear(x, y, hz);
        for (int x = -1; x <= 1; x++) d.set(x, 5, hz, "minecraft:glass_pane");
        // echelle vers l'etage
        for (int y = 0; y <= 4; y++) { d.clear(hx - 1, y, -hz + 1); d.set(hx - 1, y, -hz + 1, "minecraft:ladder[facing=south]"); }
        d.gableRoof(-hx, hx, hz, 8, "minecraft:spruce_stairs", "minecraft:spruce_slab", "minecraft:white_terracotta");
        // eclairage
        for (int[] p : new int[][]{{-hx + 1, -hz + 1}, {-hx + 1, hz - 1}, {hx - 2, hz - 1}}) {
            d.set(p[0], 0, p[1], "minecraft:lantern[hanging=false]");
            d.set(p[0], 5, p[1], "minecraft:lantern[hanging=false]");
        }
        // parvis
        d.fill(-2, -1, hz + 1, 2, -1, hz + 2, "minecraft:cobblestone");
        d.set(-2, 0, hz + 1, "minecraft:lantern[hanging=false]");
        d.set(2, 0, hz + 1, "minecraft:lantern[hanging=false]");
        return new BasePlan(BaseType.MAISON, d.map);
    }

    // ------------------------------------------------------------------ forteresse (enceinte 31 x 31, 4 tours, donjon)

    private static BasePlan fortress() {
        Draw d = new Draw();
        int w = 15;
        // enceinte (double epaisseur) et chemin de ronde
        d.fill(-w, -2, -w, w, -2, -w + 1, "minecraft:cobblestone");
        d.fill(-w, -2, w - 1, w, -2, w, "minecraft:cobblestone");
        d.fill(-w, -2, -w, -w + 1, -2, w, "minecraft:cobblestone");
        d.fill(w - 1, -2, -w, w, -2, w, "minecraft:cobblestone");
        d.ring(-w, -w, w, w, -1, 6, "minecraft:stone_bricks");
        d.ring(-w + 1, -w + 1, w - 1, w - 1, -1, 6, "minecraft:stone_bricks");
        d.crenels(-w, -w, w, w, 7, "minecraft:stone_bricks");
        // pierres moussues / fissurees pour l'aspect ancien (motif fixe)
        for (BasePlan.Placement p : d.map.values().toArray(new BasePlan.Placement[0])) {
            if (p.block().equals("minecraft:stone_bricks") && p.y() >= 0) {
                int hsh = Math.floorMod(p.x() * 73856093 ^ p.y() * 19349663 ^ p.z() * 83492791, 11);
                if (hsh == 0) d.set(p.x(), p.y(), p.z(), "minecraft:mossy_stone_bricks");
                else if (hsh == 1) d.set(p.x(), p.y(), p.z(), "minecraft:cracked_stone_bricks");
            }
        }
        // porte de l'enceinte (5 x 5) au sud
        for (int x = -2; x <= 2; x++) for (int y = 0; y <= 4; y++) { d.clear(x, y, w); d.clear(x, y, w - 1); }
        // tours d'angle 7 x 7
        for (int sx : new int[]{-1, 1}) for (int sz : new int[]{-1, 1}) {
            int cx = sx * (w - 2), cz = sz * (w - 2);
            d.fill(cx - 3, -2, cz - 3, cx + 3, -2, cz + 3, "minecraft:cobblestone");
            d.fill(cx - 2, -1, cz - 2, cx + 2, -1, cz + 2, "minecraft:spruce_planks");
            d.ring(cx - 3, cz - 3, cx + 3, cz + 3, -1, 10, "minecraft:stone_bricks");
            d.hollow(cx - 2, 0, cz - 2, cx + 2, 9, cz + 2);
            d.fill(cx - 2, 10, cz - 2, cx + 2, 10, cz + 2, "minecraft:stone_bricks");
            d.crenels(cx - 3, cz - 3, cx + 3, cz + 3, 11, "minecraft:stone_bricks");
            // meurtrieres
            for (int y : new int[]{3, 7}) { d.clear(cx, y, cz - 3); d.clear(cx, y, cz + 3); d.clear(cx - 3, y, cz); d.clear(cx + 3, y, cz); }
            // acces depuis la cour + echelle jusqu'au sommet
            int dx = -sx, dz = -sz;
            d.clear(cx + dx * 3, 0, cz); d.clear(cx + dx * 3, 1, cz);
            int lx = cx + dx * 2, lz = cz - dz * 2;
            String facing = sz > 0 ? "north" : "south";
            for (int y = 0; y <= 10; y++) { d.clear(lx, y, lz + (sz > 0 ? -0 : 0)); d.set(lx, y, lz, "minecraft:ladder[facing=" + facing + "]"); }
            d.set(cx, 0, cz, "minecraft:lantern[hanging=false]");
        }
        // allee pavee de la porte au donjon
        d.fill(-1, -1, 7, 1, -1, w - 2, "minecraft:stone_bricks");
        // donjon 13 x 13, trois etages + toit-terrasse crenele
        int k = 6;
        d.fill(-k, -2, -k, k, -2, k, "minecraft:cobblestone");
        d.fill(-k, -1, -k, k, -1, k, "minecraft:polished_andesite");
        d.ring(-k, -k, k, k, 0, 13, "minecraft:stone_bricks");
        d.fill(-k + 1, 4, -k + 1, k - 1, 4, k - 1, "minecraft:spruce_planks");
        d.fill(-k + 1, 9, -k + 1, k - 1, 9, k - 1, "minecraft:spruce_planks");
        d.fill(-k + 1, 14, -k + 1, k - 1, 14, k - 1, "minecraft:stone_bricks");
        d.ring(-k, -k, k, k, 14, 14, "minecraft:stone_bricks");
        d.crenels(-k, -k, k, k, 15, "minecraft:stone_bricks");
        for (int y : new int[]{1, 2, 6, 7, 11, 12}) for (int a : new int[]{-3, 3}) {
            d.set(a, y, -k, "minecraft:glass_pane"); d.set(-k, y, a, "minecraft:glass_pane"); d.set(k, y, a, "minecraft:glass_pane");
            if (y > 2) d.set(a, y, k, "minecraft:glass_pane");
        }
        for (int x = -1; x <= 1; x++) for (int y = 0; y <= 2; y++) d.clear(x, y, k);
        for (int y = 0; y <= 14; y++) { d.clear(k - 1, y, -k + 1); d.set(k - 1, y, -k + 1, "minecraft:ladder[facing=south]"); }
        for (int y : new int[]{0, 5, 10}) {
            d.set(-k + 1, y, -k + 1, "minecraft:lantern[hanging=false]");
            d.set(-k + 1, y, k - 1, "minecraft:lantern[hanging=false]");
            d.set(k - 1, y, k - 1, "minecraft:lantern[hanging=false]");
        }
        // lanternes de la porte
        d.set(-3, 0, w - 2, "minecraft:lantern[hanging=false]");
        d.set(3, 0, w - 2, "minecraft:lantern[hanging=false]");
        return new BasePlan(BaseType.FORTERESSE, d.map);
    }
}
