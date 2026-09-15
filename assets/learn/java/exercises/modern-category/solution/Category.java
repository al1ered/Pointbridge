public enum Category {
    COMBAT("Combat"), MOVEMENT("Movement"), RENDER("Render"), PLAYER("Player"), MISC("Misc");

    private final String displayName;

    Category(String displayName) {
        this.displayName = displayName;
    }

    String displayName() {
        return displayName;
    }

    static Category byName(String name) {
        String wanted = name.strip();
        for (Category c : values()) {
            if (c.name().equalsIgnoreCase(wanted) || c.displayName.equalsIgnoreCase(wanted)) return c;
        }
        throw new IllegalArgumentException("No category named " + name);
    }
}
