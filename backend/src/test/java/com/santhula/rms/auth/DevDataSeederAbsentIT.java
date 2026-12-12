package com.santhula.rms.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.santhula.rms.auth.repo.AppUserRepository;
import com.santhula.rms.auth.service.DevDataSeeder;
import com.santhula.rms.support.TestDatabase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The dev data seeder must not exist outside the `dev` profile (default profile here). */
@SpringBootTest(properties = {"rms.bootstrap.owner-username=", "rms.security.bcrypt-strength=4", "rms.menu.reset-scheduler-enabled=false", "rms.kitchen.monitor-enabled=false", "rms.printing.monitor-enabled=false"})
class DevDataSeederAbsentIT {

    @Autowired
    ApplicationContext context;
    @Autowired
    AppUserRepository users;
    @Autowired
    com.santhula.rms.auth.repo.TerminalRepository terminalRows;
    @Autowired
    com.santhula.rms.auth.service.TerminalService terminals;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        TestDatabase.register(registry);
    }

    @Test
    void devSeeders_areNotBeans_andCreateNothing_outsideTheDevProfile() {
        assertThat(context.getBeansOfType(DevDataSeeder.class)).isEmpty();
        assertThat(context.getBeansOfType(com.santhula.rms.devseed.DevSampleDataSeeder.class)).isEmpty();
        assertThat(users.existsByUsernameIgnoreCase("cashier1")).isFalse();
        assertThat(users.existsByUsernameIgnoreCase("manager1")).isFalse();
    }

    @Test
    void devTerminals_neverExist_andCannotBeCreated_outsideTheDevProfile() {
        for (com.santhula.rms.devseed.DevTerminals.DevTerminal t : com.santhula.rms.devseed.DevTerminals.ALL) {
            assertThat(terminalRows.existsById(t.id())).as(t.name()).isFalse();
            assertThat(terminals.verifyDeviceToken(t.id(), t.deviceToken())).isEmpty();
        }
        assertThat(terminals.devTerminalsAllowed()).isFalse();
        var admin = com.santhula.rms.devseed.DevTerminals.ADMIN;
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> terminals.createDevTerminal(admin.id(),
                        new com.santhula.rms.auth.service.TerminalService.TerminalDetails(admin.name(), admin.type(), null, null), admin.deviceToken()))
                .isInstanceOf(IllegalStateException.class);
        assertThat(terminalRows.existsById(admin.id())).isFalse();
    }
}
