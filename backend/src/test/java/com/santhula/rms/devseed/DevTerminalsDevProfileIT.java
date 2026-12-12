package com.santhula.rms.devseed;

import static org.assertj.core.api.Assertions.assertThat;

import com.santhula.rms.auth.repo.TerminalRepository;
import com.santhula.rms.auth.service.TerminalService;
import com.santhula.rms.common.domain.TerminalType;
import com.santhula.rms.support.TestDatabase;
import com.santhula.rms.testsupport.DatabaseReset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The six fixed dev terminals (owner request 2026-12-08) in a context with the {@code dev} profile: created at startup with
 * their fixed ids and tokens, never changed by a second run. "test" is active too, only for DatabaseReset, which puts the
 * shared test database back afterwards so no other test sees dev users or dev terminals.
 */
@SpringBootTest(properties = {"rms.bootstrap.owner-username=", "rms.security.bcrypt-strength=4", "rms.menu.reset-scheduler-enabled=false",
        "rms.kitchen.monitor-enabled=false", "rms.printing.monitor-enabled=false"})
@ActiveProfiles({"test", "dev"})
class DevTerminalsDevProfileIT {

    @Autowired
    TerminalService terminals;
    @Autowired
    TerminalRepository terminalRows;
    @Autowired
    DevSampleDataSeeder seeder;
    @Autowired
    DatabaseReset reset;
    @Autowired
    TransactionTemplate tx;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestDatabase.register(registry);
    }

    @AfterEach
    void cleanUp() {
        reset.truncateAndSeed();
    }

    @Test
    void devProfile_createsTheSixFixedTerminals_withTheirTokens_andARerunChangesNothing() {
        assertThat(terminals.devTerminalsAllowed()).isTrue();
        for (DevTerminals.DevTerminal t : DevTerminals.ALL) {
            TerminalService.TerminalInfo info = terminals.verifyDeviceToken(t.id(), t.deviceToken()).orElseThrow(
                    () -> new AssertionError(t.name() + " was not created or its token does not match"));
            assertThat(info.name()).isEqualTo(t.name());
            assertThat(info.type()).isEqualTo(t.type());
            assertThat(info.active()).isTrue();
            assertThat(info.kitchenStationId() != null).isEqualTo(t.type() == TerminalType.KITCHEN);
            assertThat(info.orderingPointId() != null)
                    .isEqualTo(t.type() == TerminalType.CASHIER_POS || t.type() == TerminalType.RECEPTION_POS);
            assertThat(terminals.verifyDeviceToken(t.id(), "wrong")).isEmpty();
        }
        assertThat(terminals.info(DevTerminals.KITCHEN_1.id()).orElseThrow().kitchenStationId())
                .isNotEqualTo(terminals.info(DevTerminals.KITCHEN_2.id()).orElseThrow().kitchenStationId());

        long before = terminalRows.count();
        tx.executeWithoutResult(s -> seeder.run(null));
        assertThat(terminalRows.count()).isEqualTo(before);
    }
}
