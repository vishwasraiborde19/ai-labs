package com.ailabs.vmadmin.fleet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import com.ailabs.vmadmin.fleet.RegistrationService.Announcement;

class RegistrationServiceTest {

    @TempDir
    Path dir;
    private final Set<String> online = new HashSet<>();
    private int changes;

    private FleetStore store;

    private RegistrationService service() {
        store = new FleetStore(dir.resolve("fleet.yml"));
        return new RegistrationService(store, online::contains, () -> changes++, "registered");
    }

    @Test
    void addsOnceThenOnlyRecognises() {
        RegistrationService s = service();
        assertEquals("added", s.register("10.0.0.5", new Announcement("Web 01!", 8765, "http")).result());
        Host h = store.require("web-01");
        assertEquals("http://10.0.0.5:8765", h.url());
        assertEquals(Host.NO_TOKEN, h.tokenRef());
        assertEquals("registered", h.group());
        String version = store.snapshot().version();
        assertEquals("known", s.register("10.0.0.5", new Announcement("web-01", 8765, null)).result());
        assertEquals(version, store.snapshot().version(), "a heartbeat writes nothing");
        assertEquals(1, changes);
    }

    @Test
    void followsAMovedAgentOnlyWhenTheOldAddressIsNotAnswering() {
        RegistrationService s = service();
        s.register("10.0.0.5", new Announcement("db", 8765, "http"));
        online.add("db");
        assertEquals("ignored", s.register("10.0.0.66", new Announcement("db", 8765, "http")).result());
        assertEquals("http://10.0.0.5:8765", store.require("db").url());
        online.clear();
        assertEquals("moved", s.register("10.0.0.9", new Announcement("db", 8765, "http")).result());
        assertEquals("http://10.0.0.9:8765", store.require("db").url());
        assertEquals(1, store.snapshot().fleet().hosts().size());
    }

    @Test
    void neverChangesAHostAddedByHand() {
        RegistrationService s = service();
        store.upsert(new Host("keycloak", "http://10.0.0.7:8765", "store:keycloak", "prod", List.of(), true,
                false, null, null), null, null);
        assertEquals("ignored", s.register("10.0.0.66", new Announcement("keycloak", 8765, "http")).result());
        assertEquals("known", s.register("10.0.0.7", new Announcement("other", 8765, "http")).result());
        assertEquals("store:keycloak", store.require("keycloak").tokenRef());
        assertEquals("http://10.0.0.7:8765", store.require("keycloak").url());
        assertEquals(1, store.snapshot().fleet().hosts().size());
        assertEquals(0, changes);
    }

    @Test
    void survivesRestartAndRejectsNonsense() {
        service().register("fd00::5", new Announcement(null, 8765, "HTTP"));
        service();
        assertEquals("http://[fd00::5]:8765", store.require("vm-fd00-5").url());
        assertEquals(Host.NO_TOKEN, store.require("vm-fd00-5").tokenRef());
        assertThrows(IllegalArgumentException.class, () -> service().register("10.0.0.1", new Announcement("a", 0, "http")));
        assertThrows(IllegalArgumentException.class, () -> service().register("10.0.0.1", new Announcement("a", 8765, "file")));
        assertThrows(IllegalArgumentException.class, () -> service().register("10.0.0.1", null));
    }
}
