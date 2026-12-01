package com.ailabs.vmadmin.web;

import java.io.IOException;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import com.ailabs.vmadmin.Audit;
import com.ailabs.vmadmin.config.AdminProperties;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

/**
 * Guards the UI ({@code /} and {@code /ui/**}).
 *
 * <ul>
 *   <li>{@code auth: none}: no sign-in. Clients on this machine are served, plus the addresses in
 *       {@code vmadmin.ui.allow} (empty by default: reach it from elsewhere through an SSH tunnel).</li>
 *   <li>{@code auth: saml}: reserved for app-level SAML; the control centre refuses to start until it exists.</li>
 * </ul>
 * {@code /mcp} (bearer token) and {@code /register} (allowed networks) have their own checks.
 * Every API call needs the {@code X-VM-Admin: 1} header, which a cross-site page cannot set (CSRF), the
 * {@code Host} must be an address or this machine's name (a foreign name pointed here, DNS rebinding, would
 * make a web page same-site), and every response gets strict security headers.
 */
@Component
@Order(0)
public class UiSecurityFilter extends OncePerRequestFilter {

    public static final String CSRF_HEADER = "X-VM-Admin";
    private static final Logger log = LoggerFactory.getLogger(UiSecurityFilter.class);

    private final List<Network> allow;
    private final String hostName = localHostName();

    public UiSecurityFilter(AdminProperties props) {
        if ("saml".equals(props.ui().auth())) {
            throw new IllegalStateException("vmadmin.ui.auth=saml is not implemented yet; use none");
        }
        this.allow = props.ui().allow().stream().map(Network::parse).toList();
        if (allow.isEmpty()) {
            log.warn("UI has no sign-in (vmadmin.ui.auth=none): only clients on this machine are accepted; "
                    + "use an SSH tunnel for remote access");
        } else {
            log.warn("UI has NO sign-in and is open to {} (vmadmin.ui.allow): anyone there controls every host",
                    props.ui().allow());
        }
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String path = req.getRequestURI();
        return path.startsWith("/mcp") || path.equals(RegistrationController.PATH);  // exact match only
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
            throws ServletException, IOException {
        res.setHeader("X-Frame-Options", "DENY");
        res.setHeader("X-Content-Type-Options", "nosniff");
        res.setHeader("Referrer-Policy", "no-referrer");
        res.setHeader("Cache-Control", "no-store");
        res.setHeader("Content-Security-Policy", "default-src 'self'; img-src 'self' data:; style-src 'self' 'unsafe-inline'; "
                + "script-src 'self'; connect-src 'self'; frame-ancestors 'none'; form-action 'self'; base-uri 'none'");

        if (!allowed(req.getRemoteAddr())) {
            deny(res, HttpServletResponse.SC_FORBIDDEN, "the control centre does not accept connections from this "
                    + "address (use an SSH tunnel, or add it to vmadmin.ui.allow)");
            return;
        }
        if (!ownName(req.getServerName())) {
            deny(res, HttpServletResponse.SC_FORBIDDEN, "open the control centre by its address or host name");
            return;
        }
        if (req.getRequestURI().startsWith("/ui/api/") && !"1".equals(req.getHeader(CSRF_HEADER))) {
            deny(res, HttpServletResponse.SC_FORBIDDEN, "missing " + CSRF_HEADER + " header");
            return;
        }
        Audit.actor("ui@" + req.getRemoteAddr());
        try {
            chain.doFilter(req, res);
        } finally {
            Audit.clear();
        }
    }

    private boolean allowed(String ip) {
        InetAddress address = Network.literal(ip);
        return loopback(ip) || address != null && allow.stream().anyMatch(n -> n.contains(address));
    }

    private boolean ownName(String host) {
        if (host == null) {
            return false;
        }
        String name = host.startsWith("[") && host.endsWith("]") ? host.substring(1, host.length() - 1) : host;
        return name.equalsIgnoreCase("localhost") || name.equalsIgnoreCase(hostName) || Network.literal(name) != null;
    }

    private static String localHostName() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return "localhost";
        }
    }

    static boolean loopback(String ip) {
        try {
            return ip != null && InetAddress.getByName(ip).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }

    static void deny(HttpServletResponse res, int status, String msg) throws IOException {
        res.setStatus(status);
        res.setContentType("application/json");
        res.getWriter().write("{\"error\":\"" + msg.replace("\"", "'") + "\"}");
    }
}
