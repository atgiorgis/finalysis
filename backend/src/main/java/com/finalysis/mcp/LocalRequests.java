package com.finalysis.mcp;

import jakarta.servlet.http.HttpServletRequest;
import java.net.InetAddress;
import java.net.UnknownHostException;

/**
 * Whether a request came from this computer to the app's own listener: plain HTTP (the phone listener is HTTPS), from
 * a loopback address, to a loopback address. Decided from the connection, never from a header.
 */
final class LocalRequests {

    private LocalRequests() {
    }

    static boolean isLocal(HttpServletRequest request) {
        return !request.isSecure() && loopback(request.getRemoteAddr()) && loopback(request.getLocalAddr());
    }

    /** The container gives address literals, so nothing is looked up. */
    private static boolean loopback(String address) {
        if (address == null || address.isBlank() || !address.matches("[0-9A-Fa-f:.\\[\\]%]+")) {
            return false;
        }
        try {
            return InetAddress.getByName(address).isLoopbackAddress();
        } catch (UnknownHostException e) {
            return false;
        }
    }
}
