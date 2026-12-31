package io.nekohasekai.sagernet.ui.settings;

import org.junit.Test;

import static io.nekohasekai.sagernet.ui.settings.ProfileDisplayChoice.*;
import static org.junit.Assert.assertEquals;

public class ProfileDisplayChoiceTest {
    private static final boolean[] FLAGS = {false, true};

    @Test public void legacyHiddenTotalsAndSimpleUseTheSameMenuChoice() {
        assertEquals(TOTALS, read(false, 0, true));
        assertEquals(SIMPLE, read(false, 0, false));
        assertEquals(3, values().length);
        for (boolean single : FLAGS) {
            for (int mode = 0; mode <= 1; mode++) {
                for (boolean traffic : FLAGS) {
                    ProfileDisplayChoice current = read(single, mode, traffic);
                    if (single) assertEquals(SINGLE, current);
                    else assertEquals(mode == 1 || !traffic ? SIMPLE : TOTALS, current);
                    assertEquals(single, current.singleLine());
                    assertEquals(single || traffic ? mode : 1, current.mode(mode));
                    assertEquals(traffic, current.traffic(traffic));
                }
            }
        }
    }

    @Test public void everyChoiceRoundTripsAndOnlyExplicitTrafficChoicesChangeTotals() {
        for (int mode = 0; mode <= 1; mode++) {
            for (boolean traffic : FLAGS) {
                for (ProfileDisplayChoice choice : values()) {
                    int nextMode = choice.mode(mode);
                    boolean nextTraffic = choice.traffic(traffic);
                    assertEquals(choice, read(choice.singleLine(), nextMode, nextTraffic));
                    if (choice == SINGLE) assertEquals(mode, nextMode);
                    if (choice == SINGLE || choice == SIMPLE) assertEquals(traffic, nextTraffic);
                }
            }
        }
    }
}
