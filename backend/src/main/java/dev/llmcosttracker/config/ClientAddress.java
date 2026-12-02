package dev.llmcosttracker.config;

import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.stereotype.Component;

/**
 * The real client behind {@code TRACKER_TRUSTED_PROXIES}: the login rate limit's IP, and whether the browser used
 * HTTPS (for the session cookie's Secure flag).
 *
 * <p>{@code X-Forwarded-For} and {@code X-Forwarded-Proto} are only believed when the TCP peer is a listed proxy;
 * otherwise any client could send them to dodge the rate limit. With trusted proxies, the client is the rightmost
 * {@code X-Forwarded-For} entry that is not itself a trusted proxy (entries further left were written by the client
 * and can be forged). Entries must be IP literals: anything else stops the walk, and no name is ever resolved.
 */
@Component
public class ClientAddress {

    /** IPv4 or IPv6 literal, optionally with a /prefix (no host names: nothing here may trigger a DNS lookup). */
    private static final Pattern IP_LITERAL = Pattern.compile(
            "^(?:\\d{1,3}(?:\\.\\d{1,3}){3}|[0-9A-Fa-f:]*:[0-9A-Fa-f:.]*)(?:/\\d{1,3})?$");

    /** A network: address bytes and prefix length in bits. */
    record Cidr(byte[] network, int prefix) {

        static Cidr parse(String entry) {
            int slash = entry.indexOf('/');
            byte[] addr = bytes(slash < 0 ? entry : entry.substring(0, slash));
            int max = addr.length * 8;
            int prefix = slash < 0 ? max : Integer.parseInt(entry.substring(slash + 1));
            if (prefix < 0 || prefix > max) {
                throw new IllegalArgumentException("bad prefix");
            }
            return new Cidr(addr, prefix);
        }

        boolean contains(byte[] addr) {
            if (addr.length != network.length) {
                return false;
            }
            int full = prefix / 8;
            for (int i = 0; i < full; i++) {
                if (addr[i] != network[i]) {
                    return false;
                }
            }
            int rest = prefix % 8;
            if (rest == 0) {
                return true;
            }
            int mask = 0xFF << (8 - rest) & 0xFF;
            return (addr[full] & mask) == (network[full] & mask);
        }
    }

    private final List<Cidr> trusted;

    @org.springframework.beans.factory.annotation.Autowired
    public ClientAddress(TrackerProperties props) {
        this(props.trustedProxies());
    }

    ClientAddress(String trustedProxies) {
        List<Cidr> list = new ArrayList<>();
        if (trustedProxies != null) {
            for (String raw : trustedProxies.split(",")) {
                String entry = raw.trim();
                if (entry.isEmpty()) {
                    continue;
                }
                if (!IP_LITERAL.matcher(entry).matches()) {
                    throw new IllegalArgumentException(
                            "Invalid TRACKER_TRUSTED_PROXIES entry (use IP addresses or CIDR ranges): " + entry);
                }
                try {
                    list.add(Cidr.parse(entry));
                } catch (IllegalArgumentException e) {
                    throw new IllegalArgumentException(
                            "Invalid TRACKER_TRUSTED_PROXIES entry (use IP addresses or CIDR ranges): " + entry);
                }
            }
        }
        this.trusted = List.copyOf(list);
    }

    /** The client IP for rate limiting. */
    public String clientIp(ServerHttpRequest request) {
        String peer = peer(request);
        if (!isTrusted(peer)) {
            return peer;
        }
        List<String> hops = new ArrayList<>();
        for (String header : request.getHeaders().getOrEmpty("X-Forwarded-For")) {
            for (String part : header.split(",")) {
                hops.add(part.trim());
            }
        }
        String candidate = peer;
        for (int i = hops.size() - 1; i >= 0; i--) {
            String hop = normalise(hops.get(i));
            if (hop == null) {
                break; // not an IP literal: trust nothing further left
            }
            candidate = hop;
            if (!isTrusted(hop)) {
                return hop;
            }
        }
        return candidate;
    }

    /** True if the browser used HTTPS: the request itself, or {@code X-Forwarded-Proto} from a trusted proxy. */
    public boolean isHttps(ServerHttpRequest request) {
        if ("https".equalsIgnoreCase(request.getURI().getScheme())) {
            return true;
        }
        if (!isTrusted(peer(request))) {
            return false;
        }
        String proto = request.getHeaders().getFirst("X-Forwarded-Proto");
        if (proto == null) {
            return false;
        }
        String first = proto.split(",")[0].trim(); // the client-facing hop
        return "https".equalsIgnoreCase(first);
    }

    boolean isTrusted(String ip) {
        if (ip == null || trusted.isEmpty() || !IP_LITERAL.matcher(ip).matches()) {
            return false;
        }
        byte[] addr;
        try {
            addr = bytes(ip);
        } catch (IllegalArgumentException e) {
            return false; // malformed literal: not trusted
        }
        for (Cidr c : trusted) {
            if (c.contains(addr)) {
                return true;
            }
        }
        return false;
    }

    /** Bytes of an IP literal. Only called on strings that passed {@link #IP_LITERAL}, so no DNS lookup happens. */
    static byte[] bytes(String literal) {
        if (!IP_LITERAL.matcher(literal).matches() || literal.contains("/")) {
            throw new IllegalArgumentException("not an IP literal");
        }
        if (!literal.contains(":")) {
            for (String octet : literal.split("\\.")) {
                if (Integer.parseInt(octet) > 255) {
                    throw new IllegalArgumentException("not an IP literal"); // else Java would try it as a host name
                }
            }
        }
        try {
            return InetAddress.getByName(literal).getAddress();
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("not an IP literal", e);
        }
    }

    private static String peer(ServerHttpRequest request) {
        InetSocketAddress remote = request.getRemoteAddress();
        if (remote == null) {
            return "unknown";
        }
        return remote.getAddress() != null ? remote.getAddress().getHostAddress() : remote.getHostString();
    }

    /** "[::1]:443" → "::1", "203.0.113.7:51000" → "203.0.113.7"; null if not an IP literal. */
    static String normalise(String hop) {
        String h = hop;
        if (h.startsWith("[")) {
            int end = h.indexOf(']');
            if (end < 0) {
                return null;
            }
            h = h.substring(1, end);
        } else if (h.indexOf(':') > 0 && h.indexOf(':') == h.lastIndexOf(':') && h.contains(".")) {
            h = h.substring(0, h.indexOf(':')); // IPv4 with a port
        }
        return !h.isEmpty() && !h.contains("/") && IP_LITERAL.matcher(h).matches() ? h : null;
    }
}
