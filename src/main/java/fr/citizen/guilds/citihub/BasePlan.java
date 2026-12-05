package fr.citizen.guilds.citihub;

import java.util.*;

/**
 * Plan d'une base, independant de Minecraft : liste ordonnee de blocs a poser (couche par couche, de bas en haut),
 * en coordonnees relatives au Citihub (le Citihub est en 0,0,0 ; l'entree regarde vers +Z avant rotation).
 * Chaque bloc est ecrit « minecraft:id[prop=valeur,...] ».
 */
public final class BasePlan {
    public record Placement(int x, int y, int z, String block) { }

    private final BaseType type;
    private final List<Placement> placements;
    private final int minX, maxX, minY, maxY, minZ, maxZ;

    BasePlan(BaseType type, Map<Long, Placement> map) {
        this.type = type;
        List<Placement> list = new ArrayList<>(map.values());
        list.sort(Comparator.comparingInt(Placement::y).thenComparingInt(p -> attachedLast(p.block()))
                .thenComparingInt(Placement::x).thenComparingInt(Placement::z));
        this.placements = Collections.unmodifiableList(list);
        int a = Integer.MAX_VALUE, b = Integer.MIN_VALUE, c = Integer.MAX_VALUE, d = Integer.MIN_VALUE, e = Integer.MAX_VALUE, f = Integer.MIN_VALUE;
        for (Placement p : list) {
            a = Math.min(a, p.x()); b = Math.max(b, p.x());
            c = Math.min(c, p.y()); d = Math.max(d, p.y());
            e = Math.min(e, p.z()); f = Math.max(f, p.z());
        }
        minX = a; maxX = b; minY = c; maxY = d; minZ = e; maxZ = f;
    }

    /** Les blocs accroches (echelles, lanternes) viennent apres les blocs pleins de la meme couche. */
    private static int attachedLast(String block) {
        return block.contains("ladder") || block.contains("lantern") || block.contains("pane") ? 1 : 0;
    }

    public BaseType type() { return type; }
    public List<Placement> placements() { return placements; }
    public int size() { return placements.size(); }
    public int minX() { return minX; }
    public int maxX() { return maxX; }
    public int minY() { return minY; }
    public int maxY() { return maxY; }
    public int minZ() { return minZ; }
    public int maxZ() { return maxZ; }

    /** Identifiant du bloc sans ses proprietes (« minecraft:spruce_stairs »). */
    public static String blockId(String block) {
        int i = block.indexOf('[');
        return i < 0 ? block : block.substring(0, i);
    }

    /** Nombre de blocs de chaque type (identifiant de bloc -> quantite). */
    public Map<String, Integer> materials() {
        Map<String, Integer> m = new TreeMap<>();
        for (Placement p : placements) m.merge(blockId(p.block()), 1, Integer::sum);
        return m;
    }
}
