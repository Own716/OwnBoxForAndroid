package io.nekohasekai.sagernet.ui.settings;

/** One settings entry backed by the original preferences. No migration or new stored values. */
public enum ProfileDisplayChoice {
    SINGLE("single"), SIMPLE("simple"), TOTALS("totals");

    public final String key;

    ProfileDisplayChoice(String key) {
        this.key = key;
    }

    public static ProfileDisplayChoice read(boolean singleLine, int mode, boolean traffic) {
        if (singleLine) return SINGLE;
        return mode == 1 || !traffic ? SIMPLE : TOTALS;
    }

    public boolean singleLine() {
        return this == SINGLE;
    }

    public int mode(int previous) {
        if (this == SINGLE) return previous;
        return this == SIMPLE ? 1 : 0;
    }

    // A tab may still use its own detailed mode when the default is simple.
    public boolean traffic(boolean previous) {
        return this == TOTALS || previous;
    }
}
