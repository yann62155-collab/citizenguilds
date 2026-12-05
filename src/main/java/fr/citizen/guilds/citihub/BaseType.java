package fr.citizen.guilds.citihub;

/** Les trois bases qu'un Citihub peut construire, de la plus petite a la plus grande. */
public enum BaseType {
    AVANT_POSTE("Avant-poste", "Petit poste de guilde en bois et pierre, une pièce."),
    MAISON("Maison de guilde", "Grande maison à colombages sur deux étages."),
    FORTERESSE("Forteresse", "Enceinte crénelée, quatre tours et un donjon de trois étages.");

    private final String label;
    private final String description;

    BaseType(String label, String description) { this.label = label; this.description = description; }

    public String label() { return label; }
    public String description() { return description; }

    public static BaseType parse(String s) {
        for (BaseType t : values()) if (t.name().equalsIgnoreCase(s)) return t;
        return null;
    }
}
