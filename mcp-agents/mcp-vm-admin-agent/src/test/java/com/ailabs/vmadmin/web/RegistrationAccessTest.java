package com.ailabs.vmadmin.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.ailabs.vmadmin.config.AdminProperties;

class RegistrationAccessTest {

    private static boolean in(String cidr, String ip) {
        return Network.parse(cidr).contains(Network.literal(ip));
    }

    @Test
    void allowListMatchesAddressesAndBlocks() {
        assertTrue(in("192.168.1.0/24", "192.168.1.200"));
        assertFalse(in("192.168.1.0/24", "192.168.2.1"));
        assertTrue(in("192.168.1.42", "192.168.1.42"));
        assertFalse(in("192.168.1.42", "192.168.1.43"));
        assertTrue(in("10.0.0.0/9", "10.127.0.1"));
        assertFalse(in("10.0.0.0/9", "10.128.0.1"));
        assertTrue(in("fd00::/8", "fd12::1"));
        assertFalse(in("192.168.1.0/24", "fd12::1"));
        assertThrows(IllegalArgumentException.class, () -> Network.parse("lab.local/24"));
        assertThrows(IllegalArgumentException.class, () -> Network.parse("10.0.0.0/33"));
        assertThrows(IllegalArgumentException.class, () -> Network.parse("10.0.0.0/x"));
    }

    @Test
    void onlyTheRegisterPathSkipsTheLocalOnlyFilter() throws Exception {
        UiSecurityFilter filter = new UiSecurityFilter(new AdminProperties(null, null, null, null, null, null, null, null));
        assertEquals(200, remote(filter, "/register"));
        for (String path : new String[] {"/register/", "/register/../ui/api/fleet", "/registerx", "/register;a=b",
                "/ui/api/fleet", "/ui/register"}) {
            assertEquals(403, remote(filter, path), path);
        }
    }

    private static int remote(UiSecurityFilter filter, String path) throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("POST", path);
        req.setRemoteAddr("192.168.1.20");
        MockHttpServletResponse res = new MockHttpServletResponse();
        filter.doFilter(req, res, new MockFilterChain());
        return res.getStatus();
    }
}
