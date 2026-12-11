package mdh.dndclasses.worldgen.terrain;

/** Selects a world preset's independent terrain model. */
public enum TerrainStyle {
    INITIAL,
    DRAGON,
    COASTAL_WALK;

    public static TerrainStyle parse(String id) {
        if ("dragon".equalsIgnoreCase(id)) return DRAGON;
        if ("coastal_walk".equalsIgnoreCase(id)) return COASTAL_WALK;
        return INITIAL;
    }

    public String id() {
        return switch (this) {
            case INITIAL -> "initial";
            case DRAGON -> "dragon";
            case COASTAL_WALK -> "coastal_walk";
        };
    }
}
