package com.ailabs.vmadmin.web;

import java.net.InetAddress;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import com.ailabs.vmadmin.Audit;
import com.ailabs.vmadmin.config.RegistrationProperties;
import com.ailabs.vmadmin.fleet.RegistrationService;

import jakarta.servlet.http.HttpServletRequest;

/**
 * {@code POST /register}: the one path other machines may call. It sits outside the UI filter and is
 * limited to {@code vmadmin.registration.allow} instead. JSON only, so a web page cannot post it as a form.
 */
@RestController
public class RegistrationController {

    public static final String PATH = "/register";
    private static final Logger log = LoggerFactory.getLogger(RegistrationController.class);

    private final RegistrationService registration;
    private final List<Network> allow;

    public RegistrationController(RegistrationService registration, RegistrationProperties props) {
        this.registration = registration;
        this.allow = props.allow().stream().map(Network::parse).toList();
        log.info(allow.isEmpty() ? "Agent registration is off (vmadmin.registration.allow is empty)"
                : "Agent registration open to {} at " + PATH, props.allow());
    }

    @PostMapping(path = PATH, consumes = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Object> register(@RequestBody RegistrationService.Announcement announcement,
                                           HttpServletRequest req) {
        String from = req.getRemoteAddr();
        InetAddress address = Network.literal(from);
        if (address == null || allow.stream().noneMatch(n -> n.contains(address))) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of("error", allow.isEmpty()
                    ? "registration is off on this control centre" : from + " may not register here"));
        }
        Audit.actor("agent@" + from);
        try {
            return ResponseEntity.ok(registration.register(from, announcement));
        } finally {
            Audit.clear();
        }
    }
}
