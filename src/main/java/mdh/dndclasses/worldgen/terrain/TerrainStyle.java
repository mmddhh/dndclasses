package mdh.dndclasses.worldgen.terrain;

/** Selects a world preset's independent terrain model. */
public enum TerrainStyle {
    INITIAL,
    DRAGON;

    public static TerrainStyle parse(String id) {
        return "dragon".equalsIgnoreCase(id) ? DRAGON : INITIAL;
    }

    public String id() {
        return this == DRAGON ? "dragon" : "initial";
    }
}
