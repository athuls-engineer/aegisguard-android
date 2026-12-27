package org.aegisguard.android;

import java.io.IOException;
import java.util.Locale;

/**
 * Targeted regression unit tests for v3.1.14 / v3.1.15 audit hardening fixes.
 */
public class AegisAuditUnitTest {

    private static int passed = 0;
    private static int failed = 0;

    private static void check(String name, boolean cond) {
        if (cond) {
            passed++;
            System.out.println("  [PASS] " + name);
        } else {
            failed++;
            System.out.println("  [FAIL] " + name);
        }
    }

    private static byte[] buildDnsResponse(int txId, String domain, int qType, int ansType, byte[] rdata, int ttlSec) {
        String[] labels = domain.split("\\.");
        int qnameLen = 1;
        for (String l : labels) qnameLen += 1 + l.length();
        int ansLen = (rdata != null) ? (12 + rdata.length) : 0;
        byte[] p = new byte[12 + qnameLen + 4 + ansLen];
        p[0] = (byte) ((txId >> 8) & 0xFF);
        p[1] = (byte) (txId & 0xFF);
        p[2] = (byte) 0x81; p[3] = (byte) 0x80; // QR=1, RD=1, RA=1, NOERROR
        p[4] = 0; p[5] = 1;
        p[6] = 0; p[7] = (byte) (rdata != null ? 1 : 0);
        int pos = 12;
        for (String l : labels) {
            p[pos++] = (byte) l.length();
            for (int i = 0; i < l.length(); i++) p[pos++] = (byte) l.charAt(i);
        }
        p[pos++] = 0;
        p[pos++] = (byte) ((qType >> 8) & 0xFF); p[pos++] = (byte) (qType & 0xFF);
        p[pos++] = 0; p[pos++] = 1; // IN
        if (rdata != null) {
            p[pos++] = (byte) 0xC0; p[pos++] = 0x0C;
            p[pos++] = (byte) ((ansType >> 8) & 0xFF); p[pos++] = (byte) (ansType & 0xFF);
            p[pos++] = 0; p[pos++] = 1; // IN
            p[pos++] = (byte) ((ttlSec >> 24) & 0xFF);
            p[pos++] = (byte) ((ttlSec >> 16) & 0xFF);
            p[pos++] = (byte) ((ttlSec >> 8) & 0xFF);
            p[pos++] = (byte) (ttlSec & 0xFF);
            p[pos++] = (byte) ((rdata.length >> 8) & 0xFF);
            p[pos++] = (byte) (rdata.length & 0xFF);
            System.arraycopy(rdata, 0, p, pos, rdata.length);
        }
        return p;
    }

    public static void main(String[] args) {
        System.out.println("=== AegisAuditUnitTest (v3.1.15) ===");

        // 1. matchesQuestion()
        byte[] respA = buildDnsResponse(0x1234, "example.com", 1, 1, new byte[]{93, (byte)184, (byte)216, 34}, 120);
        check("matchesQuestion exact match", DnsPacketParser.matchesQuestion(respA, "example.com", 1));
        check("matchesQuestion case-insensitive", DnsPacketParser.matchesQuestion(respA, "EXAMPLE.COM.", 1));
        check("matchesQuestion rejects wrong domain", !DnsPacketParser.matchesQuestion(respA, "evil.com", 1));
        check("matchesQuestion rejects wrong qtype", !DnsPacketParser.matchesQuestion(respA, "example.com", 28));
        byte[] queryFlag = respA.clone(); queryFlag[2] = 0x01;
        check("matchesQuestion rejects QR=0 query", !DnsPacketParser.matchesQuestion(queryFlag, "example.com", 1));

        // 2. extractMinAnswerTtlSeconds()
        check("extractMinAnswerTtlSeconds valid", DnsPacketParser.extractMinAnswerTtlSeconds(respA) == 120);
        byte[] emptyResp = buildDnsResponse(0x1234, "example.com", 1, 1, null, 0);
        check("extractMinAnswerTtlSeconds empty == -1", DnsPacketParser.extractMinAnswerTtlSeconds(emptyResp) == -1);

        // 3. hasValidIpAnswer()
        check("hasValidIpAnswer valid IPv4", DnsPacketParser.hasValidIpAnswer(respA, 1));
        byte[] sinkResp = buildDnsResponse(0x1234, "ads.example.com", 1, 1, new byte[]{0, 0, 0, 0}, 60);
        check("hasValidIpAnswer rejects 0.0.0.0", !DnsPacketParser.hasValidIpAnswer(sinkResp, 1));
        byte[] httpsResp = buildDnsResponse(0x1234, "www.google.com", 65, 65, new byte[]{0, 1, 0}, 300);
        check("hasValidIpAnswer accepts Type 65 HTTPS", DnsPacketParser.hasValidIpAnswer(httpsResp, 65));

        // 4. Snooze auto-resume
        FilterEngine.pauseUntilTimestamp = System.currentTimeMillis() - 1000L;
        FilterEngine.isPaused = true;
        FilterEngine.MatchResult afterExpire = FilterEngine.evaluate("doubleclick.net");
        check("Snooze auto-resumes when expired", afterExpire.isBlocked() && !FilterEngine.isPaused);

        // 5. Snooze active while unexpired
        FilterEngine.pauseUntilTimestamp = System.currentTimeMillis() + 60_000L;
        FilterEngine.isPaused = true;
        check("Snooze bypasses while unexpired", !FilterEngine.evaluate("doubleclick.net").isBlocked());
        FilterEngine.isPaused = false;
        FilterEngine.pauseUntilTimestamp = 0L;

        // 6. Turkish locale safety
        Locale origLocale = Locale.getDefault();
        try {
            Locale.setDefault(new Locale("tr", "TR"));
            check("Turkish locale keeps essential I.YTIMG.COM clean", !FilterEngine.evaluate("I.YTIMG.COM").isBlocked());
            check("Turkish locale blocks ADSERVICE.GOOGLE.COM", FilterEngine.evaluate("ADSERVICE.GOOGLE.COM").isBlocked());
        } finally {
            Locale.setDefault(origLocale);
        }

        // 7. Essential whitelist hardening
        check("polyfill.io not essential", !FilterEngine.isEssentialService("polyfill.io"));
        check("cloudflareinsights.com not essential", !FilterEngine.isEssentialService("cloudflareinsights.com"));
        check("conviva.com not essential", !FilterEngine.isEssentialService("conviva.com"));
        check("youtube.com is essential", FilterEngine.isEssentialService("youtube.com"));
        check("s.youtube.com is essential", FilterEngine.isEssentialService("s.youtube.com"));
        check("google.com is essential", FilterEngine.isEssentialService("google.com"));
        check("github.com is essential", FilterEngine.isEssentialService("github.com"));
        check("wikipedia.org is essential", FilterEngine.isEssentialService("wikipedia.org"));
        check("amazon.in is essential", FilterEngine.isEssentialService("amazon.in"));
        check("flipkart.com is essential", FilterEngine.isEssentialService("flipkart.com"));

        // 8. Cache invalidation callback (no reflection)
        final boolean[] cbFired = { false };
        FilterEngine.setCacheInvalidationCallback(new Runnable() {
            @Override public void run() { cbFired[0] = true; }
        });
        FilterEngine.addCustomWhitelist(null, "unit-test-allow.example");
        FilterEngine.removeCustomRule(null, "unit-test-allow.example");
        FilterEngine.setCacheInvalidationCallback(null);
        check("Cache invalidation callback fires without reflection", cbFired[0]);

        // 9. DynamicFeedParser rejects non-HTTPS
        boolean rejectedHttp = false;
        try {
            DynamicFeedParser.downloadAndParseFeed("http://example.com/hosts.txt",
                DynamicFeedParser.FeedMode.AD_ONLY, new DynamicFeedParser.ParsedThreatBundle());
        } catch (IOException e) {
            rejectedHttp = e.getMessage() != null && e.getMessage().contains("non-HTTPS");
        }
        check("DynamicFeedParser rejects non-HTTPS URL", rejectedHttp);

        // 10. DynamicFeedParser domain extraction & zero-breakage guards
        check("extractDomain parses Adblock syntax", "ads.evil-example.org".equals(DynamicFeedParser.extractDomain("||ads.evil-example.org^")));
        check("extractDomain parses hosts syntax", "tracker.evil-example.org".equals(DynamicFeedParser.extractDomain("0.0.0.0 tracker.evil-example.org")));
        check("extractDomain rejects URL path rules", DynamicFeedParser.extractDomain("||example.com/ads/banner.js") == null);
        check("isSafeDynamicDomain rejects youtube.com", !DynamicFeedParser.isSafeDynamicDomain("youtube.com"));
        check("isSafeDynamicDomain rejects gov.in", !DynamicFeedParser.isSafeDynamicDomain("tax.gov.in"));
        check("isSafeDynamicDomain rejects edu", !DynamicFeedParser.isSafeDynamicDomain("mit.edu"));
        check("isSafeDynamicDomain rejects www. subdomain", !DynamicFeedParser.isSafeDynamicDomain("www.randomsite.org"));
        check("isSafeDynamicDomain accepts unknown ad host", DynamicFeedParser.isSafeDynamicDomain("bannerx.unknown-adnet.example"));

        // 11. DynamicFeedParser section categorization & @@|| exception precedence
        try {
            String sampleFeed =
                "! Source name: Privacy Trackers\n" +
                "||telemetry-foo.unknown-net.example^\n" +
                "! Source name: Fingerprinting\n" +
                "||fp-check.unknown-net.example^\n" +
                "! Source name: Ads\n" +
                "||adbox.unknown-net.example^\n" +
                "@@||adbox.unknown-net.example^\n";
            DynamicFeedParser.ParsedThreatBundle bundle = new DynamicFeedParser.ParsedThreatBundle();
            DynamicFeedParser.parseFeedStream(
                new java.io.ByteArrayInputStream(sampleFeed.getBytes(java.nio.charset.StandardCharsets.UTF_8)),
                DynamicFeedParser.FeedMode.ADGUARD_MULTI, bundle);
            bundle.finalizeCategories();
            check("Feed parses tracker category", bundle.trackers.contains("telemetry-foo.unknown-net.example"));
            check("Feed parses fingerprint category", bundle.fingerprints.contains("fp-check.unknown-net.example"));
            check("Feed exception overrides block", !bundle.ads.contains("adbox.unknown-net.example") && bundle.exceptions.contains("adbox.unknown-net.example"));
        } catch (Exception e) {
            check("Feed stream parse threw unexpected exception", false);
        }

        // 12. Sinkhole & NODATA synthesis
        DnsPacketParser.DnsQueryInfo qInfo = new DnsPacketParser.DnsQueryInfo(
            4, 20, new byte[]{10,99,0,1}, new byte[]{10,99,0,2}, 12345, 53, 0x2222,
            "example.com", DnsPacketParser.TYPE_AAAA, 28, emptyResp.length, emptyResp.length - 12);
        byte[] ipPkt = DnsPacketParser.buildTunResponsePacket(qInfo, emptyResp);
        byte[] nodata = DnsPacketParser.createNodataDnsPayload(ipPkt, ipPkt.length, qInfo);
        check("createNodataDnsPayload ANCOUNT == 0", nodata != null && nodata[6] == 0 && nodata[7] == 0);

        System.out.println("====================================");
        System.out.printf("Results: %d passed, %d failed%n", passed, failed);
        if (failed > 0) System.exit(1);
    }
}
