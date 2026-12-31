package io.nekohasekai.sagernet.ui.settings;

/** One settings entry backed by the original preferences. No migration or new stored values. */
public enum ProfileDisplayChoice {
    SINGLE("single"), SIMPLE("simple"), DETAILS("details"), TOTALS("totals");

    public final String key;

    ProfileDisplayChoice(String key) {
        this.key = key;
    }

    public static ProfileDisplayChoice read(boolean singleLine, int mode, boolean traffic) {
        if (singleLine) return SINGLE;
        if (mode == 1) return SIMPLE;
        return traffic ? TOTALS : DETAILS;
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
        if (this == TOTALS) return true;
        if (this == DETAILS) return false;
        return previous;
    }
}
