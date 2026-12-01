package com.ailabs.vmadmin.web;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import com.ailabs.vmadmin.config.AdminProperties;

class UiSecurityFilterTest {

    private final UiSecurityFilter filter = new UiSecurityFilter(new AdminProperties(null, null, null, null, null, null, null, null));

    private MockHttpServletResponse call(String ip, String path, boolean header) throws Exception {
        return call(filter, ip, "localhost", path, header);
    }

    private MockHttpServletResponse call(UiSecurityFilter target, String ip, String host, String path, boolean header)
            throws Exception {
        MockHttpServletRequest req = new MockHttpServletRequest("GET", path);
        req.setRemoteAddr(ip);
        req.setServerName(host);
        if (header) {
            req.addHeader(UiSecurityFilter.CSRF_HEADER, "1");
        }
        MockHttpServletResponse res = new MockHttpServletResponse();
        MockFilterChain chain = new MockFilterChain();
        target.doFilter(req, res, chain);
        if (res.getStatus() == 200) {
            assertNotNull(chain.getRequest(), "request passed on");
        } else {
            assertNull(chain.getRequest(), "request stopped");
        }
        return res;
    }

    @Test
    void onlyThisMachineAndOnlyWithHeader() throws Exception {
        assertEquals(200, call("127.0.0.1", "/ui/api/fleet", true).getStatus());
        assertEquals(200, call("::1", "/ui/api/fleet", true).getStatus());
        assertEquals(200, call("127.0.0.1", "/ui/index.html", false).getStatus());
        assertEquals(403, call("127.0.0.1", "/ui/api/fleet", false).getStatus());
        assertEquals(403, call("192.168.1.20", "/ui/api/fleet", true).getStatus());
        assertEquals(403, call("192.168.1.20", "/ui/index.html", false).getStatus());
        MockHttpServletResponse r = call("127.0.0.1", "/ui/api/session", true);
        assertNotNull(r.getHeader("Content-Security-Policy"));
        assertEquals("DENY", r.getHeader("X-Frame-Options"));
    }

    @Test
    void listedNetworksMayOpenItAndOthersMayNot() throws Exception {
        UiSecurityFilter open = new UiSecurityFilter(new AdminProperties(
                new AdminProperties.Ui(null, List.of("192.168.1.0/24")), null, null, null, null, null, null, null));
        assertEquals(200, call(open, "192.168.1.20", "192.168.1.5", "/ui/api/fleet", true).getStatus());
        assertEquals(200, call(open, "127.0.0.1", "127.0.0.1", "/ui/api/fleet", true).getStatus());
        assertEquals(403, call(open, "192.168.1.20", "192.168.1.5", "/ui/api/fleet", false).getStatus());
        assertEquals(403, call(open, "192.168.2.20", "192.168.1.5", "/ui/api/fleet", true).getStatus());
        assertEquals(403, call(open, "192.168.2.20", "192.168.1.5", "/ui/index.html", false).getStatus());
    }

    @Test
    void foreignHostNamesAreRefused() throws Exception {
        String own = java.net.InetAddress.getLocalHost().getHostName();
        for (String host : new String[] {"localhost", "127.0.0.1", "[::1]", "192.168.1.5", own}) {
            assertEquals(200, call(filter, "127.0.0.1", host, "/ui/api/fleet", true).getStatus(), host);
        }
        for (String host : new String[] {"evil.example", "192.168.1.5.evil.example", "localhost.evil.example"}) {
            assertEquals(403, call(filter, "127.0.0.1", host, "/ui/api/fleet", true).getStatus(), host);
        }
    }

    @Test
    void samlIsReservedAndUnknownModesFail() {
        assertThrows(IllegalStateException.class, () -> new UiSecurityFilter(
                new AdminProperties(new AdminProperties.Ui("saml", null), null, null, null, null, null, null, null)));
        assertThrows(IllegalArgumentException.class, () -> new AdminProperties.Ui("password", null));
        assertEquals("none", new AdminProperties.Ui(null, null).auth());
        assertEquals(List.of(), new AdminProperties.Ui(null, List.of(" ", "")).allow());
    }

    @Test
    void mcpNeedsConfiguredToken() throws Exception {
        McpAuthFilter off = new McpAuthFilter(new AdminProperties(null, null, null, null, null, null, null, null));
        MockHttpServletRequest req = new MockHttpServletRequest("POST", "/mcp");
        MockHttpServletResponse res = new MockHttpServletResponse();
        off.doFilter(req, res, new MockFilterChain());
        assertEquals(503, res.getStatus());
    }
}
