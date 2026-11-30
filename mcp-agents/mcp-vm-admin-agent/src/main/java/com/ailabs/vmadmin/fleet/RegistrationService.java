package com.ailabs.vmadmin.fleet;

import java.util.List;
import java.util.Locale;
import java.util.function.Predicate;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.ailabs.vmadmin.Audit;
import com.ailabs.vmadmin.config.RegistrationProperties;

/**
 * Puts worker agents that announce themselves into the fleet. Anything on the allowed network can announce,
 * so the rules are conservative: hosts added by hand are never changed, and a registered host only moves
 * to a new address when the old one is not answering.
 */
@Service
public class RegistrationService {

    /** What a worker sends. Its address is taken from the connection, never from the message. */
    public record Announcement(String name, int port, String scheme) {}

    /** {@code result} is {@code added}, {@code moved}, {@code known} or {@code ignored}. */
    public record Result(String result, String name, String message) {}

    private final FleetStore store;
    private final Predicate<String> online;
    private final Runnable changed;
    private final String group;

    @Autowired
    public RegistrationService(FleetService fleet, RegistrationProperties props) {
        this(fleet.store(), name -> "online".equals(fleet.status(name).state()), fleet::refreshSoon, props.group());
    }

    RegistrationService(FleetStore store, Predicate<String> online, Runnable changed, String group) {
        this.store = store;
        this.online = online;
        this.changed = changed;
        this.group = group;
    }

    public synchronized Result register(String address, Announcement a) {
        if (a == null || a.port() < 1 || a.port() > 65535) {
            throw new IllegalArgumentException("port must be between 1 and 65535");
        }
        String scheme = a.scheme() == null ? "http" : a.scheme().toLowerCase(Locale.ROOT);
        if (!List.of("http", "https").contains(scheme)) {
            throw new IllegalArgumentException("scheme must be http or https");
        }
        String url = scheme + "://" + (address.contains(":") ? "[" + address + "]" : address) + ":" + a.port();
        List<Host> hosts = store.snapshot().fleet().hosts();
        Host sameUrl = hosts.stream().filter(h -> h.url().equals(url)).findFirst().orElse(null);
        if (sameUrl != null) {
            return new Result("known", sameUrl.name(), null);  // nothing to write on a heartbeat
        }
        String name = hostName(a.name(), address);
        Host old = store.find(name).orElse(null);
        if (old == null) {
            store.upsert(new Host(name, url, Host.NO_TOKEN, group, List.of(), false, false, null,
                    "Registered by the agent"), null, null);
            return done(new Result("added", name, null), url);
        }
        if (!Host.NO_TOKEN.equals(old.tokenRef())) {
            return new Result("ignored", name, "a host called " + name + " was added by hand and is left as it is");
        }
        if (online.test(name)) {
            return new Result("ignored", name, name + " still answers at " + old.url()
                    + "; give one of the two agents another name");
        }
        store.upsert(new Host(name, url, Host.NO_TOKEN, old.group(), old.tags(), old.readOnly(),
                old.insecureSkipTlsVerify(), old.caCertRef(), old.notes()), name, null);
        return done(new Result("moved", name, "was " + old.url()), url);
    }

    private Result done(Result r, String url) {
        Audit.log(r.name(), "HOST_REGISTER " + r.result(), url);
        changed.run();
        return r;
    }

    /** The agent's name made into a valid host name, or one built from its address. */
    static String hostName(String wanted, String address) {
        String n = wanted == null ? "" : wanted.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9._-]+", "-").replaceAll("^[._-]+", "").replaceAll("-+$", "");
        if (n.isEmpty()) {
            n = "vm-" + address.replaceAll("[^a-zA-Z0-9.]+", "-").toLowerCase(Locale.ROOT);
        }
        return n.length() > 63 ? n.substring(0, 63) : n;
    }
}
