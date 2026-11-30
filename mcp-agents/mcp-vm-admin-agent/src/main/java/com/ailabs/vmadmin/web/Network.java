package com.ailabs.vmadmin.web;

import java.net.InetAddress;

/** One entry of an allow list: an address or a CIDR block, such as {@code 192.168.1.0/24}. */
record Network(byte[] base, int prefix) {

    static Network parse(String text) {
        int slash = text.indexOf('/');
        InetAddress a = literal(slash < 0 ? text : text.substring(0, slash));
        if (a == null) {
            throw new IllegalArgumentException("not an IP address or CIDR: " + text);
        }
        int bits = a.getAddress().length * 8;
        int prefix = bits;
        if (slash >= 0) {
            try {
                prefix = Integer.parseInt(text.substring(slash + 1));
            } catch (NumberFormatException e) {
                prefix = -1;
            }
            if (prefix < 0 || prefix > bits) {
                throw new IllegalArgumentException("bad prefix length in " + text);
            }
        }
        return new Network(a.getAddress(), prefix);
    }

    /** The address written as text, without any name lookup; null if it is not one. */
    static InetAddress literal(String text) {
        try {
            return text == null ? null : InetAddress.ofLiteral(text);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    boolean contains(InetAddress address) {
        byte[] other = address.getAddress();
        if (other.length != base.length) {
            return false;
        }
        for (int bit = 0; bit < prefix; bit++) {
            int mask = 0x80 >> (bit % 8);
            if ((other[bit / 8] & mask) != (base[bit / 8] & mask)) {
                return false;
            }
        }
        return true;
    }
}
