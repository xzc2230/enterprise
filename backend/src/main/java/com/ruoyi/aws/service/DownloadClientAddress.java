package com.ruoyi.aws.service;

import jakarta.servlet.http.HttpServletRequest;
import org.apache.http.conn.util.InetAddressUtils;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

@Component
class DownloadClientAddress {
    private static final Pattern IPV6_LITERAL=Pattern.compile("[0-9a-fA-F:.]{2,45}");
    private static final Pattern DNS_NAME=Pattern.compile("[a-zA-Z0-9-]+(?:\\.[a-zA-Z0-9-]+)*");
    private final List<String> proxies;

    DownloadClientAddress(@Value("${aws.download.trusted-proxies:}") String configured) {
        proxies=configured.isBlank()?List.of():Arrays.stream(configured.split(",",-1)).map(String::trim).toList();
        for (String proxy:proxies) {
            if (literal(proxy)==null && !DNS_NAME.matcher(proxy).matches())
                throw new IllegalStateException("Configure exact ingress proxy addresses or DNS names");
        }
    }

    String resolve(HttpServletRequest request) {
        String remote=request.getRemoteAddr();
        var peer=literal(remote);
        var headers=request.getHeaders("X-Forwarded-For");
        if (peer==null || !headers.hasMoreElements() || !trusted(peer)) return remote;
        while (headers.hasMoreElements()) {
            for (String field:headers.nextElement().split(",")) {
                var client=literal(field.trim());
                if (client!=null) return client.getHostAddress();
            }
        }
        return remote;
    }

    private boolean trusted(InetAddress peer) {
        for (String proxy:proxies) {
            try {
                if (Arrays.asList(InetAddress.getAllByName(proxy)).contains(peer)) return true;
            } catch (UnknownHostException unavailable) {
                // An unavailable operator-configured proxy identity grants no forwarding authority.
            }
        }
        return false;
    }

    private static InetAddress literal(String value) {
        if (value==null || !(InetAddressUtils.isIPv4Address(value)
                || value.indexOf(':')>=0 && IPV6_LITERAL.matcher(value).matches())) return null;
        try {
            // Only an IPv4 literal or a colon-containing IPv6 candidate reaches this parser. Header names never reach DNS.
            return InetAddress.getByName(value);
        } catch (UnknownHostException malformed) { return null; }
    }
}
