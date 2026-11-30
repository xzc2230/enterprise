package com.ruoyi.aws.storage;

import java.net.InetAddress;

/** Public unicast only, with loopback and private unicast available to explicitly configured test endpoints. */
final class DestinationAddress {
    private DestinationAddress() {}

    static boolean allowed(InetAddress address, boolean allowLocal) {
        byte[] bytes = address.getAddress();
        if (bytes.length == 4) return ipv4(bytes, 0, allowLocal);
        if (isMapped(bytes)) return ipv4(bytes, 12, allowLocal);
        if (address.isLoopbackAddress()) return allowLocal;
        int first = Byte.toUnsignedInt(bytes[0]);
        int second = Byte.toUnsignedInt(bytes[1]);
        if ((first & 0xfe) == 0xfc) {
            // AWS provides IPv6 metadata and platform services on fd00:ec2::/32.
            return allowLocal && !(first == 0xfd && second == 0 && bytes[2] == 0x0e && bytes[3] == (byte) 0xc2);
        }
        if ((first & 0xe0) != 0x20) return false;
        if (first == 0x20) {
            if (second == 0x02) return false; // 6to4 embeds an IPv4 destination.
            if (second == 0x01) {
                int third = Byte.toUnsignedInt(bytes[2]);
                if (third <= 1 || (third == 0x0d && bytes[3] == (byte) 0xb8)) return false;
            }
        }
        return !(first == 0x3f && second == 0xff && (bytes[2] & 0xf0) == 0);
    }

    private static boolean isMapped(byte[] bytes) {
        for (int i = 0; i < 10; i++) if (bytes[i] != 0) return false;
        return bytes[10] == (byte) 255 && bytes[11] == (byte) 255;
    }

    private static boolean ipv4(byte[] bytes, int offset, boolean allowLocal) {
        int a = Byte.toUnsignedInt(bytes[offset]);
        int b = Byte.toUnsignedInt(bytes[offset + 1]);
        int c = Byte.toUnsignedInt(bytes[offset + 2]);
        int d = Byte.toUnsignedInt(bytes[offset + 3]);
        if (a == 10 || a == 127 || a == 172 && b >= 16 && b <= 31 || a == 192 && b == 168) return allowLocal;
        if (a == 0 || a >= 224 || a == 169 && b == 254 || a == 100 && b >= 64 && b <= 127) return false;
        if (a == 192 && (b == 0 && (c == 0 || c == 2) || b == 88 && c == 99)) return false;
        if (a == 198 && (b == 18 || b == 19 || b == 51 && c == 100)) return false;
        if (a == 203 && b == 0 && c == 113) return false;
        return !(a == 168 && b == 63 && c == 129 && d == 16); // Azure platform virtual IP.
    }
}
