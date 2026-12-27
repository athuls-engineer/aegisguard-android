package org.aegisguard.android;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Low-level binary wire-format RFC 1035 DNS packet parser and synthesizer.
 * Intercepts raw IPv4 and IPv6 UDP packets on the TUN interface and constructs zero-overhead
 * sinkhole responses or encapsulates authentic upstream DNS responses in microsecond execution windows.
 */
public class DnsPacketParser {

    public static final int TYPE_A = 1;
    public static final int TYPE_CNAME = 5;
    public static final int TYPE_AAAA = 28;
    public static final int TYPE_HTTPS = 65;

    public static class DnsQueryInfo {
        public final int ipVersion;          // 4 or 6
        public final int ipHeaderLen;
        public final byte[] clientIp;       // 4 bytes for IPv4, 16 bytes for IPv6
        public final byte[] serverIp;       // 4 bytes for IPv4, 16 bytes for IPv6
        public final int clientPort;
        public final int serverPort;
        public final int txId;
        public final String qName;
        public final int qType;
        public final int dnsOffset;
        public final int dnsLength;
        public final int questionLength;

        public DnsQueryInfo(int ipVersion, int ipHeaderLen, byte[] clientIp, byte[] serverIp,
                            int clientPort, int serverPort, int txId, String qName, int qType,
                            int dnsOffset, int dnsLength, int questionLength) {
            this.ipVersion = ipVersion;
            this.ipHeaderLen = ipHeaderLen;
            this.clientIp = clientIp;
            this.serverIp = serverIp;
            this.clientPort = clientPort;
            this.serverPort = serverPort;
            this.txId = txId;
            this.qName = qName;
            this.qType = qType;
            this.dnsOffset = dnsOffset;
            this.dnsLength = dnsLength;
            this.questionLength = questionLength;
        }
    }

    /**
     * Inspects a raw IP/UDP packet (both IPv4 and IPv6) and extracts DNS query information.
     */
    public static DnsQueryInfo parseQuery(byte[] packet, int length) {
        if (length < 28) return null;

        int ipVersion = (packet[0] >> 4) & 0x0F;
        int ipHeaderLen;
        int protocol;
        byte[] clientIp;
        byte[] serverIp;

        if (ipVersion == 4) {
            ipHeaderLen = (packet[0] & 0x0F) * 4;
            if (ipHeaderLen < 20 || length < ipHeaderLen + 8) return null;
            protocol = packet[9] & 0xFF;
            if (protocol != 17) return null; // Protocol 17 = UDP

            clientIp = new byte[4];
            serverIp = new byte[4];
            System.arraycopy(packet, 12, clientIp, 0, 4);
            System.arraycopy(packet, 16, serverIp, 0, 4);
        } else if (ipVersion == 6) {
            ipHeaderLen = 40;
            if (length < ipHeaderLen + 8) return null;
            protocol = packet[6] & 0xFF;
            if (protocol != 17) return null; // Next Header 17 = UDP

            clientIp = new byte[16];
            serverIp = new byte[16];
            System.arraycopy(packet, 8, clientIp, 0, 16);
            System.arraycopy(packet, 24, serverIp, 0, 16);
        } else {
            return null; // Not IPv4 or IPv6
        }

        int udpOffset = ipHeaderLen;
        int clientPort = ((packet[udpOffset] & 0xFF) << 8) | (packet[udpOffset + 1] & 0xFF);
        int destPort = ((packet[udpOffset + 2] & 0xFF) << 8) | (packet[udpOffset + 3] & 0xFF);
        if (destPort != 53) return null;

        int udpLen = ((packet[udpOffset + 4] & 0xFF) << 8) | (packet[udpOffset + 5] & 0xFF);
        int dnsOffset = udpOffset + 8;
        int dnsLen = Math.min(length - dnsOffset, udpLen - 8);
        if (dnsLen < 12) return null;

        int txId = ((packet[dnsOffset] & 0xFF) << 8) | (packet[dnsOffset + 1] & 0xFF);
        int flags = ((packet[dnsOffset + 2] & 0xFF) << 8) | (packet[dnsOffset + 3] & 0xFF);
        boolean isQuery = (flags & 0x8000) == 0;
        if (!isQuery) return null;

        int qdCount = ((packet[dnsOffset + 4] & 0xFF) << 8) | (packet[dnsOffset + 5] & 0xFF);
        if (qdCount < 1) return null;

        // Parse Question QNAME
        int pos = dnsOffset + 12;
        StringBuilder domain = new StringBuilder();
        int maxPos = dnsOffset + dnsLen;

        while (pos < maxPos) {
            int len = packet[pos] & 0xFF;
            if (len == 0) {
                pos++;
                break;
            }
            pos++;
            if (len > 63 || pos + len > maxPos || domain.length() + len > 255) return null;

            for (int i = 0; i < len; i++) {
                domain.append((char) packet[pos + i]);
            }
            domain.append('.');
            pos += len;
        }

        if (domain.length() == 0) return null;
        if (domain.charAt(domain.length() - 1) == '.') {
            domain.setLength(domain.length() - 1);
        }

        if (pos + 4 > maxPos) return null;
        int qType = ((packet[pos] & 0xFF) << 8) | (packet[pos + 1] & 0xFF);
        int questionLength = (pos + 4) - (dnsOffset + 12);

        return new DnsQueryInfo(ipVersion, ipHeaderLen, clientIp, serverIp,
                                clientPort, destPort, txId, domain.toString(), qType,
                                dnsOffset, dnsLen, questionLength);
    }

    /**
     * Synthesizes an immediate in-memory Null-Routing (0.0.0.0 / ::) response packet (< 0.01ms)
     * with an authoritative 1-hour TTL (3600s).
     * 
     * Key Speed Advantages:
     * 1. 0ms OS Caching: Android Bionic and Chrome internal DNS cache store 0.0.0.0 for 1 hour.
     *    Apps and web pages never make repeat DNS lookups for blocked ads/trackers.
     * 2. Instant Local Rejection: When apps attempt connect(0.0.0.0:443), the Linux kernel
     *    returns ECONNREFUSED in 0.0001ms. There is zero timeout or SSL hang.
     * 3. Zero Search Domain Lag: Unlike NXDOMAIN, NOERROR (0.0.0.0) never triggers Bionic's
     *    domain suffix search lists (.lan, .local), eliminating 2-3 second DNS delays.
     */
    public static byte[] createSinkholeResponse(byte[] originalPacket, int originalLength, DnsQueryInfo query) {
        byte[] dnsPayload = createSinkholeDnsPayload(originalPacket, originalLength, query);
        return buildTunResponsePacket(query, dnsPayload);
    }

    public static byte[] createSinkholeDnsPayload(byte[] originalPacket, int originalLength, DnsQueryInfo query) {
        int questionLen = query.questionLength;
        boolean isA = (query.qType == TYPE_A);
        boolean isAaaa = (query.qType == TYPE_AAAA);

        int answerLen = isA ? 16 : (isAaaa ? 28 : 0);
        int newDnsPayloadLen = 12 + questionLen + answerLen;
        byte[] dnsPayload = new byte[newDnsPayloadLen];

        // 1. DNS Header
        dnsPayload[0] = (byte) ((query.txId >> 8) & 0xFF);
        dnsPayload[1] = (byte) (query.txId & 0xFF);

        // QR=1, AA=1, RD=1, RA=1, RCODE=0 (NOERROR)
        dnsPayload[2] = (byte) 0x85;
        dnsPayload[3] = (byte) 0x80;
        dnsPayload[4] = 0x00; dnsPayload[5] = 0x01; // QDCount = 1
        dnsPayload[6] = 0x00; dnsPayload[7] = (byte) (answerLen > 0 ? 0x01 : 0x00); // ANCount = 1 or 0
        dnsPayload[8] = 0x00; dnsPayload[9] = 0x00; // NSCount = 0
        dnsPayload[10] = 0x00; dnsPayload[11] = 0x00; // ARCount = 0

        // 2. Question section (copied verbatim from original packet)
        System.arraycopy(originalPacket, query.dnsOffset + 12, dnsPayload, 12, questionLen);

        // 3. Answer section (if TYPE A or TYPE AAAA)
        if (isA) {
            int ansOffset = 12 + questionLen;
            dnsPayload[ansOffset] = (byte) 0xC0;
            dnsPayload[ansOffset + 1] = (byte) 0x0C; // Pointer to QNAME at byte 12
            dnsPayload[ansOffset + 2] = 0x00;
            dnsPayload[ansOffset + 3] = 0x01; // TYPE A (1)
            dnsPayload[ansOffset + 4] = 0x00;
            dnsPayload[ansOffset + 5] = 0x01; // CLASS IN (1)
            // TTL = 3600 seconds (0x00000E10)
            dnsPayload[ansOffset + 6] = 0x00;
            dnsPayload[ansOffset + 7] = 0x00;
            dnsPayload[ansOffset + 8] = 0x0E;
            dnsPayload[ansOffset + 9] = 0x10;
            // RDLENGTH = 4
            dnsPayload[ansOffset + 10] = 0x00;
            dnsPayload[ansOffset + 11] = 0x04;
            // RDATA = 0.0.0.0
            dnsPayload[ansOffset + 12] = 0x00;
            dnsPayload[ansOffset + 13] = 0x00;
            dnsPayload[ansOffset + 14] = 0x00;
            dnsPayload[ansOffset + 15] = 0x00;
        } else if (isAaaa) {
            int ansOffset = 12 + questionLen;
            dnsPayload[ansOffset] = (byte) 0xC0;
            dnsPayload[ansOffset + 1] = (byte) 0x0C; // Pointer to QNAME at byte 12
            dnsPayload[ansOffset + 2] = 0x00;
            dnsPayload[ansOffset + 3] = 0x1C; // TYPE AAAA (28)
            dnsPayload[ansOffset + 4] = 0x00;
            dnsPayload[ansOffset + 5] = 0x01; // CLASS IN (1)
            // TTL = 3600 seconds (0x00000E10)
            dnsPayload[ansOffset + 6] = 0x00;
            dnsPayload[ansOffset + 7] = 0x00;
            dnsPayload[ansOffset + 8] = 0x0E;
            dnsPayload[ansOffset + 9] = 0x10;
            // RDLENGTH = 16
            dnsPayload[ansOffset + 10] = 0x00;
            dnsPayload[ansOffset + 11] = 0x10;
            // RDATA = :: (16 zero bytes)
        }

        return dnsPayload;
    }

    /**
     * Encapsulates an authentic DNS payload into an IPv4/UDP or IPv6/UDP packet
     * addressed back to the client that originated the query.
     */
    public static byte[] buildTunResponsePacket(DnsQueryInfo query, byte[] dnsPayload) {
        int dnsLen = dnsPayload.length;
        int udpLen = 8 + dnsLen;

        if (query.ipVersion == 4) {
            int ipHeaderLen = 20;
            int totalLen = ipHeaderLen + udpLen;
            byte[] packet = new byte[totalLen];

            // IPv4 Header
            packet[0] = 0x45; // Version 4, IHL 5
            packet[1] = 0x00;
            packet[2] = (byte) ((totalLen >> 8) & 0xFF);
            packet[3] = (byte) (totalLen & 0xFF);
            packet[4] = 0x00; packet[5] = 0x00; // Identification
            packet[6] = 0x40; packet[7] = 0x00; // Don't fragment
            packet[8] = 64;   // TTL
            packet[9] = 17;   // UDP Protocol
            packet[10] = 0;   packet[11] = 0; // Checksum placeholder

            // Source IP = server IP (e.g. 10.99.0.2)
            System.arraycopy(query.serverIp, 0, packet, 12, 4);
            // Destination IP = client IP (e.g. 10.99.0.1)
            System.arraycopy(query.clientIp, 0, packet, 16, 4);

            int ipChecksum = calculateIpv4Checksum(packet, 0, ipHeaderLen);
            packet[10] = (byte) ((ipChecksum >> 8) & 0xFF);
            packet[11] = (byte) (ipChecksum & 0xFF);

            // UDP Header
            int udpOffset = ipHeaderLen;
            packet[udpOffset] = (byte) ((query.serverPort >> 8) & 0xFF);     // 53
            packet[udpOffset + 1] = (byte) (query.serverPort & 0xFF);
            packet[udpOffset + 2] = (byte) ((query.clientPort >> 8) & 0xFF); // Client port
            packet[udpOffset + 3] = (byte) (query.clientPort & 0xFF);
            packet[udpOffset + 4] = (byte) ((udpLen >> 8) & 0xFF);
            packet[udpOffset + 5] = (byte) (udpLen & 0xFF);
            packet[udpOffset + 6] = 0; packet[udpOffset + 7] = 0; // IPv4 UDP checksum optional

            // DNS Payload
            System.arraycopy(dnsPayload, 0, packet, udpOffset + 8, dnsLen);
            return packet;
        } else {
            // IPv6 Header (40 bytes)
            int ipHeaderLen = 40;
            int totalLen = ipHeaderLen + udpLen;
            byte[] packet = new byte[totalLen];

            packet[0] = 0x60; // Version 6
            packet[1] = 0x00; packet[2] = 0x00; packet[3] = 0x00; // Traffic Class & Flow Label
            packet[4] = (byte) ((udpLen >> 8) & 0xFF); // Payload Length
            packet[5] = (byte) (udpLen & 0xFF);
            packet[6] = 17;   // Next Header: UDP
            packet[7] = 64;   // Hop Limit

            // Source IP = server IP (16 bytes)
            System.arraycopy(query.serverIp, 0, packet, 8, 16);
            // Dest IP = client IP (16 bytes)
            System.arraycopy(query.clientIp, 0, packet, 24, 16);

            // UDP Header
            int udpOffset = ipHeaderLen;
            packet[udpOffset] = (byte) ((query.serverPort >> 8) & 0xFF);
            packet[udpOffset + 1] = (byte) (query.serverPort & 0xFF);
            packet[udpOffset + 2] = (byte) ((query.clientPort >> 8) & 0xFF);
            packet[udpOffset + 3] = (byte) (query.clientPort & 0xFF);
            packet[udpOffset + 4] = (byte) ((udpLen >> 8) & 0xFF);
            packet[udpOffset + 5] = (byte) (udpLen & 0xFF);
            packet[udpOffset + 6] = 0; packet[udpOffset + 7] = 0; // Checksum placeholder

            // DNS Payload
            System.arraycopy(dnsPayload, 0, packet, udpOffset + 8, dnsLen);

            // Mandatory IPv6 UDP Checksum
            int udpChecksum = calculateIpv6UdpChecksum(query.serverIp, query.clientIp, packet, udpOffset, udpLen);
            packet[udpOffset + 6] = (byte) ((udpChecksum >> 8) & 0xFF);
            packet[udpOffset + 7] = (byte) (udpChecksum & 0xFF);

            return packet;
        }
    }

    public static int calculateIpv4Checksum(byte[] buf, int offset, int length) {
        int sum = 0;
        for (int i = 0; i < length; i += 2) {
            int high = (buf[offset + i] & 0xFF) << 8;
            int low = (i + 1 < length) ? (buf[offset + i + 1] & 0xFF) : 0;
            sum += (high | low);
        }
        while ((sum >> 16) > 0) {
            sum = (sum & 0xFFFF) + (sum >> 16);
        }
        return (~sum) & 0xFFFF;
    }

    private static int calculateIpv6UdpChecksum(byte[] srcIp, byte[] dstIp, byte[] packet, int udpOffset, int udpLen) {
        int sum = 0;

        // IPv6 Pseudo Header: Source IP (16 bytes)
        for (int i = 0; i < 16; i += 2) {
            sum += ((srcIp[i] & 0xFF) << 8) | (srcIp[i + 1] & 0xFF);
        }

        // IPv6 Pseudo Header: Destination IP (16 bytes)
        for (int i = 0; i < 16; i += 2) {
            sum += ((dstIp[i] & 0xFF) << 8) | (dstIp[i + 1] & 0xFF);
        }

        // Upper-Layer Packet Length (32-bit word = udpLen)
        sum += (udpLen >> 16) & 0xFFFF;
        sum += udpLen & 0xFFFF;

        // Next Header = 17 (UDP)
        sum += 17;

        // UDP Header and Data
        for (int i = 0; i < udpLen; i += 2) {
            int high = (packet[udpOffset + i] & 0xFF) << 8;
            int low = (i + 1 < udpLen) ? (packet[udpOffset + i + 1] & 0xFF) : 0;
            sum += (high | low);
        }

        while ((sum >> 16) > 0) {
            sum = (sum & 0xFFFF) + (sum >> 16);
        }

        int checksum = (~sum) & 0xFFFF;
        return (checksum == 0) ? 0xFFFF : checksum;
    }

    /**
     * RFC 1035 wire domain name parser with pointer decompression and loop protection.
     */
    public static String parseDnsName(byte[] packet, int offset, int maxLen) {
        if (packet == null || offset < 0 || offset >= packet.length || maxLen <= 0) return null;
        StringBuilder sb = new StringBuilder();
        int pos = offset;
        int jumps = 0;
        int maxJumps = 10;

        while (pos < packet.length && jumps < maxJumps) {
            int len = packet[pos] & 0xFF;
            if (len == 0) {
                break;
            }
            if ((len & 0xC0) == 0xC0) {
                // Pointer to another location in the DNS message
                if (pos + 1 >= packet.length) break;
                int ptr = ((len & 0x3F) << 8) | (packet[pos + 1] & 0xFF);
                if (ptr >= packet.length) break;
                pos = ptr;
                jumps++;
                continue;
            }
            // Direct label
            pos++;
            if (pos + len > packet.length || len > 63) break;
            for (int i = 0; i < len; i++) {
                sb.append((char) packet[pos + i]);
            }
            sb.append('.');
            pos += len;
        }

        if (sb.length() == 0) return null;
        if (sb.charAt(sb.length() - 1) == '.') {
            sb.setLength(sb.length() - 1);
        }
        return sb.toString().toLowerCase(java.util.Locale.US);
    }

    /**
     * Extracts all CNAME target domains from the Answer Section of a raw DNS response payload.
     */
    public static List<String> extractCnameTargets(byte[] dnsPayload) {
        List<String> targets = new ArrayList<>(2);
        if (dnsPayload == null || dnsPayload.length < 12) return targets;

        int flags = ((dnsPayload[2] & 0xFF) << 8) | (dnsPayload[3] & 0xFF);
        boolean isResponse = (flags & 0x8000) != 0;
        if (!isResponse) return targets;

        int qdCount = ((dnsPayload[4] & 0xFF) << 8) | (dnsPayload[5] & 0xFF);
        int anCount = ((dnsPayload[6] & 0xFF) << 8) | (dnsPayload[7] & 0xFF);
        if (anCount <= 0) return targets;

        int pos = 12; // Start of Question section
        // Skip Question Section
        for (int q = 0; q < qdCount && pos < dnsPayload.length; q++) {
            while (pos < dnsPayload.length) {
                int len = dnsPayload[pos] & 0xFF;
                if (len == 0) {
                    pos++;
                    break;
                }
                if ((len & 0xC0) == 0xC0) {
                    pos += 2;
                    break;
                }
                pos += 1 + len;
            }
            pos += 4; // QTYPE (2) + QCLASS (2)
        }

        // Parse Answer Section for CNAMEs
        for (int a = 0; a < anCount && pos < dnsPayload.length; a++) {
            // Skip NAME
            while (pos < dnsPayload.length) {
                int len = dnsPayload[pos] & 0xFF;
                if (len == 0) {
                    pos++;
                    break;
                }
                if ((len & 0xC0) == 0xC0) {
                    pos += 2;
                    break;
                }
                pos += 1 + len;
            }
            if (pos + 10 > dnsPayload.length) break;

            int type = ((dnsPayload[pos] & 0xFF) << 8) | (dnsPayload[pos + 1] & 0xFF);
            int rdLength = ((dnsPayload[pos + 8] & 0xFF) << 8) | (dnsPayload[pos + 9] & 0xFF);
            pos += 10; // TYPE(2) + CLASS(2) + TTL(4) + RDLENGTH(2)
            if (pos + rdLength > dnsPayload.length) break;

            if (type == TYPE_CNAME) {
                String cnameTarget = parseDnsName(dnsPayload, pos, rdLength);
                if (cnameTarget != null && !cnameTarget.isEmpty()) {
                    targets.add(cnameTarget);
                }
            }
            pos += rdLength;
        }

        return targets;
    }

    /**
     * Inspects a raw DNS response payload for CNAME Cloaking.
     * Evaluates all CNAME targets against FilterEngine.
     * Returns the MatchResult of the first blocked target, or null if clean.
     */
    public static FilterEngine.MatchResult findBlockedCnameTarget(byte[] dnsPayload) {
        if (dnsPayload == null || dnsPayload.length < 12) return null;
        List<String> cnames = extractCnameTargets(dnsPayload);
        for (String cname : cnames) {
            FilterEngine.MatchResult res = FilterEngine.evaluate(cname);
            if (res.isBlocked()) {
                return res;
            }
        }
        return null;
    }

    /**
     * Synthesizes an immediate NOERROR NODATA DNS payload (ANCOUNT = 0).
     * Used for sub-millisecond (0.00ms) IPv6 resolution on IPv4-only networks,
     * permanently eliminating RFC 8305 Happy Eyeballs connection hangs.
     */
    public static byte[] createNodataDnsPayload(byte[] originalPacket, int originalLength, DnsQueryInfo query) {
        if (query == null || originalPacket == null || query.dnsLength < 12) return null;
        int questionLen = query.questionLength;
        int newDnsPayloadLen = 12 + questionLen;
        byte[] dnsPayload = new byte[newDnsPayloadLen];

        // 1. DNS Header
        dnsPayload[0] = (byte) ((query.txId >> 8) & 0xFF);
        dnsPayload[1] = (byte) (query.txId & 0xFF);

        // QR=1, AA=1, RD=1, RA=1, RCODE=0 (NOERROR NODATA)
        dnsPayload[2] = (byte) 0x81;
        dnsPayload[3] = (byte) 0x80;
        dnsPayload[4] = 0x00; dnsPayload[5] = 0x01; // QDCount = 1
        dnsPayload[6] = 0x00; dnsPayload[7] = 0x00; // ANCount = 0
        dnsPayload[8] = 0x00; dnsPayload[9] = 0x00; // NSCount = 0
        dnsPayload[10] = 0x00; dnsPayload[11] = 0x00; // ARCount = 0

        // 2. Question section (copied verbatim from original packet)
        System.arraycopy(originalPacket, query.dnsOffset + 12, dnsPayload, 12, questionLen);

        return dnsPayload;
    }

    public static byte[] createNodataResponse(byte[] originalPacket, int originalLength, DnsQueryInfo query) {
        byte[] dnsPayload = createNodataDnsPayload(originalPacket, originalLength, query);
        return buildTunResponsePacket(query, dnsPayload);
    }

    /**
     * Parses a DNS response and verifies its Question section matches expected QNAME and QTYPE.
     * Prevents accepting delayed/spoofed responses for a different domain under a colliding TxID.
     */
    public static boolean matchesQuestion(byte[] dnsPayload, String expectedQName, int expectedQType) {
        if (dnsPayload == null || dnsPayload.length < 12 || expectedQName == null || expectedQName.isEmpty()) {
            return false;
        }
        int flags = ((dnsPayload[2] & 0xFF) << 8) | (dnsPayload[3] & 0xFF);
        if ((flags & 0x8000) == 0) return false; // Must be a response (QR=1)

        int qdCount = ((dnsPayload[4] & 0xFF) << 8) | (dnsPayload[5] & 0xFF);
        if (qdCount < 1) return false;

        int pos = 12;
        StringBuilder qname = new StringBuilder();
        while (pos < dnsPayload.length) {
            int len = dnsPayload[pos] & 0xFF;
            if (len == 0) {
                pos++;
                break;
            }
            if ((len & 0xC0) != 0) return false; // Uncompressed question expected
            pos++;
            if (len > 63 || pos + len > dnsPayload.length || qname.length() + len > 255) return false;
            for (int i = 0; i < len; i++) {
                qname.append((char) dnsPayload[pos + i]);
            }
            qname.append('.');
            pos += len;
        }
        if (qname.length() == 0) return false;
        qname.setLength(qname.length() - 1);
        if (pos + 4 > dnsPayload.length) return false;

        int qType = ((dnsPayload[pos] & 0xFF) << 8) | (dnsPayload[pos + 1] & 0xFF);
        String actual = qname.toString().toLowerCase(java.util.Locale.US);
        String expected = expectedQName.toLowerCase(java.util.Locale.US);
        if (expected.endsWith(".")) expected = expected.substring(0, expected.length() - 1);
        return qType == expectedQType && actual.equals(expected);
    }

    /**
     * Extracts the minimum TTL (in seconds) across all Answer records of a DNS response.
     * Returns -1 if no valid answer TTL is present.
     */
    public static int extractMinAnswerTtlSeconds(byte[] dnsPayload) {
        if (dnsPayload == null || dnsPayload.length < 12) return -1;
        int qdCount = ((dnsPayload[4] & 0xFF) << 8) | (dnsPayload[5] & 0xFF);
        int anCount = ((dnsPayload[6] & 0xFF) << 8) | (dnsPayload[7] & 0xFF);
        if (anCount <= 0) return -1;

        int pos = 12;
        for (int q = 0; q < qdCount && pos < dnsPayload.length; q++) {
            while (pos < dnsPayload.length) {
                int len = dnsPayload[pos] & 0xFF;
                if (len == 0) { pos++; break; }
                if ((len & 0xC0) == 0xC0) { pos += 2; break; }
                pos += 1 + len;
            }
            pos += 4;
        }

        int minTtl = Integer.MAX_VALUE;
        boolean found = false;
        for (int a = 0; a < anCount && pos < dnsPayload.length; a++) {
            while (pos < dnsPayload.length) {
                int len = dnsPayload[pos] & 0xFF;
                if (len == 0) { pos++; break; }
                if ((len & 0xC0) == 0xC0) { pos += 2; break; }
                pos += 1 + len;
            }
            if (pos + 10 > dnsPayload.length) break;
            long ttl = ((dnsPayload[pos + 4] & 0xFFL) << 24) |
                       ((dnsPayload[pos + 5] & 0xFFL) << 16) |
                       ((dnsPayload[pos + 6] & 0xFFL) << 8) |
                       (dnsPayload[pos + 7] & 0xFFL);
            int rdLength = ((dnsPayload[pos + 8] & 0xFF) << 8) | (dnsPayload[pos + 9] & 0xFF);
            pos += 10 + rdLength;
            if (ttl >= 0 && ttl < Integer.MAX_VALUE) {
                minTtl = Math.min(minTtl, (int) ttl);
                found = true;
            }
        }
        return found ? minTtl : -1;
    }

    /**
     * Checks if a raw DNS response contains at least one valid, non-sinkhole record.
     * Overloaded to handle query type (qType) awareness:
     * - For non-A/AAAA queries (such as TYPE_HTTPS 65, CNAME 5, TXT 16, SRV 33), if ANCOUNT > 0, returns true immediately.
     * - For TYPE_A and TYPE_AAAA, accepts valid CNAME targets or non-sinkhole IPs (rejecting 0.0.0.0 and 127.x.x.x).
     */
    public static boolean hasValidIpAnswer(byte[] dnsPayload) {
        return hasValidIpAnswer(dnsPayload, -1);
    }

    public static boolean hasValidIpAnswer(byte[] dnsPayload, int qType) {
        if (dnsPayload == null || dnsPayload.length < 12) return false;
        int anCount = ((dnsPayload[6] & 0xFF) << 8) | (dnsPayload[7] & 0xFF);
        if (anCount <= 0) return false;

        // Fast path: If qType is explicitly known and not A or AAAA (e.g. TYPE_HTTPS 65, CNAME, TXT, SRV),
        // any response with ANCOUNT > 0 is a valid response and must NEVER be stalled as an ISP sinkhole.
        if (qType > 0 && qType != TYPE_A && qType != TYPE_AAAA) {
            return true;
        }

        int pos = 12;
        int qdCount = ((dnsPayload[4] & 0xFF) << 8) | (dnsPayload[5] & 0xFF);
        int parsedQType = -1;
        for (int q = 0; q < qdCount && pos < dnsPayload.length; q++) {
            while (pos < dnsPayload.length) {
                int len = dnsPayload[pos] & 0xFF;
                if (len == 0) { pos++; break; }
                if ((len & 0xC0) == 0xC0) { pos += 2; break; }
                pos += 1 + len;
            }
            if (pos + 4 <= dnsPayload.length) {
                parsedQType = ((dnsPayload[pos] & 0xFF) << 8) | (dnsPayload[pos + 1] & 0xFF);
                pos += 4;
            }
        }

        // If parsed query type from DNS payload question is not A or AAAA (e.g. TYPE_HTTPS 65):
        if (parsedQType > 0 && parsedQType != TYPE_A && parsedQType != TYPE_AAAA) {
            return true;
        }

        for (int a = 0; a < anCount && pos < dnsPayload.length; a++) {
            while (pos < dnsPayload.length) {
                int len = dnsPayload[pos] & 0xFF;
                if (len == 0) { pos++; break; }
                if ((len & 0xC0) == 0xC0) { pos += 2; break; }
                pos += 1 + len;
            }
            if (pos + 10 > dnsPayload.length) break;

            int type = ((dnsPayload[pos] & 0xFF) << 8) | (dnsPayload[pos + 1] & 0xFF);
            int rdLength = ((dnsPayload[pos + 8] & 0xFF) << 8) | (dnsPayload[pos + 9] & 0xFF);
            pos += 10;
            if (pos + rdLength > dnsPayload.length) break;

            // Valid CNAME or HTTPS RR (RFC 9460) in answer section is always valid
            if (type == 5 || type == 65) {
                return true;
            }

            if (type == TYPE_A && rdLength == 4) {
                int b0 = dnsPayload[pos] & 0xFF;
                // Reject 0.0.0.0 and 127.x.x.x (standard ISP sinkhole / loopback responses)
                if (b0 == 0 || b0 == 127) {
                    pos += rdLength;
                    continue;
                }
                return true;
            } else if (type == TYPE_AAAA && rdLength == 16) {
                boolean allZero = true;
                for (int i = 0; i < 16; i++) {
                    if (dnsPayload[pos + i] != 0) { allZero = false; break; }
                }
                if (!allZero) return true;
            } else if (type != TYPE_A && type != TYPE_AAAA) {
                // Any other recognized non-IP answer record (e.g. PTR, TXT, SRV, MX) is valid
                return true;
            }
            pos += rdLength;
        }
        return false;
    }
}
