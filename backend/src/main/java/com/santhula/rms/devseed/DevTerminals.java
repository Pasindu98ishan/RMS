package com.santhula.rms.devseed;

import com.santhula.rms.common.domain.TerminalType;
import java.util.List;
import java.util.UUID;

/**
 * The six fixed terminals of the {@code dev} profile (owner request 2026-12-08), so a dev build of the frontend can
 * offer a terminal picker instead of registering each screen by hand. {@link DevSampleDataSeeder} creates them when
 * their id does not exist yet and never changes an existing row. They exist ONLY in the dev profile: the seeder is not
 * a bean anywhere else and TerminalService.createDevTerminal refuses to run outside dev (DevSampleDataAbsentIT).
 *
 * <p>This list is the one source of these ids and tokens; backend/README.md "Dev terminals" shows the same table.
 * The tokens are public knowledge: never use them, or this class, for a real device.
 */
public final class DevTerminals {

    /** One fixed terminal. {@code stationNumber} only for KITCHEN, {@code orderingPoint} (seeded name) only for POS. */
    public record DevTerminal(UUID id, String name, TerminalType type, Integer stationNumber, String orderingPoint, String deviceToken) {
    }

    public static final DevTerminal CASHIER_POS = new DevTerminal(UUID.fromString("00000000-0000-0000-0de0-000000000001"),
            "DEV Cashier POS", TerminalType.CASHIER_POS, null, "Cashier", "dev-cashier-pos-token");
    public static final DevTerminal RECEPTION_POS = new DevTerminal(UUID.fromString("00000000-0000-0000-0de0-000000000002"),
            "DEV Reception POS", TerminalType.RECEPTION_POS, null, "Reception", "dev-reception-pos-token");
    public static final DevTerminal KITCHEN_1 = new DevTerminal(UUID.fromString("00000000-0000-0000-0de0-000000000003"),
            "DEV Kitchen 1", TerminalType.KITCHEN, 1, null, "dev-kitchen-1-token");
    public static final DevTerminal KITCHEN_2 = new DevTerminal(UUID.fromString("00000000-0000-0000-0de0-000000000004"),
            "DEV Kitchen 2", TerminalType.KITCHEN, 2, null, "dev-kitchen-2-token");
    public static final DevTerminal KITCHEN_3 = new DevTerminal(UUID.fromString("00000000-0000-0000-0de0-000000000005"),
            "DEV Kitchen 3", TerminalType.KITCHEN, 3, null, "dev-kitchen-3-token");
    public static final DevTerminal ADMIN = new DevTerminal(UUID.fromString("00000000-0000-0000-0de0-000000000006"),
            "DEV Admin", TerminalType.ADMIN, null, null, "dev-admin-token");

    public static final List<DevTerminal> ALL = List.of(CASHIER_POS, RECEPTION_POS, KITCHEN_1, KITCHEN_2, KITCHEN_3, ADMIN);

    private DevTerminals() {
    }
}
