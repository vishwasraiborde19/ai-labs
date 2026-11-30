package com.ailabs.vmadmin.config;

import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code vmadmin.registration}: worker agents installed with {@code --auth network} announce themselves on
 * {@code POST /register} and appear in the fleet without a token.
 *
 * @param allow addresses or CIDRs registrations are accepted from; empty (default) turns registration off
 * @param group fleet group given to hosts that registered themselves
 */
@ConfigurationProperties(prefix = "vmadmin.registration")
public record RegistrationProperties(List<String> allow, String group) {

    public RegistrationProperties {
        allow = allow != null ? allow.stream().map(String::trim).filter(s -> !s.isEmpty()).toList() : List.of();
        group = group == null || group.isBlank() ? "registered" : group.trim();
    }
}
