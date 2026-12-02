package dev.llmcosttracker.config;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.InetSocketAddress;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;

/** TRACKER_TRUSTED_PROXIES: forwarded headers are believed only from listed proxies. */
class ClientAddressTest {

    private static MockServerHttpRequest from(String peer, String... forwardedFor) {
        MockServerHttpRequest.BaseBuilder<?> b = MockServerHttpRequest.post("http://tracker/api/auth/login")
                .remoteAddress(new InetSocketAddress(peer, 40000));
        for (String xff : forwardedFor) {
            b.header("X-Forwarded-For", xff);
        }
        return b.build();
    }

    @Test
    void withNoTrustedProxiesForwardedHeadersAreIgnored() {
        ClientAddress c = new ClientAddress((String) null);

        assertThat(c.clientIp(from("198.51.100.9", "203.0.113.1"))).isEqualTo("198.51.100.9");
        assertThat(c.isHttps(MockServerHttpRequest.get("http://tracker/").header("X-Forwarded-Proto", "https")
                .remoteAddress(new InetSocketAddress("198.51.100.9", 1)).build())).isFalse();
    }

    @Test
    void anUntrustedPeerCannotSpoofItsAddress() {
        ClientAddress c = new ClientAddress("10.0.0.5");

        assertThat(c.clientIp(from("198.51.100.9", "203.0.113.1"))).isEqualTo("198.51.100.9");
    }

    @Test
    void behindATrustedProxyTheRightmostUntrustedHopIsTheClient() {
        ClientAddress c = new ClientAddress("10.0.0.0/8, 192.168.1.10");

        // Client-written entries on the left are ignored; the proxies appended the real address on the right.
        assertThat(c.clientIp(from("10.0.0.5", "1.1.1.1, 203.0.113.7"))).isEqualTo("203.0.113.7");
        // A chain of trusted proxies is skipped.
        assertThat(c.clientIp(from("10.0.0.5", "203.0.113.7, 192.168.1.10, 10.1.2.3"))).isEqualTo("203.0.113.7");
        // Several header lines count as one list, in order.
        assertThat(c.clientIp(from("10.0.0.5", "8.8.8.8", "203.0.113.8"))).isEqualTo("203.0.113.8");
        // No header: the proxy itself.
        assertThat(c.clientIp(from("10.0.0.5"))).isEqualTo("10.0.0.5");
        // Ports and brackets are tolerated.
        assertThat(c.clientIp(from("10.0.0.5", "203.0.113.9:51000"))).isEqualTo("203.0.113.9");
        assertThat(c.clientIp(from("10.0.0.5", "[2001:db8::7]:443"))).isEqualTo("2001:db8::7");
    }

    @Test
    void junkOrHostNamesStopTheWalk() {
        ClientAddress c = new ClientAddress("10.0.0.5");

        // Never resolved; the walk stops at the last trustworthy hop.
        assertThat(c.clientIp(from("10.0.0.5", "evil.example.com"))).isEqualTo("10.0.0.5");
        assertThat(c.clientIp(from("10.0.0.5", "203.0.113.7, unknown"))).isEqualTo("10.0.0.5");
        assertThat(c.clientIp(from("10.0.0.5", "999.1.1.1"))).isEqualTo("999.1.1.1");
    }

    @Test
    void ipv6AndCidr() {
        ClientAddress c = new ClientAddress("::1, fd00::/8, 172.16.0.0/12");

        assertThat(c.isTrusted("::1")).isTrue();
        assertThat(c.isTrusted("fd12:3456::1")).isTrue();
        assertThat(c.isTrusted("fe80::1")).isFalse();
        assertThat(c.isTrusted("172.31.255.255")).isTrue();
        assertThat(c.isTrusted("172.32.0.1")).isFalse();
        assertThat(c.isTrusted("999.1.1.1")).isFalse();
        assertThat(c.isTrusted("localhost")).isFalse();
    }

    @Test
    void forwardedProtoCountsOnlyFromATrustedProxy() {
        ClientAddress c = new ClientAddress("10.0.0.5");
        MockServerHttpRequest viaProxy = MockServerHttpRequest.get("http://tracker/")
                .remoteAddress(new InetSocketAddress("10.0.0.5", 1)).header("X-Forwarded-Proto", "https").build();
        MockServerHttpRequest direct = MockServerHttpRequest.get("http://tracker/")
                .remoteAddress(new InetSocketAddress("198.51.100.9", 1)).header("X-Forwarded-Proto", "https").build();

        assertThat(c.isHttps(viaProxy)).isTrue();
        assertThat(c.isHttps(direct)).isFalse();
        assertThat(c.isHttps(MockServerHttpRequest.get("https://tracker/").build())).isTrue();
    }

    @Test
    void badConfigurationFailsAtStartup() {
        assertThatThrownBy(() -> new ClientAddress("proxy.internal")).hasMessageContaining("TRACKER_TRUSTED_PROXIES");
        assertThatThrownBy(() -> new ClientAddress("10.0.0.0/40")).hasMessageContaining("TRACKER_TRUSTED_PROXIES");
        assertThatThrownBy(() -> new ClientAddress("300.0.0.1")).hasMessageContaining("TRACKER_TRUSTED_PROXIES");
    }
}
