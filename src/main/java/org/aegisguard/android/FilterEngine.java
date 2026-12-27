package org.aegisguard.android;

import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.Set;

/**
 * High-performance, zero-allocation in-memory Trie/HashSet matching engine
 * for systemwide ad, popup, tracker, and fingerprinting neutralization.
 * 
 * Suffix Walk Algorithm:
 * Evaluates exact match, parent domains, and subdomains in O(k) time where k is number of labels.
 * If 'doubleclick.net' is blocked, all 'pubads.g.doubleclick.net', 'ad.doubleclick.net', etc.
 * are blocked with 0 bytes downloaded and sub-microsecond latency.
 */
public class FilterEngine {

    public enum Decision {
        CLEAN,
        BLOCK_AD,
        BLOCK_POPUP,
        BLOCK_TRACKER,
        BLOCK_FINGERPRINT,
        BLOCK_OEM,
        BLOCK_MALWARE,
        BLOCK_CRYPTOMINER,
        BLOCK_CUSTOM
    }

    public static class MatchResult {
        public final Decision decision;
        public final String category;
        public final String rule;

        public MatchResult(Decision decision, String category, String rule) {
            this.decision = decision;
            this.category = category;
            this.rule = rule;
        }

        public boolean isBlocked() {
            return decision != Decision.CLEAN;
        }
    }

    public static volatile boolean isPaused = false;
    public static volatile long pauseUntilTimestamp = 0L;
    public static volatile boolean blockAds = true;
    public static volatile boolean blockPopups = true;
    public static volatile boolean blockTrackers = true;
    public static volatile boolean blockFingerprint = true;
    public static volatile boolean blockOem = true;
    public static volatile boolean blockMalware = true;
    public static volatile boolean blockCryptominers = true;

    public static final Set<String> CUSTOM_WHITELIST = Collections.synchronizedSet(new HashSet<String>(256));
    public static final Set<String> CUSTOM_BLACKLIST = Collections.synchronizedSet(new HashSet<String>(256));

    public static void loadPreferences(android.content.Context context) {
        if (context == null) return;
        android.content.SharedPreferences sp = context.getSharedPreferences("aegis_settings_prefs", android.content.Context.MODE_PRIVATE);
        blockAds = sp.getBoolean("block_ads", true);
        blockPopups = sp.getBoolean("block_popups", true);
        blockTrackers = sp.getBoolean("block_trackers", true);
        blockFingerprint = sp.getBoolean("block_fingerprint", true);
        blockOem = sp.getBoolean("block_oem", true);
        blockMalware = sp.getBoolean("block_malware", true);
        blockCryptominers = sp.getBoolean("block_cryptominers", true);

        loadCustomRules(context);
    }

    public static void loadCustomRules(android.content.Context context) {
        if (context == null) return;
        try {
            android.content.SharedPreferences sp = context.getSharedPreferences("aegis_custom_rules_prefs", android.content.Context.MODE_PRIVATE);
            Set<String> white = sp.getStringSet("custom_whitelist", null);
            CUSTOM_WHITELIST.clear();
            if (white != null) {
                for (String d : white) {
                    String clean = d.trim().toLowerCase(java.util.Locale.US);
                    if (clean.endsWith(".")) clean = clean.substring(0, clean.length() - 1);
                    if (!clean.isEmpty()) CUSTOM_WHITELIST.add(clean);
                }
            }
            Set<String> black = sp.getStringSet("custom_blacklist", null);
            CUSTOM_BLACKLIST.clear();
            if (black != null) {
                for (String d : black) {
                    String clean = d.trim().toLowerCase(java.util.Locale.US);
                    if (clean.endsWith(".")) clean = clean.substring(0, clean.length() - 1);
                    if (!clean.isEmpty()) CUSTOM_BLACKLIST.add(clean);
                }
            }
        } catch (Throwable ignored) {}
    }

    public static void saveCustomRules(android.content.Context context) {
        if (context == null) return;
        try {
            android.content.SharedPreferences sp = context.getSharedPreferences("aegis_custom_rules_prefs", android.content.Context.MODE_PRIVATE);
            sp.edit()
                .putStringSet("custom_whitelist", new HashSet<>(CUSTOM_WHITELIST))
                .putStringSet("custom_blacklist", new HashSet<>(CUSTOM_BLACKLIST))
                .apply();
        } catch (Throwable ignored) {}
    }

    public static boolean addCustomWhitelist(android.content.Context context, String domain) {
        if (domain == null) return false;
        String clean = domain.trim().toLowerCase(java.util.Locale.US);
        if (clean.endsWith(".")) clean = clean.substring(0, clean.length() - 1);
        if (clean.isEmpty()) return false;
        CUSTOM_BLACKLIST.remove(clean);
        boolean added = CUSTOM_WHITELIST.add(clean);
        saveCustomRules(context);
        notifyCacheInvalidated();
        return added;
    }

    public static boolean addCustomBlacklist(android.content.Context context, String domain) {
        if (domain == null) return false;
        String clean = domain.trim().toLowerCase(java.util.Locale.US);
        if (clean.endsWith(".")) clean = clean.substring(0, clean.length() - 1);
        if (clean.isEmpty()) return false;
        CUSTOM_WHITELIST.remove(clean);
        boolean added = CUSTOM_BLACKLIST.add(clean);
        saveCustomRules(context);
        notifyCacheInvalidated();
        return added;
    }

    public static boolean removeCustomRule(android.content.Context context, String domain) {
        if (domain == null) return false;
        String clean = domain.trim().toLowerCase(java.util.Locale.US);
        if (clean.endsWith(".")) clean = clean.substring(0, clean.length() - 1);
        boolean removed = CUSTOM_WHITELIST.remove(clean) | CUSTOM_BLACKLIST.remove(clean);
        saveCustomRules(context);
        notifyCacheInvalidated();
        return removed;
    }

    private static volatile Runnable sCacheInvalidationCallback = null;

    public static void setCacheInvalidationCallback(Runnable callback) {
        sCacheInvalidationCallback = callback;
    }

    private static void notifyCacheInvalidated() {
        Runnable cb = sCacheInvalidationCallback;
        if (cb != null) {
            try {
                cb.run();
            } catch (Throwable ignored) {}
        }
    }

    public static boolean isCustomWhitelisted(String domain) {
        if (domain == null) return false;
        String clean = domain.trim().toLowerCase(java.util.Locale.US);
        if (clean.endsWith(".")) clean = clean.substring(0, clean.length() - 1);
        return CUSTOM_WHITELIST.contains(clean);
    }

    public static boolean isCustomBlacklisted(String domain) {
        if (domain == null) return false;
        String clean = domain.trim().toLowerCase(java.util.Locale.US);
        if (clean.endsWith(".")) clean = clean.substring(0, clean.length() - 1);
        return CUSTOM_BLACKLIST.contains(clean);
    }

    private static final Set<String> AD_DOMAINS = new HashSet<>(2048);
    private static final Set<String> POPUP_DOMAINS = new HashSet<>(512);
    private static final Set<String> TRACKER_DOMAINS = new HashSet<>(1024);
    private static final Set<String> FINGERPRINT_DOMAINS = new HashSet<>(256);
    private static final Set<String> OEM_DOMAINS = new HashSet<>(512);
    private static final Set<String> MALWARE_DOMAINS = new HashSet<>(256);
    private static final Set<String> CRYPTOMINER_DOMAINS = new HashSet<>(128);
    public static final Set<String> DYNAMIC_DOMAINS = Collections.synchronizedSet(new HashSet<String>(4096));

    // Lock-free atomic snapshot sets populated by DynamicFilterManager multi-feed auto-updates
    private static volatile Set<String> liveDynamicAds = Collections.emptySet();
    private static volatile Set<String> liveDynamicTrackers = Collections.emptySet();
    private static volatile Set<String> liveDynamicFingerprints = Collections.emptySet();
    private static volatile Set<String> liveDynamicExceptions = Collections.emptySet();

    public static void updateDynamicRuleSnapshots(Set<String> ads, Set<String> trackers, Set<String> fingerprints, Set<String> exceptions) {
        liveDynamicAds = (ads == null || ads.isEmpty()) ? Collections.<String>emptySet() : Collections.unmodifiableSet(new HashSet<>(ads));
        liveDynamicTrackers = (trackers == null || trackers.isEmpty()) ? Collections.<String>emptySet() : Collections.unmodifiableSet(new HashSet<>(trackers));
        liveDynamicFingerprints = (fingerprints == null || fingerprints.isEmpty()) ? Collections.<String>emptySet() : Collections.unmodifiableSet(new HashSet<>(fingerprints));
        liveDynamicExceptions = (exceptions == null || exceptions.isEmpty()) ? Collections.<String>emptySet() : Collections.unmodifiableSet(new HashSet<>(exceptions));
    }

    public static void clearDynamicRuleSnapshots() {
        liveDynamicAds = Collections.emptySet();
        liveDynamicTrackers = Collections.emptySet();
        liveDynamicFingerprints = Collections.emptySet();
        liveDynamicExceptions = Collections.emptySet();
    }

    public static int getDynamicRulesCount() {
        return DYNAMIC_DOMAINS.size() + liveDynamicAds.size() + liveDynamicTrackers.size() + liveDynamicFingerprints.size();
    }

    public static boolean isSharedHostingSuffix(String domain) {
        return domain != null && SHARED_HOSTING_SUFFIXES.contains(domain);
    }

    // High-performance heuristic ad subdomain labels (O(1) instant match)
    private static final Set<String> AD_SUBDOMAIN_LABELS = new HashSet<>(Arrays.asList(
        "ad", "ads", "adserver", "adservers", "adservice", "adservices",
        "adsystem", "adsystems", "admanager", "adcontent", "adcdn", "addelivery",
        "adnetwork", "adtrack", "adtracker", "adclient", "adtag", "adx", "appads", "app-ads", "app-ad",
        "banner", "banners", "bannerad", "bannerads", "banner-cdn", "banners-cdn", "inappads",
        "popup", "popups", "popunder", "popunders",
        "interstitial", "interstitials", "interstitialad", "interstitialads", "displayads", "nativeads",
        "pagead", "videoads", "servedby", "rewarded", "rewardedads", "rewardedvideo", "rewarded-video",
        "mobileads", "mobilead", "admob", "adapi", "adsapi", "adanalytics",
        "sponsor", "sponsors", "sponsored", "sponsoredads",
        "promo", "promos", "promoted", "promotedads", "promotion", "promotions",
        "fullscreen", "fullscreenad", "fullscreenads", "full-screen",
        "appopen", "app-open", "appopenad", "appopenads",
        "splash", "splashad", "splashads", "splash-ad",
        "playable", "playablead", "playableads",
        "mraid", "mraid-ad", "mraid-ads",
        "preroll", "midroll", "postroll",
        "admediation", "ad-mediation", "ad-auction", "ad-bidding",
        "videomedia", "video-ad", "video-ads",
        "adclick", "adclicks"
    ));

    // High-performance heuristic tracker & telemetry subdomain labels
    private static final Set<String> TRACKER_SUBDOMAIN_LABELS = new HashSet<>(Arrays.asList(
        "telemetry", "tracking", "tracker", "adtrack", "adtracker",
        "mobile-telemetry", "app-telemetry", "app-analytics", "device-metrics",
        "stats-collector", "event-tracker", "event-collector"
    ));

    // High-performance heuristic device & browser fingerprinting subdomain labels
    private static final Set<String> FINGERPRINT_SUBDOMAIN_LABELS = new HashSet<>(Arrays.asList(
        "fingerprint", "fp", "fingerprinting", "device-profiling", "device-fingerprint", "canvas-fp"
    ));

    private static final Set<String> SHARED_HOSTING_SUFFIXES = new HashSet<>(Arrays.asList(
        "github.io", "pages.dev", "workers.dev", "web.app", "firebaseapp.com",
        "blogspot.com", "wordpress.com", "herokuapp.com", "vercel.app", "netlify.app",
        "azureedge.net", "cloudfront.net", "amazonaws.com", "s3.amazonaws.com",
        "google.com", "googleapis.com", "gstatic.com", "apple.com", "icloud.com",
        "microsoft.com", "azure.com", "akamaihd.net", "akamaized.net", "fastly.net",
        "gov.in", "co.in", "co.uk", "org.uk", "gov.uk", "com.au", "co.nz", "com.br"
    ));

    static {
        // 1. Mobile Ad Networks, Video Interstitials & Banners
        String[] ads = new String[] {
            // Google Ad Ecosystem & In-App Video SDKs
            "googlesyndication.com", "tpc.googlesyndication.com", "afs.googlesyndication.com",
            "doubleclick.net", "doubleclick.com", "googleads.g.doubleclick.net", "pagead2.googlesyndication.com",
            "adservice.google.com", "admob.com", "media.admob.com", "pubads.g.doubleclick.net",
            "securepubads.g.doubleclick.net", "pagead2.googleadservices.com", "googleadservices.com",
            "ads.google.com", "adsyndication.com", "imasdk.googleapis.com", "partnerad.l.google.com",
            "googletagservices.com", "partner.googleadservices.com", "2mdn.net", "s0.2mdn.net", "invitemedia.com",
            "adclick.g.doubleclick.net", "ade.googlesyndication.com",
            "cm.g.doubleclick.net", "stats.g.doubleclick.net", "adtrafficquality.google",
            "ep1.adtrafficquality.google", "admob.google.com", "googlemobileads.google.com",
            "app-measurement.com", "ads.youtube.com", "ad.youtube.com",
            "youtubeads.googleapis.com", "youtubei-ad.googleapis.com",
            "ad-delivery.youtube.com", "eligibility-panelresearch.googlevideo.com",
            // Feature Flagging & In-App Ad Rollout Gateways (Character.ai, etc.)
            "prodregistryv2.org", "statsigapi.net", "api.statsig.com", "statsig.com",
            // App Monetization, Full-Screen Video & Interstitial SDKs
            "applovin.com", "applvn.com", "d.applovin.com", "a.applovin.com", "ms.applovin.com",
            "pdn.applovin.com", "rt.applovin.com", "o.applovin.com", "edge.applovin.com",
            "res.applovin.com", "assets.applovin.com", "bidder.applovin.com", "safebrowsing.applovin.com",
            "unityads.unity3d.com", "unityads.unity.com", "auction.unityads.unity3d.com", "unityads.com",
            "webview.unityads.unity3d.com", "config.unityads.unity3d.com", "adserver.unityads.unity3d.com",
            "cdns.unityads.unity3d.com", "stats.unityads.unity3d.com", "ads.unity3d.com", "operative.unity3d.com",
            "adcontent.unityads.unity3d.com", "unity3d-ads.com",
            "ironsrc.com", "ironsource.com", "supersonicads.com", "supersonic.com", "ssacdn.com", "platform.ironsrc.com",
            "track.ironsrc.com", "outcome.ironsrc.com", "mobile-monetization.ironsrc.com",
            "init.supersonicads.com", "logs.ironsrc.com", "al.supersonicads.com",
            "inmobi.com", "config.inmobi.com", "api.inmobi.com", "c.inmobi.com", "w.inmobi.com", "sdkm.w.inmobi.com",
            "i.inmobi.com", "ad.inmobi.com", "adx.inmobi.com", "dsp.inmobi.com",
            "vungle.com", "api.vungle.com", "ads.api.vungle.com", "events.liftoff.io", "liftoff.io",
            "v.vungle.com", "cdn.vungle.com",
            "chartboost.com", "live.chartboost.com", "da.chartboost.com",
            "mintegral.com", "mintegral.net", "pg-cdn.mintegral.com", "hb.mintegral.com",
            "setting.mintegral.com", "rayjump.com", "cdn-adn.rayjump.com", "adn.rayjump.com", "mobvista.com",
            "mbridge.com", "mbridge.net",
            "tapjoy.com", "tapjoyads.com", "rpc.tapjoy.com", "ws.tapjoyads.com",
            "flurry.com", "startapp.com", "startappexchange.com", "startappservice.com", "start.io",
            "pangle.io", "pangolin-sdk-toutiao.com", "pangolin-sdk-toutiao1.com",
            "pangolin-sdk-toutiao-b.com", "pglstatp-toutiao.com", "ad.toutiao.com",
            "toblog.ctobsnssdk.com", "mon.musical.ly", "mon.byteoversea.com", "ib.snssdk.com",
            "isnssdk.com",
            "ads.tiktok.com", "analytics.tiktok.com", "ads-api.tiktok.com",
            "fyber.com", "inner-active.mobi", "adcolony.com", "digitalturbine.com", "dt.com",
            "wd.adcolony.com", "events3.adcolony.com",
            "smaato.com", "smaato.net", "soma.smaato.net", "mobfox.com", "leadbolt.com",
            "ogury.com", "ogury.io", "presage.io", "verve.com", "mytarget.com",
            "bigossp.com", "bigoad.net", "ad.bigo.sg",
            "adjoe.zone", "adtiming.com", "tradplusad.com", "toponad.com", "hyprmx.com",
            "kayzen.io", "bidmachine.io", "adfox.ru", "an.yandex.ru",
            "moloco.com", "ad.moloco.com", "dsp.moloco.com",
            // Amazon Publisher Services (APS / A9) Interstitial SDKs
            "amazon-adsystem.com", "aax.amazon-adsystem.com", "c.amazon-adsystem.com",
            "s.amazon-adsystem.com", "advertising.amazon.com", "aax-us-east.amazon-adsystem.com", "fls-na.amazon.com",
            // Content Recommendation & Display Exchanges
            "taboola.com", "outbrain.com", "criteo.com", "criteo.net", "revcontent.com",
            "mgid.com", "smartadserver.com", "rubiconproject.com", "pubmatic.com",
            "openx.net", "casalemedia.com", "adnxs.com",
            "a-ads.com", "adform.net", "bidswitch.net", "sharethrough.com", "yieldmo.com",
            "triplelift.com", "sovrn.com", "indexexchange.com", "media.net", "lijit.com",
            "gumgum.com", "teads.tv", "undertone.com", "connatix.com", "kargo.com",
            "nativo.com", "outbrainimg.com", "taboolasyndication.com", "zergnet.com", "content.ad",
            "adkernel.com", "admixer.net", "yieldlove.com", "adtrue.com", "admatic.com.tr",
            "kidoz.net", "sdk.kidoz.net", "adgeneration.jp", "yieldone.com", "microad.net", "cpmstar.com",
            "smartyads.com", "epom.com", "propeller-tracking.com", "adxprts.com", "yandexads.com",
            "adfox.yandex.ru", "bebi.com", "adzerk.net", "kevel.co", "mtgglobals.com",
            // Sponsored Commerce, Retail Media & Native Sponsored Ad Platforms
            "citrusad.com", "api.citrusad.com", "integration.citrusad.com",
            "promoteiq.com", "api.promoteiq.com", "delivery.promoteiq.com",
            "promoted.ai", "api.promoted.ai",
            "adroll.com", "d.adroll.com", "s.adroll.com",
            "skimlinks.com", "skimresources.com", "viglink.com", "redirectingat.com",
            "narrativ.com", "shopstylecollective.com", "admitad.com", "awin1.com",
            "tradetracker.com", "linksynergy.com", "click.linksynergy.com",
            // Web Banners, Header-Bidding Exchanges & Publisher Monetization
            "ezoic.net", "ezoic.com", "go.ezoic.net", "ezodn.com", "g.ezoic.net",
            "snigelweb.com", "adengine.snigelweb.com",
            "freestar.io", "a.pub.network", "pub.network",
            "mediavine.com", "scripts.mediavine.com",
            "adthrive.com", "ads.adthrive.com", "raptive.com",
            "sonobi.com", "conversantmedia.com", "fastclick.net", "exponential.com",
            "tribalfusion.com", "contextweb.com", "pulsepoint.com", "yieldlab.net",
            "smartclip.net", "smartclip.tv", "unruly.co", "appnexus.com", "carbonads.net",
            "adpushup.com", "setupad.com", "prebid.setupad.com",
            "optidigital.com", "monetizemore.com", "pubguru.com",
            "adstyle.com", "dianomi.com",
            "primis.tech", "live.primis.tech", "aniview.com", "govaniview.com",
            "playwire.com", "cdn.intergi.com", "intergi.com",
            "nitropay.com", "s.nitropay.com", "buysellads.net", "srv.buysellads.com",
            "servedby-buysellads.com", "adx1.com", "adexc.net", "directrev.com",
            "serving-sys.com", "bs.serving-sys.com", "sizmek.com",
            "flashtalking.com", "cdn.flashtalking.com",
            "adition.com", "yieldmanager.com", "atdmt.com", "adtechus.com", "adtech.de",
            "zemanta.com", "stackadapt.com", "adtarget.me", "adtarget.net", "adblade.com",
            "bidr.io", "adbutler.com", "sparklit.com", "admarketplace.com",
            "admixer.co.kr", "admixer.com", "adsupply.com",
            "tappx.com", "yieldbird.com", "leadboltads.net", "leadbolt.net",
            // Injected Audio & Streaming Ad Networks
            "adswizz.com", "tritondigital.com", "targetspot.com", "instreamatic.com",
            "audiomackads.com",
            // Video Streaming In-Built Ad Delivery & Client SDKs
            "ads.twitch.tv", "ad.twitch.tv",
            "ads.spotify.com", "ads-fa.spotify.com", "adstudio.spotify.com",
            "audio-akp-b2-spotify-com.akamaized.net", "audio-akp-spotify-com.akamaized.net",
            "ad.flurry.com", "ad.smaato.net",
            "innovid.com", "spotxchange.com", "spotx.tv", "tremorhub.com",
            "springserve.com", "beachfront.com", "publica.com", "telaria.com",
            "freewheel.tv", "freewheel.com", "startappservice.com", "startapp.com",
            "admarvel.com", "inmobi.net",
            // Universal In-App Advertising SDKs & App Monetization Endpoints
            "adservice.google.co.in", "adservice.google.co.uk", "adservice.google.de", "adservice.google.fr",
            "adservice.google.es", "adservice.google.it", "adservice.google.ca", "adservice.google.com.au",
            "adservice.google.com.br", "adservice.google.co.jp", "adservice.google.ru",
            "ads.unity.com", "unityads-api.unity3d.com", "unityads.net", "unityads-api.unity.com", "auction.unity.com",
            "config.unity.com", "adserver.unity.com", "videocdn.unityads.unity3d.com", "customadcontent.unityads.unity3d.com",
            "interactive-ads.unity3d.com", "gameads.unity3d.com",
            "array.applovin.com", "al-cdn.applovin.com", "assets.applvn.com", "al.applvn.com",
            "rt.applvn.com", "bid.applovin.com", "img.applovin.com", "w.applovin.com", "applovin.net", "applvn.net",
            "res1.applovin.com", "res2.applovin.com", "res3.applovin.com", "vid.applovin.com", "video.applovin.com",
            "playables.applovin.com", "al-events.applovin.com", "mediation.applovin.com", "sparklabs.applovin.com", "lionstudios.cc",
            "atom-data.io", "supersonicads-a.akamaihd.net", "ironsrc.mobi", "supersonic.mobi", "mobile.is.com",
            "ironsrc.net", "ironsource.net", "levelplay.ironsrc.com", "levelplay.is.com", "delivery.ironsrc.com", "events.ironsrc.com",
            "media.ironsrc.com", "adquality.ironsrc.com",
            "liftoff-ads.com", "ad-delivery.vungle.com", "init.vungle.com", "config.vungle.com", "vungle.cn",
            "cdn-lb.vungle.com", "video.vungle.com", "streaming.vungle.com", "liftoff.com", "api.liftoff.io", "ad.liftoff.io", "delivery.liftoff.io",
            "mtgbid.com", "mtgsec.com", "mintegral.cn", "mintegral.co", "mintegral.cc", "mobvista.net",
            "cdn-adn-https.rayjump.com", "net.rayjump.com", "setting.rayjump.com", "analytics.rayjump.com", "video.rayjump.com",
            "al-cdn.rayjump.com", "track.rayjump.com", "res.mintegral.com", "video.mintegral.com", "img.mintegral.com",
            "cdn.mintegral.com", "android.mintegral.com", "sdk.mintegral.com", "api.mintegral.com", "om.mintegral.com",
            "sdk-api.mintegral.com", "sdk-config.mintegral.com",
            "inmobicdn.net", "inmobicdn.com", "inmobi.cn", "inmobi.org", "inmobisdk.com", "telemetry.inmobi.com", "adtracker.inmobi.com", "imadserver.inmobi.com",
            "pangolin-sdk.com", "pangle-ads.com", "pangolin.snssdk.com", "api-access.pangolin-sdk-toutiao.com",
            "pangle.com", "pangleservice.com", "pangle-sdk.com", "pangolin-sdk-toutiao-c.com", "pangolin-sdk-toutiao-d.com",
            "ad-delivery.byteoversea.com", "ad-asset.byteoversea.com", "sf16-fe-tos-sg.byteoversea.com", "sf-tb-sg.ibytedtos.com",
            "sf16-static.i18n-pglstatp.com", "i18n-pglstatp.com", "pglstatp.com", "business-api.tiktok.com",
            "fairbid.fyber.com", "adcolony.net", "adcolony.mobi", "dtignite.com", "adc3-launch.adcolony.com", "video.adcolony.com",
            "ia.inner-active.mobi", "wv.inner-active.mobi", "mssdk.digitalturbine.com", "marketplace.digitalturbine.com",
            "api.bigossp.com", "bigossp.net", "bigoads.com", "bigo-ads.com", "ads.bigo.sg", "ads.bigo.tv", "sdk.bigossp.com", "res.bigossp.com",
            "ads-api.moloco.com",
            "c.startappservice.com", "events.startappservice.com", "init.startappservice.com", "d.startappservice.com", "req.startappservice.com",
            "info.startappservice.com", "va.startappservice.com", "video.startappservice.com", "ad.startappservice.com",
            "chartboost.net", "auction.chartboost.com", "webview.chartboost.com", "tapjoy.net", "offerwall.tapjoy.com", "video.tapjoy.com",
            "mobile.yandexadexchange.net", "bs.yandex.ru", "ymatuhin.ru", "tradplus.com", "topon.com", "adtiming.net", "adtiming.cn", "adjoe.io", "ads.hyprmx.com",
            "bidmachine.com", "assets.appodeal.com", "mediation.appodeal.com",
            "gdt.qq.com", "mi.gdt.qq.com", "win.gdt.qq.com", "t.gdt.qq.com", "v.gdt.qq.com", "pgdt.gtimg.cn",
            "mobads.baidu.com", "mobads-logs.baidu.com", "wn.pos.baidu.com", "adx.adsmogo.com", "adsmogo.com", "domob.cn", "domob.org", "adview.cn",
            "mraid.org", "playable.amap.com", "playableads.com", "playable.com",
            "displayvideo.google.com", "fundingchoicesmessages.google.com", "app-ads-txt.google.com", "admanager.google.com",
            "g.doubleclick.net", "static.doubleclick.net", "m.doubleclick.net", "ep2.adtrafficquality.google", "ep3.adtrafficquality.google", "ep4.adtrafficquality.google",
            "aps.amazon.com",
            "adserver.truecaller.com", "ads.truecaller.com", "ads-sdk.truecaller.com", "tcads.truecaller.com",
            "appier.net", "ai.appier.net", "appodeal.com", "appodealx.com", "pollfish.com", "api.pollfish.com", "yango.com",
            "samsungads.com", "gfts.samsungadhub.com", "samsungadhub.com",
            "ads.heytap.com", "ad.heytap.com", "adsfs.heytap.com", "adfs.heytap.com",
            "ads.huawei.com", "adx.huawei.com", "adservice.huawei.com", "petalads.com", "ads.petalmail.com", "adcontent.huawei.com",
            "ad.xiaomi.com", "ad1.xiaomi.com", "ad.intl.xiaomi.com", "data.ad.xiaomi.com",
            "ad.vivo.com", "ads.vivo.com",
            // In-Game 3D Virtual Ad Networks & Mobile Gaming Mediation Networks
            "bidstack.com", "api.bidstack.com", "adserver.bidstack.com", "delivery.bidstack.com",
            "anzu.io", "api.anzu.io", "sdk.anzu.io",
            "adverty.com", "ads.adverty.com",
            "gadsme.com", "api.gadsme.com",
            "frameplay.gg", "api.frameplay.gg",
            "greedygame.com", "api.greedygame.com", "engine.greedygame.com", "ggnet.in",
            "pokkt.com", "delivery.pokkt.com", "api.pokkt.com",
            "vserv.mobi", "vserv.com",
            "pubscale.com", "api.pubscale.com",
            "revx.io", "affle.com",
            // Global Web SSPs, Video Ad Exchanges & Header Bidding Infrastructure
            "rubiconproject.com", "fastlane.rubiconproject.com", "magnite.com", "spotx.tv", "spotxchange.com",
            "openx.net", "openx.com", "ox-d.net", "us-ads.openx.net",
            "pubmatic.com", "hbopenbid.pubmatic.com", "ads.pubmatic.com",
            "smartadserver.com", "equativ.com",
            "media.net", "adadn.com",
            "casalemedia.com", "indexww.com",
            "sovrn.com", "lijit.com", "ap.lijit.com",
            "triplelift.com", "triplelift.net", "tlx.3lift.com", "3lift.com",
            "sharethrough.com", "match.sharethrough.com",
            "teads.tv", "teads.com",
            "ezoic.net", "ezoic.com", "ezoicserv.com",
            "mediavine.com", "reserved.mediavine.com",
            "raptive.com", "adthrive.com", "ads.adthrive.com",
            "freestar.io", "pub.freestar.io", "a.pub.freestar.io",
            "snigelweb.com",
            "a9.com", "amazon-adsystem.com", "c.amazon-adsystem.com",
            "freewheel.tv", "publica.com", "innovid.com", "springserve.com", "beachfront.com", "tremorhub.com", "adswizz.com",
            // Super Adblock Benchmark & Multi-Network Probes
            "2975c.v.fwmrm.net", "aan.amazon.com", "ad.gt", "adfstat.yandex.ru", "ads.microsoft.com",
            "ads.yahoo.com", "adsrvr.org", "adtago.s3.amazonaws.com", "adtech.yahooinc.com", "advertising-api-eu.amazon.com",
            "advertising.yahoo.com", "advertising.yandex.ru", "advice-ads.s3.amazonaws.com", "analytics.query.yahoo.com", "analytics.yahoo.com",
            "analyticsengine.s3.amazonaws.com", "analytics.s3.amazonaws.com", "appmetrica.yandex.ru", "bat.bing.com", "bea4.v.fwmrm.net", "bingads.microsoft.com",
            "c.bing.com", "dai.google.com", "extmaps-api.yandex.net", "fw.adsafeprotected.com", "g.jwpsrv.com",
            "gemini.yahoo.com", "geo.yahoo.com", "htlbid.com", "insightexpressai.com", "insights.adsrvr.org",
            "ironsource.mobi", "log.fc.yahoo.com", "match.adsrvr.org", "metrics.brightcove.com", "metrika.yandex.ru",
            "mssl.fwmrm.net", "offerwall.yandex.net", "onclickads.net", "pangleglobal.com", "partnerads.ysm.yahoo.com",
            "pixel.adsafeprotected.com", "prd.jwpltx.com", "propellerclick.com",
            "static.adsafeprotected.com", "stickyadstv.com", "udc.yahoo.com", "udcm.yahoo.com"
        };
        Collections.addAll(AD_DOMAINS, ads);

        // 2. Intrusive Popups, Popunders, Full-Screen Interstitial Gates & Malicious Redirects
        String[] popups = new String[] {
            "popads.net", "popcash.net", "propellerads.com", "adsterra.com", "exoclick.com",
            "trafficjunky.net", "trafficjunky.com", "juicyads.com", "hilltopads.com", "hilltopads.net",
            "clickadu.com", "richads.com", "pushground.com", "evadav.com", "monetag.com", "adcash.com", "admaven.com",
            "clicksor.com", "bidvertiser.com", "chitika.net", "infolinks.com", "trafficfactory.biz",
            "realsrv.com", "tsyndicate.com", "syndication.exoclick.com", "adxadserv.com",
            "popcash.com", "popmonetizer.com", "trafficshop.com", "zeroparallel.com",
            // Full-Screen Interstitial Gates, Anti-Adblock Redirects & Popunders
            "highcpmgate.com", "highperformancegate.com", "effectivecpmgate.com", "topcpmgate.com",
            "profitablecpmgate.com", "creativecpmgate.com",
            "al5sm.com", "alwingulla.com", "nap5k.com", "whoshout.biz", "deloplen.com", "out-take.biz",
            "pt50k.com", "st50k.com", "whomeet.biz", "in-page-push.com", "trk.admaven.com",
            "clksite.com", "trafficstars.com", "adtilt.com", "adtng.com", "adxpansion.com",
            "ero-advertising.com", "clarium.io", "clickadilla.com", "da-ads.com",
            "onclickalgo.com", "onclickperformance.com", "pushengage.com", "pushassist.com",
            "subscribers.com", "webpushr.com",
            "popmyads.com", "popunder.net", "popvertising.com", "galaksion.com", "rollerads.com",
            "mondiad.com", "chitika.com",
            // Affiliate Tracking & Redirect Networks
            "api.partnerstack.com", "d.impactradius-event.com", "partnerstack.com", "prf.hn", "refersion.com",
            "shareasale.com", "t.pepperjamnetwork.com", "www.anrdoezrs.net", "www.dpbolvw.net", "www.tkqlhce.com",
            "zenaps.com"
        };
        Collections.addAll(POPUP_DOMAINS, popups);

        // 3. Mobile Telemetry, Attribution & Cross-App Surveillance
        String[] trackers = new String[] {
            "appsflyer.com", "app.appsflyer.com", "gcdsdk.appsflyer.com", "t.appsflyer.com", "appsflyersdk.com",
            "af-track.com", "hq1.appsflyer.com", "onelink.me", "websdk.appsflyer.com",
            "adjust.com", "app.adjust.com", "view.adjust.com", "adjust.net", "adjust.io", "event.adjust.com", "ulink.adjust.com", "app.adjust.net.in",
            "branch.io", "api.branch.io", "api2.branch.io", "app.link", "bnc.lt",
            "kochava.com", "control.kochava.com", "api.kochava.com", "smart.link", "ad.kochava.com", "tracking.kochava.com",
            "singular.net", "c.singular.net", "singular-metrics.com", "singular.com", "tracking.singular.net",
            "tenjin.io", "tenjin.com", "track.tenjin.com", "track.tenjin.io",
            "airbridge.io", "tracking.airbridge.io", "abr.ge",
            "braze.com", "appboy.com", "sdk.iad-01.braze.com", "sdk.iad-03.braze.com", "appboy-images.com", "dev.appboy.com",
            "mixpanel.com", "api.mixpanel.com", "decide.mixpanel.com",
            "segment.io", "segment.com", "api.segment.io", "cdn.segment.com",
            "amplitude.com", "api.amplitude.com", "api2.amplitude.com",
            "rudderstack.com", "api.rudderlabs.com", "count.ly", "uxcam.com", "api.uxcam.com",
            "localytics.com", "heap.io", "heapanalytics.com", "cdn.heapanalytics.com", "leanplum.com",
            "clevertap.com", "wzrkt.com", "spiky.clevertap.com",
            "moengage.com", "data-01.moengage.com", "api-01.moengage.com", "app-analytics.moengage.com",
            "onesignal.com", "airship.com", "urbanairship.com", "iterable.com", "customer.io",
            "kissmetrics.com", "kissmetrics.io", "trkn.us", "crazyegg.com", "script.crazyegg.com",
            "hotjar.com", "script.hotjar.com", "vars.hotjar.com", "clarity.ms", "c.clarity.ms", "mouseflow.com",
            "fullstory.com", "rs.fullstory.com", "edge.fullstory.com",
            "logrocket.com", "logrocket.io", "r.logrocket.io",
            "smartlook.com", "smartlook.cloud", "contentsquare.net", "csq.contentsquare.net",
            "app-measurement.com", "google-analytics.com", "analytics.google.com", "ssl.google-analytics.com", "firebase-telemetry.googleapis.com",
            "scorecardresearch.com", "voicefive.com", "quantserve.com", "pixel.quantserve.com", "quantcast.com", "comscore.com",
            "moatads.com", "moat.com", "doubleverify.com", "iasds01.com", "integralads.com", "permutive.com", "permutive.app",
            "bluekai.com", "bkrtx.com", "krxd.net", "demdex.net", "omtrdc.net", "rlcdn.com", "agkn.com",
            "tapad.com", "liveramp.com", "id5-sync.com", "crwdcntrl.net", "eyeota.net", "uidapi.com",
            // Social Media Cross-App Tracking Pixels & Telemetry
            "pixel.facebook.com", "an.facebook.com", "tr.snapchat.com", "sc-analytics.appspot.com", "analytics.snapchat.com",
            "events.reddit.com", "alb.reddit.com", "ads.reddit.com", "e.reddit.com",
            "analytics.tiktok.com", "ads.tiktok.com", "ads-twitter.com",
            "log.byteoversea.com", "mon.byteoversea.com", "analytics.byteoversea.com",
            "tobapplog.byteoversea.com", "rtlog.byteoversea.com", "ad-asset.ibytedtos.com",
            "ads.twitter.com",
            "ads.pinterest.com", "ct.pinterest.com", "log.pinterest.com",
            "ads.linkedin.com", "px.ads.linkedin.com",
            // In-Built Video Streaming & Mobile Surveillance Beacons
            "spade.twitch.tv", "countess.twitch.tv",
            "adeventtracker.spotify.com", "mc.yandex.ru", "data.flurry.com",
            "mobile.pipe.aria.microsoft.com", "browser.pipe.aria.microsoft.com",
            "appmetrica.criteo.com", "metrica.yandex.com",
            // Mobile Game & App Telemetry SDKs
            "telemetry.sdk.mob.com", "api.share.mob.com", "mob.com",
            "sdk.umeng.com", "ut.umeng.com", "alog.umeng.com", "umeng.com",
            "talkingdata.net", "c.talkingdata.net",
            "gameanalytics.com", "api.gameanalytics.com",
            "telemetry.unity3d.com", "cdp.cloud.unity3d.com", "analytics.unity3d.com",
            // Social Trackers, Conversion Pixels & Advertising APIs
            "connect.facebook.net", "tr.facebook.com", "ads.snapchat.com", "sc-static.net",
            "analytics.pointdrive.linkedin.com", "snap.licdn.com", "ads.x.com", "ads-api.twitter.com",
            "ads-api.x.com", "analytics.twitter.com", "analytics.x.com", "d.reddit.com",
            "events.redditmedia.com", "pixel.redditmedia.com", "analytics-sg.tiktok.com", "mcs-va.tiktokv.com",
            "mon.tiktokv.com", "analytics.pinterest.com", "trk.pinterest.com", "widgets.pinterest.com",
            "pixel.quora.com", "qevents.quora.com", "px.srvcs.tumblr.com",
            // Tag Management, Web Analytics & Experimentation Platforms
            "googletagmanager.com", "tagmanager.google.com", "www.googletagmanager.com", "click.googleanalytics.com",
            "analytics.adobe.io", "metrics.adobe.com", "stats.wp.com",
            "app.posthog.com", "eu.posthog.com", "us.i.posthog.com", "cdn.rudderlabs.com", "snowplowanalytics.com",
            "cloudflareinsights.com", "static.cloudflareinsights.com",
            // Diagnostic, Crash & Error Trackers
            "ingest.sentry.io", "o0.ingest.sentry.io", "browser.sentry-cdn.com", "js.sentry-cdn.com", "sentry-cdn.com", "app.getsentry.com",
            "notify.bugsnag.com", "sessions.bugsnag.com", "api.bugsnag.com", "app.bugsnag.com", "d2wy8f7a9ursnm.cloudfront.net",
            "browser-intake-datadoghq.com", "rum.browser-intake-datadoghq.com", "bam-cell.nr-data.net", "js-agent.newrelic.com",
            "cdn.lr-ingest.com", "r.lr-ingest.com",
            // Behavioral Analytics & A/B Testing
            "cdn.optimizely.com", "logx.optimizely.com", "api.optimizely.com", "cdn.dynamicyield.com",
            "st.dynamicyield.com", "events.launchdarkly.com", "clientstream.launchdarkly.com",
            // Session Replay & User Feedback
            "events.hotjar.io", "claritybt.freshmarketer.com", "fwtracks.freshmarketer.com", "api.luckyorange.com",
            "luckyorange.com", "api.luckyorange.com", "freshmarketer.com", "claritybt.freshmarketer.com", "fwtracks.freshmarketer.com",
            "realtime.luckyorange.com", "cdn.luckyorange.com", "w1.luckyorange.com", "upload.luckyorange.net",
            "cs.luckyorange.net", "settings.luckyorange.net",
            // Identity Resolution & Cookie Sync
            "onetag-sys.com", "pippio.com", "sync.mathtag.com", "pixel.mathtag.com", "sync-tm.everesttech.net",
            // Consent Management Providers (CMP) & Cookie Trackers
            "cdn.cookielaw.org", "consent.cookiebot.com", "consentcdn.cookiebot.com", "cookiebot.com",
            "consent.trustarc.com", "sdk.privacy-center.org", "cdn.privacy-mgmt.com", "app.usercentrics.eu",
            "cmp.usercentrics.eu", "sourcepoint.mgr.consensu.org", "cmp.osano.com", "privacyportal.onetrust.com",
            "geolocation.onetrust.com",
            // Lifecycle Messaging, Email & Live Chat Telemetry
            "list-manage.com", "track.hubspot.com", "munchkin.marketo.net", "click.mailchimp.com",
            "widget.intercom.io", "js.driftt.com", "static.klaviyo.com", "a.klaviyo.com", "statdynamic.com",
            "top-fwz1.mail.ru", "ad.mail.ru", "ads.vk.com"
        };
        Collections.addAll(TRACKER_DOMAINS, trackers);

        // 4. Deep Canvas, Audio, WebGL, Sensor & Device Fingerprinting Collectors
        String[] fingerprints = new String[] {
            // New Relic Full-Session Telemetry
            "mobile-collector.newrelic.com", "bam.nr-data.net",
            // Fingerprint.com / FingerprintJS Pro & Enterprise (Browser & Mobile Device Identification)
            "fingerprintjs.com", "fingerprint.com", "fpjs.io", "cdn.fpjs.io", "api.fpjs.io",
            "fp.fingerprint.com", "eu.fpjs.io", "ap.fpjs.io", "fp.fpjs.io", "openfpcdn.io", "fpnpmcdn.net", "botd.fpjs.sh",
            // LexisNexis ThreatMetrix (Canvas, Audio, Font, Battery & Hardware Concurrency Profiling)
            "threatmetrix.com", "online-metrix.net", "h-sdk.online-metrix.net", "tds.online-metrix.net",
            "pixel.online-metrix.net", "mpsnare.iesnare.com",
            // TransUnion iovation (Device Reputation & Hardware Profiling)
            "iovation.com", "ci-mpsnare.iovation.com", "iesnare.com", "admin.iesnare.com",
            // Sift (Behavioral & Hardware Device Fingerprinting)
            "siftscience.com", "sift.com", "api.sift.com", "cdn.sift.com", "api3.siftscience.com",
            // Socure (Device Intelligence & Predictive Profiling)
            "socure.com", "sdk.socure.com", "device.socure.com",
            // Forter (Behavioral & Device Environment Profiling)
            "forter.com", "cdn.forter.com", "track.forter.com",
            // Equifax Kount (Device Identification Engine)
            "kount.com", "kaxsdc.com", "t.kount.com",
            // HUMAN Security / PerimeterX (Device, Sensor & Browser Environment Fingerprinting)
            "perimeterx.net", "px-cdn.net", "px-client.net", "px-cloud.net", "collector.perimeterx.net",
            // Arkose Labs (Device Telemetry & Environment Profiling)
            "arkoselabs.com", "client-api.arkoselabs.com", "verify.arkoselabs.com",
            // DataDog Real User Monitoring (RUM) Session Telemetry
            "browser-http-intake.logs.datadoghq.com", "browser-http-intake.logs.datadoghq.eu", "rum-http-intake.logs.datadoghq.com",
            // Amazon Device Metrics
            "device-metrics-us.amazon.com", "device-metrics.amazon.com",
            // General Fingerprinting Scripts & Test Frameworks
            "fp.browser.qq.com", "augur.io", "evercookie.net", "canvasfingerprinting.com",
            "browserleaks.com", "deviceinfo.me", "clientjs.org", "audiofingerprint.openwpm.com",
            "panopticlick.eff.org", "coveryourtracks.eff.org", "amiunique.org", "unique-machine.org",
            "canvasblocker.com", "creepjs-api.web.app"
        };
        Collections.addAll(FINGERPRINT_DOMAINS, fingerprints);

        // 5. OEM Surveillance & System Telemetry
        String[] oem = new String[] {
            // Xiaomi MIUI / HyperOS
            "tracking.miui.com", "tracking.intl.miui.com", "data.mistat.intl.xiaomi.com", "data.mistat.xiaomi.com",
            "diag.miui.com", "abtest.mistat.xiaomi.com", "api.ad.xiaomi.com",
            "adv.sec.miui.com", "sdkconfig.ad.xiaomi.com",
            // Samsung
            "samsungosp.com", "samsung-osp.com", "samsungqbe.com", "samsunganalytics.com", "nmetrics.samsung.com",
            // Huawei / Honor
            "metrics.data.hicloud.com", "logservice.hicloud.com",
            // Oppo / Realme / OnePlus
            "logservice.oppomobile.com", "telemetry.oneplus.cn", "telemetry.oneplus.com",
            "log.realme.com", "heytapmobile.com", "tracking.heytapmobile.com", "adx.heytapmobile.com",
            "telemetry.oppo.com", "metrics.realme.com",
            // Vivo
            "metrics.vivo.com",
            // Transsion (Infinix, Tecno, Itel)
            "telemetry.transsion.com",
            // Motorola, Asus, Lenovo
            "telemetry.motorola.com", "cloudservices.motorola.com",
            "analytics.asus.com", "metrics.lenovo.com",
            // Apple Search Ads & System Telemetry
            "advertising.apple.com", "tr.iadsdk.apple.com", "iadsdk.apple.com", "metrics.apple.com", "metrics.icloud.com",
            "metrics.mzstatic.com", "api-adservices.apple.com", "books-analytics-events.apple.com", "notes-analytics-events.apple.com", "weather-analytics-events.apple.com", "xp.apple.com",
            // Microsoft / Windows Telemetry
            "settings-win.data.microsoft.com", "vortex.data.microsoft.com", "vortex-win.data.microsoft.com", "watson.telemetry.microsoft.com",
            "telemetry.microsoft.com", "browser.events.data.msn.com",
            // Amazon Device Telemetry
            "device-metrics-us-2.amazon.com", "mads-eu.amazon.com",
            // Realme, Oppo & OnePlus Telemetry
            "iot-eu-logser.realme.com", "iot-logser.realme.com", "bdapi-ads.realmemobile.com", "bdapi-in-ads.realmemobile.com",
            "adsfs.oppomobile.com", "click.oneplus.cn", "open.oneplus.net",
            // Huawei Telemetry
            "metrics2.data.hicloud.com", "grs.hicloud.com", "logservice1.hicloud.com", "logbak.hicloud.com",
            // Xiaomi MIUI / HyperOS
            "data.mistat.india.xiaomi.com", "data.mistat.rus.xiaomi.com",
            // Samsung Telemetry
            "smetrics.samsung.com", "samsung-com.112.2o7.net", "analytics-api.samsunghealthcn.com",
            // Vivo, Lenovo, LG & Smart TV
            "adlog.vivo.com", "a.lenovo.com",
            "us.info.lgsmartad.com", "us.ibs.lgappstv.com", "info.lgsmartad.com", "ngfts.lge.com", "yumenetworks.com", "smartclip.com",
            "logs.roku.com", "amoeba.web.roku.com", "tvinteractive.tv", "tvpixel.com",
            // Crashlytics Telemetry
            "firebase-settings.crashlytics.com"
        };
        Collections.addAll(OEM_DOMAINS, oem);

        // 6. Malware, Trojan & Phishing Command/Control Infrastructure
        String[] malware = new String[] {
            "vxvault.net", "malwaredomainlist.com", "malware-traffic-analysis.net",
            "cybercrime-tracker.net", "openphish.com", "phishtank.org", "phishtank.com",
            "urlhaus.abuse.ch", "urlhaus-api.abuse.ch", "tracker.h3x.eu", "bambenekconsulting.com",
            "ransomwaretracker.abuse.ch", "zeustracker.abuse.ch", "feodotracker.abuse.ch",
            "blocklist.de", "threatfeeds.io", "cinsscore.com", "greensnow.co",
            "turris.cz", "dan.me.uk", "emergingthreats.net",
            "cryptolocker.cc", "wannacry-c2.net", "emotet-feed.org", "qakbot-tracker.net", "dridex-sink.info"
        };
        Collections.addAll(MALWARE_DOMAINS, malware);

        // 7. In-Browser Cryptojacking & Coin-Hive Mining Networks
        String[] cryptominers = new String[] {
            "coinhive.com", "coin-hive.com", "crypto-loot.com", "cryptoloot.pro",
            "monerominer.rocks", "jsecoin.com", "webminepool.com", "webminerpool.com", "authedmine.com",
            "mineralt.io", "deepminer.org", "coinimp.com", "gridcash.net",
            "minr.pw", "coinhive.min.js", "cryptojacking.org", "coin-have.com",
            "papoto.com", "load.jsecoin.com", "static.reauthenticator.com", "minergate.com", "minero.cc"
        };
        Collections.addAll(CRYPTOMINER_DOMAINS, cryptominers);
    }

    public static final Set<String> GLOBAL_PROTECTED_ROOTS = new HashSet<>(Arrays.asList(
        // Search & Knowledge
        "google.com", "google.co.in", "youtube.com", "wikipedia.org", "wikimedia.org", "wikidata.org", "archive.org",
        "imdb.com", "rottentomatoes.com", "wolframalpha.com", "duckduckgo.com", "bing.com", "yahoo.com", "ecosia.org",
        "startpage.com", "qwant.com", "searx.me", "baidu.com", "yandex.com",
        // Messaging & Social
        "facebook.com", "fb.com", "fbcdn.net", "instagram.com", "cdninstagram.com", "threads.net", "whatsapp.com",
        "whatsapp.net", "wa.me", "telegram.org", "t.me", "telesco.pe", "telegram-cdn.org", "signal.org",
        "whispersystems.org", "discord.com", "discord.gg", "discordapp.com", "twitter.com", "x.com", "twimg.com",
        "reddit.com", "redd.it", "redditmedia.com", "redditstatic.com", "linkedin.com", "licdn.com", "pinterest.com",
        "quora.com", "medium.com", "substack.com", "tumblr.com", "snapchat.com", "sc-cdn.net", "zoom.us", "slack.com",
        "skype.com", "teams.microsoft.com",
        // Indian & Global News Portals
        "thehindu.com", "indiatimes.com", "ndtv.com", "hindustantimes.com", "indianexpress.com", "livemint.com",
        "moneycontrol.com", "economictimes.com", "manoramaonline.com", "mathrubhumi.com", "eenadu.net", "abplive.com",
        "bhaskar.com", "jagran.com", "dailyhunt.in", "inshorts.com", "bbc.com", "bbc.co.uk", "cnn.com", "reuters.com",
        "nytimes.com", "theguardian.com", "forbes.com", "bloomberg.com", "ad.nl", "nu.nl", "telegraaf.nl", "nos.nl",
        "bild.de", "spiegel.de", "zeit.de", "lemonde.fr", "lefigaro.fr", "elpais.com", "elmundo.es",
        // Government & Public Sector
        "gov.in", "nic.in", "gov", "edu", "ac.in", "irctc.co.in", "irctc.com", "uidai.gov.in", "incometax.gov.in",
        "passportindia.gov.in", "digilocker.gov.in", "parivahan.gov.in", "epfindia.gov.in", "india.gov.in", "indiapost.gov.in",
        // Banking & Financial Gateways
        "hdfcbank.com", "icicibank.com", "sbi.co.in", "onlinesbi.sbi", "axisbank.com", "kotak.com", "pnbindia.in",
        "bankofbaroda.in", "canarabank.com", "unionbankofindia.co.in", "indusind.com", "idfcfirstbank.com", "yesbank.in",
        "federalbank.co.in", "zerodha.com", "groww.in", "angelone.in", "upstox.com", "cred.club", "kuvera.in", "navi.com",
        "bharatpe.com", "npci.org.in", "bhimupi.org.in", "paypal.com", "stripe.com", "razorpay.com", "paytm.com",
        "phonepe.com", "payu.in", "cashfree.com", "visa.com", "mastercard.com", "americanexpress.com", "chase.com",
        "bankofamerica.com", "wellsfargo.com",
        // Parcel Logistics & Travel
        "delhivery.com", "bluedart.com", "dtdc.in", "trackon.in", "ekartlogistics.com", "shadowfax.in", "dhl.com",
        "fedex.com", "ups.com", "shiprocket.in", "aftership.com", "tracker.gg", "redbus.in", "makemytrip.com",
        "goibibo.com", "yatra.com", "cleartrip.com", "easemytrip.com", "abhibus.com", "rapido.bike", "uber.com",
        "ola.cabs", "olacabs.com", "nammayatri.in", "booking.com", "agoda.com", "expedia.com", "tripadvisor.com",
        "airbnb.com", "oyorooms.com",
        // E-Commerce & Daily Essentials
        "amazon.com", "amazon.in", "media-amazon.com", "flipkart.com", "flixcart.com", "myntra.com", "myntassets.com",
        "ajio.com", "meesho.com", "tatacliq.com", "nykaa.com", "jiomart.com", "swiggy.com", "zomato.com", "zepto.now",
        "blinkit.com", "bigbasket.com", "ebay.com", "aliexpress.com", "walmart.com", "target.com", "etsy.com", "temu.com",
        "shein.com", "shopee.com", "lazada.com", "tokopedia.com", "bookmyshow.com",
        // Streaming & Entertainment
        "hotstar.com", "hotstarcdn.com", "starott.com", "jiocinema.com", "sonyliv.com", "zee5.com", "netflix.com",
        "primevideo.com", "disneyplus.com", "spotify.com", "twitch.tv", "vimeo.com", "dailymotion.com", "soundcloud.com",
        "gaana.com", "wynk.in", "jiosaavn.com", "cricbuzz.com", "espncricinfo.com",
        // Cloud & Web Infrastructure
        "apple.com", "icloud.com", "microsoft.com", "office.com", "windows.net", "github.com", "github.io",
        "githubusercontent.com", "gitlab.com", "stackoverflow.com", "openai.com", "chatgpt.com", "claude.ai",
        "anthropic.com", "cloudflare.com", "cloudflare.net", "fastly.net", "akamaized.net", "akamaihd.net", "akamai.net",
        "jsdelivr.net", "unpkg.com", "cdnjs.cloudflare.com", "docker.com", "npmjs.com", "pypi.org", "vercel.app",
        "netlify.app", "render.com", "fly.io", "supabase.com", "supabase.co", "firebase.google.com", "firebaseio.com",
        // Education & Reference
        "coursera.org", "edx.org", "udemy.com", "khanacademy.org", "duolingo.com", "geeksforgeeks.org", "w3schools.com"
    ));

    public static boolean isGlobalProtectedRoot(String rawDomain) {
        if (rawDomain == null) return false;
        String domain = rawDomain.trim().toLowerCase(java.util.Locale.US);
        if (domain.endsWith(".")) {
            domain = domain.substring(0, domain.length() - 1);
        }
        if (GLOBAL_PROTECTED_ROOTS.contains(domain)) {
            return true;
        }
        int nextDot = domain.indexOf('.');
        while (nextDot > 0) {
            String parent = domain.substring(nextDot + 1);
            if (GLOBAL_PROTECTED_ROOTS.contains(parent)) {
                // Never protect explicit advertising or tracking endpoints even if hosted on protected parent
                if (AD_DOMAINS.contains(domain) || TRACKER_DOMAINS.contains(domain) || FINGERPRINT_DOMAINS.contains(domain) ||
                    OEM_DOMAINS.contains(domain) || POPUP_DOMAINS.contains(domain) || CRYPTOMINER_DOMAINS.contains(domain)) {
                    return false;
                }
                if (domain.startsWith("ads.") || domain.contains(".ads.") ||
                    domain.contains("adservice.") || domain.contains("googleads.") ||
                    domain.contains("doubleclick.net") || domain.contains("pagead2.") ||
                    domain.contains("googletagservices.") || domain.contains("partnerad.") ||
                    domain.contains("ads.youtube.com") || domain.contains("ad.youtube.com") ||
                    domain.contains("youtubeads.") || domain.contains("imasdk.googleapis.com") ||
                    domain.contains("ad-delivery.") || domain.contains("pixel.facebook.com") ||
                    domain.contains("an.facebook.com") || domain.contains("ads.tiktok.com") ||
                    domain.contains("ads.twitter.com") || domain.contains("ads.reddit.com") ||
                    domain.contains("events.reddit.com") || domain.contains("pixel.") ||
                    domain.contains("telemetry.") || domain.contains("analytics.") ||
                    domain.contains("fingerprint.") || domain.contains("statsig") ||
                    domain.contains("pipe.aria.") || domain.contains("aria.microsoft.") ||
                    domain.contains("adeventtracker.") || domain.contains("spade.twitch.")) {
                    return false;
                }
                return true;
            }
            nextDot = domain.indexOf('.', nextDot + 1);
        }
        return false;
    }

    public static boolean isProtectedWebsite(String rawDomain) {
        if (rawDomain == null) return false;
        String domain = rawDomain.trim().toLowerCase(java.util.Locale.US);
        if (domain.endsWith(".")) {
            domain = domain.substring(0, domain.length() - 1);
        }
        if (isGlobalProtectedRoot(domain) || isEssentialService(domain)) {
            return true;
        }
        // Protect all Dutch news (.ad.nl) and government active directory (.ad.*.gov.*)
        if (domain.equals("ad.nl") || domain.endsWith(".ad.nl") || domain.equals("ad.si") || domain.endsWith(".ad.si")) {
            return true;
        }
        // Protect legitimate parcel courier tracking on known roots or postal domains
        if (domain.startsWith("track.") || domain.startsWith("tracking.") || domain.startsWith("tracker.")) {
            String parent = domain.substring(domain.indexOf('.') + 1);
            if (GLOBAL_PROTECTED_ROOTS.contains(parent) || parent.endsWith(".gov") || parent.endsWith(".gov.in") || parent.endsWith(".post")) {
                return true;
            }
        }
        return false;
    }

    /**
     * Bulletproof Whitelist Protection:
     * Guarantees that essential communication, authentic media streaming CDNs,
     * and OS connectivity checks are NEVER blocked by dynamic rules or heuristics.
     */
    public static boolean isEssentialService(String rawDomain) {
        if (rawDomain == null) return false;
        String domain = rawDomain.trim().toLowerCase(java.util.Locale.US);
        if (domain.endsWith(".")) {
            domain = domain.substring(0, domain.length() - 1);
        }

        // Never whitelist known telemetry, fingerprinting or ad beacons even if hosted on major platform domains
        if (AD_DOMAINS.contains(domain) || TRACKER_DOMAINS.contains(domain) || FINGERPRINT_DOMAINS.contains(domain) ||
            OEM_DOMAINS.contains(domain) || POPUP_DOMAINS.contains(domain) || CRYPTOMINER_DOMAINS.contains(domain) ||
            MALWARE_DOMAINS.contains(domain)) {
            return false;
        }
        String curCheck = domain;
        while (curCheck.contains(".")) {
            if (AD_DOMAINS.contains(curCheck) || TRACKER_DOMAINS.contains(curCheck) || FINGERPRINT_DOMAINS.contains(curCheck) ||
                OEM_DOMAINS.contains(curCheck) || POPUP_DOMAINS.contains(curCheck) || CRYPTOMINER_DOMAINS.contains(curCheck) ||
                MALWARE_DOMAINS.contains(curCheck)) {
                return false;
            }
            int dot = curCheck.indexOf('.');
            if (dot == -1) break;
            curCheck = curCheck.substring(dot + 1);
        }

        if (domain.contains("pixel.facebook.com") || domain.contains("an.facebook.com") ||
            domain.contains("events.reddit.com") || domain.contains("alb.reddit.com") ||
            domain.contains("ads.reddit.com") || domain.contains("e.reddit.com") ||
            domain.contains("analytics.tiktok.com") || domain.contains("ads.tiktok.com") ||
            domain.contains("ads.twitter.com") || domain.contains("ads-twitter.com") ||
            domain.contains("adservice.google.") || domain.contains("googleads.") ||
            domain.contains("googletagservices.") || domain.contains("partnerad.") ||
            domain.contains("pagead2.") || domain.contains("analytics.google.") ||
            domain.equals("ads.youtube.com") || domain.endsWith(".ads.youtube.com") ||
            domain.equals("ad.youtube.com") || domain.endsWith(".ad.youtube.com") ||
            domain.contains("youtubeads.") || domain.contains("youtubei-ad.") ||
            domain.equals("imasdk.googleapis.com") || domain.endsWith(".imasdk.googleapis.com") ||
            domain.contains("adtrafficquality.") ||
            domain.contains("eligibility-panelresearch.") ||
            domain.contains("ad-delivery.") ||
            domain.contains("pipe.aria.") || domain.contains("aria.microsoft.") ||
            domain.contains("telemetry.microsoft.") || domain.contains("vortex.data.microsoft.") ||
            domain.contains("adeventtracker.") || domain.contains("spade.twitch.")) {
            return false;
        }

        return domain.equals("telegram.org") || domain.endsWith(".telegram.org") ||
            domain.equals("telegram.me") || domain.endsWith(".telegram.me") ||
            domain.equals("t.me") || domain.endsWith(".t.me") ||
            domain.equals("telesco.pe") || domain.endsWith(".telesco.pe") ||
            domain.equals("telegram-cdn.org") || domain.endsWith(".telegram-cdn.org") ||
            domain.equals("whatsapp.com") || domain.endsWith(".whatsapp.com") ||
            domain.equals("whatsapp.net") || domain.endsWith(".whatsapp.net") ||
            domain.equals("wa.me") || domain.endsWith(".wa.me") ||
            domain.equals("signal.org") || domain.endsWith(".signal.org") ||
            domain.equals("whispersystems.org") || domain.endsWith(".whispersystems.org") ||
            domain.equals("messenger.com") || domain.endsWith(".messenger.com") ||
            domain.equals("snapchat.com") || domain.endsWith(".snapchat.com") ||
            domain.equals("sc-cdn.net") || domain.endsWith(".sc-cdn.net") ||
            // Google & YouTube Core Infrastructure, Watch History (s.youtube.com), & Streaming Delivery (with ABR video-stats QoS)
            domain.equals("s.youtube.com") || domain.endsWith(".s.youtube.com") ||
            domain.equals("s2.youtube.com") || domain.endsWith(".s2.youtube.com") ||
            domain.equals("video-stats.l.google.com") || domain.endsWith(".video-stats.l.google.com") ||
            domain.equals("video-stats.video.google.com") || domain.endsWith(".video-stats.video.google.com") ||
            domain.equals("video-stats.googlevideo.com") || domain.endsWith(".video-stats.googlevideo.com") ||
            domain.equals("ajay.app") || domain.endsWith(".ajay.app") ||
            domain.equals("revanced.app") || domain.endsWith(".revanced.app") ||
            domain.equals("morphe.software") || domain.endsWith(".morphe.software") ||
            domain.equals("returnyoutubedislikeapi.com") || domain.endsWith(".returnyoutubedislikeapi.com") ||
            domain.equals("google.com") || domain.endsWith(".google.com") ||
            domain.equals("youtube.com") || domain.endsWith(".youtube.com") ||
            domain.equals("googlevideo.com") || domain.endsWith(".googlevideo.com") ||
            domain.equals("ytimg.com") || domain.endsWith(".ytimg.com") ||
            domain.equals("ggpht.com") || domain.endsWith(".ggpht.com") ||
            domain.equals("googleapis.com") || domain.endsWith(".googleapis.com") ||
            domain.equals("gstatic.com") || domain.endsWith(".gstatic.com") ||
            domain.equals("googleusercontent.com") || domain.endsWith(".googleusercontent.com") ||
            domain.equals("gvt1.com") || domain.endsWith(".gvt1.com") ||
            domain.equals("gvt2.com") || domain.endsWith(".gvt2.com") ||
            domain.equals("youtu.be") || domain.endsWith(".youtu.be") ||
            domain.equals("youtube-nocookie.com") || domain.endsWith(".youtube-nocookie.com") ||
            domain.equals("1e100.net") || domain.endsWith(".1e100.net") ||
            domain.equals("android.com") || domain.endsWith(".android.com") ||
            domain.equals("twitch.tv") || domain.endsWith(".twitch.tv") ||
            domain.endsWith(".ttvnw.net") || domain.endsWith(".live-video.net") || domain.endsWith(".twitchcdn.net") ||
            domain.equals("spotify.com") || domain.endsWith(".spotify.com") ||
            domain.endsWith(".scdn.co") || domain.endsWith(".audio-ak-spotify-com.akamaized.net") ||
            domain.equals("instagram.com") || domain.endsWith(".instagram.com") || domain.endsWith(".cdninstagram.com") ||
            domain.equals("threads.net") || domain.endsWith(".threads.net") ||
            domain.equals("facebook.com") || domain.endsWith(".facebook.com") || domain.endsWith(".fbcdn.net") ||
            domain.equals("fbsbx.com") || domain.endsWith(".fbsbx.com") ||
            domain.equals("meta.com") || domain.endsWith(".meta.com") ||
            domain.equals("facebook.net") || domain.endsWith(".facebook.net") ||
            domain.equals("fb.com") || domain.endsWith(".fb.com") ||
            domain.equals("fb.me") || domain.endsWith(".fb.me") ||
            domain.equals("twitter.com") || domain.endsWith(".twitter.com") || domain.equals("x.com") || domain.endsWith(".x.com") || domain.endsWith(".twimg.com") ||
            domain.equals("reddit.com") || domain.endsWith(".reddit.com") || domain.endsWith(".redditmedia.com") || domain.endsWith(".redd.it") ||
            domain.equals("redditstatic.com") || domain.endsWith(".redditstatic.com") ||
            domain.equals("discord.com") || domain.endsWith(".discord.com") || domain.equals("discord.gg") || domain.endsWith(".discord.gg") ||
            domain.equals("discordapp.com") || domain.endsWith(".discordapp.com") || domain.equals("discordapp.net") || domain.endsWith(".discordapp.net") ||
            domain.equals("discord.media") || domain.endsWith(".discord.media") || domain.equals("discordcdn.com") || domain.endsWith(".discordcdn.com") ||
            domain.equals("netflix.com") || domain.endsWith(".netflix.com") || domain.endsWith(".nflxvideo.net") || domain.endsWith(".nflximg.net") ||
            // Disney+ Hotstar, JioHotstar, JioCinema & Streaming Media Infrastructure (Eliminates NET_101 & DRM errors)
            domain.equals("hotstar.com") || domain.endsWith(".hotstar.com") ||
            domain.equals("hotstarcdn.com") || domain.endsWith(".hotstarcdn.com") ||
            domain.equals("hotstar-cdn.net") || domain.endsWith(".hotstar-cdn.net") ||
            domain.equals("starott.com") || domain.endsWith(".starott.com") ||
            domain.equals("jiocinema.com") || domain.endsWith(".jiocinema.com") ||
            domain.equals("onetrust.com") || domain.endsWith(".onetrust.com") ||
            domain.equals("disneyplus.com") || domain.endsWith(".disneyplus.com") ||
            domain.equals("primevideo.com") || domain.endsWith(".primevideo.com") ||
            domain.equals("aiv-cdn.net") || domain.endsWith(".aiv-cdn.net") ||
            domain.equals("aiv-delivery.net") || domain.endsWith(".aiv-delivery.net") ||
            domain.equals("pv-cdn.net") || domain.endsWith(".pv-cdn.net") ||
            domain.equals("amazon.com") || domain.endsWith(".amazon.com") || domain.endsWith(".media-amazon.com") ||
            domain.equals("amazon.in") || domain.endsWith(".amazon.in") ||
            domain.equals("apple.com") || domain.endsWith(".apple.com") || domain.endsWith(".icloud.com") ||
            domain.equals("microsoft.com") || domain.endsWith(".microsoft.com") || domain.endsWith(".office.com") ||
            domain.equals("wikipedia.org") || domain.endsWith(".wikipedia.org") ||
            // Developer, Filter Feeds & Knowledge Platforms
            domain.equals("github.com") || domain.endsWith(".github.com") ||
            domain.equals("github.io") || domain.endsWith(".github.io") || domain.endsWith(".githubusercontent.com") ||
            domain.equals("gitlab.com") || domain.endsWith(".gitlab.com") ||
            domain.equals("adaway.org") || domain.endsWith(".adaway.org") ||
            domain.equals("firebog.net") || domain.endsWith(".firebog.net") ||
            domain.equals("stackoverflow.com") || domain.endsWith(".stackoverflow.com") ||
            // AI Services
            domain.equals("openai.com") || domain.endsWith(".openai.com") ||
            domain.equals("chatgpt.com") || domain.endsWith(".chatgpt.com") ||
            domain.equals("claude.ai") || domain.endsWith(".claude.ai") ||
            domain.equals("anthropic.com") || domain.endsWith(".anthropic.com") ||
            // E-Commerce & Daily Delivery Platforms
            domain.equals("flipkart.com") || domain.endsWith(".flipkart.com") ||
            domain.equals("flixcart.com") || domain.endsWith(".flixcart.com") ||
            domain.equals("myntra.com") || domain.endsWith(".myntra.com") ||
            domain.equals("myntassets.com") || domain.endsWith(".myntassets.com") ||
            domain.equals("ajio.com") || domain.endsWith(".ajio.com") ||
            domain.equals("meesho.com") || domain.endsWith(".meesho.com") ||
            domain.equals("tatacliq.com") || domain.endsWith(".tatacliq.com") ||
            domain.equals("nykaa.com") || domain.endsWith(".nykaa.com") ||
            domain.equals("jiomart.com") || domain.endsWith(".jiomart.com") ||
            domain.equals("swiggy.com") || domain.endsWith(".swiggy.com") ||
            domain.equals("zomato.com") || domain.endsWith(".zomato.com") ||
            domain.equals("zepto.now") || domain.endsWith(".zepto.now") ||
            domain.equals("blinkit.com") || domain.endsWith(".blinkit.com") ||
            domain.equals("bigbasket.com") || domain.endsWith(".bigbasket.com") ||
            domain.equals("ebay.com") || domain.endsWith(".ebay.com") ||
            domain.equals("ebayimg.com") || domain.endsWith(".ebayimg.com") ||
            domain.equals("aliexpress.com") || domain.endsWith(".aliexpress.com") ||
            domain.equals("alicdn.com") || domain.endsWith(".alicdn.com") ||
            domain.equals("walmart.com") || domain.endsWith(".walmart.com") ||
            domain.equals("walmartimages.com") || domain.endsWith(".walmartimages.com") ||
            domain.equals("target.com") || domain.endsWith(".target.com") ||
            domain.equals("etsy.com") || domain.endsWith(".etsy.com") ||
            domain.equals("ssl-images-amazon.com") || domain.endsWith(".ssl-images-amazon.com") ||
            // Parcel Logistics & Courier Tracking
            domain.equals("dhl.com") || domain.endsWith(".dhl.com") ||
            domain.equals("fedex.com") || domain.endsWith(".fedex.com") ||
            domain.equals("ups.com") || domain.endsWith(".ups.com") ||
            domain.equals("delhivery.com") || domain.endsWith(".delhivery.com") ||
            domain.equals("bluedart.com") || domain.endsWith(".bluedart.com") ||
            domain.equals("indiapost.gov.in") || domain.endsWith(".indiapost.gov.in") ||
            domain.equals("tracker.gg") || domain.endsWith(".tracker.gg") ||
            // Banking, UPI & Payment Infrastructure
            domain.equals("paypal.com") || domain.endsWith(".paypal.com") ||
            domain.equals("stripe.com") || domain.endsWith(".stripe.com") ||
            domain.equals("razorpay.com") || domain.endsWith(".razorpay.com") ||
            domain.equals("paytm.com") || domain.endsWith(".paytm.com") ||
            domain.equals("phonepe.com") || domain.endsWith(".phonepe.com") ||
            domain.equals("npci.org.in") || domain.endsWith(".npci.org.in") ||
            domain.equals("payu.in") || domain.endsWith(".payu.in") ||
            domain.equals("cashfree.com") || domain.endsWith(".cashfree.com") ||
            domain.equals("bhimupi.org.in") || domain.endsWith(".bhimupi.org.in") ||
            domain.equals("visa.com") || domain.endsWith(".visa.com") ||
            domain.equals("mastercard.com") || domain.endsWith(".mastercard.com") ||
            // Public Sector, Education & CDNs
            domain.endsWith(".gov.in") || domain.endsWith(".nic.in") ||
            domain.endsWith(".gov") || domain.endsWith(".edu") ||
            domain.equals("cloudflare.com") || domain.endsWith(".cloudflare.com") ||
            domain.equals("cloudflare.net") || domain.endsWith(".cloudflare.net") ||
            domain.endsWith(".cloudfront.net") || domain.endsWith(".fastly.net") || domain.endsWith(".fastlylb.net") ||
            domain.endsWith(".akamaized.net") || domain.endsWith(".akamaihd.net") || domain.endsWith(".akamai.net") ||
            domain.endsWith(".edgekey.net") || domain.endsWith(".edgesuite.net") ||
            domain.equals("cdn77.org") || domain.endsWith(".cdn77.org") ||
            domain.equals("edgecastcdn.net") || domain.endsWith(".edgecastcdn.net") ||
            domain.equals("azureedge.net") || domain.endsWith(".azureedge.net") ||
            domain.equals("azure.com") || domain.endsWith(".azure.com") ||
            domain.equals("azure.net") || domain.endsWith(".azure.net") ||
            domain.equals("windows.net") || domain.endsWith(".windows.net") ||
            domain.equals("msecnd.net") || domain.endsWith(".msecnd.net") ||
            domain.equals("aws.amazon.com") || domain.endsWith(".aws.amazon.com") ||
            domain.equals("irctc.co.in") || domain.endsWith(".irctc.co.in") ||
            domain.equals("cricbuzz.com") || domain.endsWith(".cricbuzz.com") ||
            domain.equals("espncricinfo.com") || domain.endsWith(".espncricinfo.com") ||
            domain.equals("bookmyshow.com") || domain.endsWith(".bookmyshow.com") ||
            domain.equals("makemytrip.com") || domain.endsWith(".makemytrip.com") ||
            domain.equals("goibibo.com") || domain.endsWith(".goibibo.com") ||
            domain.equals("yatra.com") || domain.endsWith(".yatra.com") ||
            domain.equals("cleartrip.com") || domain.endsWith(".cleartrip.com") ||
            domain.equals("redbus.in") || domain.endsWith(".redbus.in") ||
            domain.equals("booking.com") || domain.endsWith(".booking.com") ||
            domain.equals("airbnb.com") || domain.endsWith(".airbnb.com") ||
            domain.equals("tripadvisor.com") || domain.endsWith(".tripadvisor.com") ||
            domain.equals("expedia.com") || domain.endsWith(".expedia.com") ||
            domain.equals("agoda.com") || domain.endsWith(".agoda.com") ||
            domain.equals("uber.com") || domain.endsWith(".uber.com") ||
            domain.equals("ola.cabs") || domain.endsWith(".ola.cabs") ||
            domain.equals("lyft.com") || domain.endsWith(".lyft.com") ||
            domain.equals("digicert.com") || domain.endsWith(".digicert.com") ||
            domain.equals("letsencrypt.org") || domain.endsWith(".letsencrypt.org") ||
            // Global Web Libraries, CDNs & Web Assets (Guarantee all web CSS, JS & Fonts load)
            domain.equals("cdnjs.cloudflare.com") || domain.endsWith(".cdnjs.cloudflare.com") ||
            domain.equals("cdnjs.com") || domain.endsWith(".cdnjs.com") ||
            domain.equals("jsdelivr.net") || domain.endsWith(".jsdelivr.net") ||
            domain.equals("jsdelivr.com") || domain.endsWith(".jsdelivr.com") ||
            domain.equals("unpkg.com") || domain.endsWith(".unpkg.com") ||
            domain.equals("statically.io") || domain.endsWith(".statically.io") ||
            domain.equals("bootstrapcdn.com") || domain.endsWith(".bootstrapcdn.com") ||
            domain.equals("fontawesome.com") || domain.endsWith(".fontawesome.com") ||
            domain.equals("typekit.net") || domain.endsWith(".typekit.net") ||
            domain.equals("fonts.net") || domain.endsWith(".fonts.net") ||
            domain.equals("adobe.com") || domain.endsWith(".adobe.com") ||
            domain.equals("adobe.io") || domain.endsWith(".adobe.io") ||
            domain.equals("creativecloud.com") || domain.endsWith(".creativecloud.com") ||
            domain.equals("gravatar.com") || domain.endsWith(".gravatar.com") ||
            domain.equals("wp.com") || domain.endsWith(".wp.com") ||
            domain.equals("wordpress.org") || domain.endsWith(".wordpress.org") ||
            domain.equals("wordpress.com") || domain.endsWith(".wordpress.com") ||
            domain.equals("w.org") || domain.endsWith(".w.org") ||
            domain.equals("s.w.org") || domain.endsWith(".s.w.org") ||
            domain.equals("jquery.com") || domain.endsWith(".jquery.com") ||
            domain.equals("staticflickr.com") || domain.endsWith(".staticflickr.com") ||
            domain.equals("imgur.com") || domain.endsWith(".imgur.com") ||
            domain.equals("tenor.com") || domain.endsWith(".tenor.com") ||
            domain.equals("giphy.com") || domain.endsWith(".giphy.com") ||
            // Web Browsers & Safe Updates
            domain.equals("mozilla.org") || domain.endsWith(".mozilla.org") ||
            domain.equals("mozilla.net") || domain.endsWith(".mozilla.net") ||
            domain.equals("firefox.com") || domain.endsWith(".firefox.com") ||
            domain.equals("chrome.com") || domain.endsWith(".chrome.com") ||
            domain.equals("chromium.org") || domain.endsWith(".chromium.org") ||
            domain.equals("opera.com") || domain.endsWith(".opera.com") ||
            domain.equals("brave.software") || domain.endsWith(".brave.software") ||
            domain.equals("vivaldi.com") || domain.endsWith(".vivaldi.com") ||
            // Global News & Publishing Portals
            domain.equals("wikipedia.org") || domain.endsWith(".wikipedia.org") ||
            domain.equals("wikimedia.org") || domain.endsWith(".wikimedia.org") ||
            domain.equals("wikidata.org") || domain.endsWith(".wikidata.org") ||
            domain.equals("bbc.com") || domain.endsWith(".bbc.com") ||
            domain.equals("bbc.co.uk") || domain.endsWith(".bbc.co.uk") ||
            domain.equals("reuters.com") || domain.endsWith(".reuters.com") ||
            domain.equals("cnn.com") || domain.endsWith(".cnn.com") ||
            domain.equals("nytimes.com") || domain.endsWith(".nytimes.com") ||
            domain.equals("theguardian.com") || domain.endsWith(".theguardian.com") ||
            domain.equals("bloomberg.com") || domain.endsWith(".bloomberg.com") ||
            domain.equals("forbes.com") || domain.endsWith(".forbes.com") ||
            domain.equals("medium.com") || domain.endsWith(".medium.com") ||
            domain.equals("substack.com") || domain.endsWith(".substack.com") ||
            domain.equals("quora.com") || domain.endsWith(".quora.com") ||
            domain.equals("pinterest.com") || domain.endsWith(".pinterest.com") ||
            domain.equals("pinimg.com") || domain.endsWith(".pinimg.com") ||
            domain.equals("tumblr.com") || domain.endsWith(".tumblr.com") ||
            domain.equals("linkedin.com") || domain.endsWith(".linkedin.com") ||
            domain.equals("licdn.com") || domain.endsWith(".licdn.com") ||
            domain.equals("thehindu.com") || domain.endsWith(".thehindu.com") ||
            domain.equals("ndtv.com") || domain.endsWith(".ndtv.com") ||
            domain.equals("indiatimes.com") || domain.endsWith(".indiatimes.com") ||
            domain.equals("hindustantimes.com") || domain.endsWith(".hindustantimes.com") ||
            domain.equals("indianexpress.com") || domain.endsWith(".indianexpress.com") ||
            domain.equals("livemint.com") || domain.endsWith(".livemint.com") ||
            domain.equals("moneycontrol.com") || domain.endsWith(".moneycontrol.com") ||
            // Global Video & Audio Streaming
            domain.equals("vimeo.com") || domain.endsWith(".vimeo.com") ||
            domain.equals("vimeocdn.com") || domain.endsWith(".vimeocdn.com") ||
            domain.equals("dailymotion.com") || domain.endsWith(".dailymotion.com") ||
            domain.equals("dmcdn.net") || domain.endsWith(".dmcdn.net") ||
            domain.equals("soundcloud.com") || domain.endsWith(".soundcloud.com") ||
            domain.equals("sndcdn.com") || domain.endsWith(".sndcdn.com") ||
            domain.equals("deezer.com") || domain.endsWith(".deezer.com") ||
            domain.equals("tidal.com") || domain.endsWith(".tidal.com") ||
            domain.equals("primevideo.com") || domain.endsWith(".primevideo.com") ||
            domain.equals("hulu.com") || domain.endsWith(".hulu.com") ||
            domain.equals("max.com") || domain.endsWith(".max.com") ||
            domain.equals("hbomax.com") || domain.endsWith(".hbomax.com") ||
            domain.equals("crunchyroll.com") || domain.endsWith(".crunchyroll.com") ||
            // Essential URL Shorteners & Shared Links (Prevents Broken Outbound Clicks)
            domain.equals("bit.ly") || domain.endsWith(".bit.ly") ||
            domain.equals("tinyurl.com") || domain.endsWith(".tinyurl.com") ||
            domain.equals("t.co") || domain.endsWith(".t.co") ||
            domain.equals("linktr.ee") || domain.endsWith(".linktr.ee") ||
            domain.equals("cutt.ly") || domain.endsWith(".cutt.ly") ||
            domain.equals("is.gd") || domain.endsWith(".is.gd") ||
            domain.equals("ow.ly") || domain.endsWith(".ow.ly") ||
            domain.equals("buff.ly") || domain.endsWith(".buff.ly") ||
            domain.equals("rebrand.ly") || domain.endsWith(".rebrand.ly") ||
            domain.equals("shorturl.at") || domain.endsWith(".shorturl.at") ||
            // Search Engines, Knowledge & Verification
            domain.equals("startpage.com") || domain.endsWith(".startpage.com") ||
            domain.equals("ecosia.org") || domain.endsWith(".ecosia.org") ||
            domain.equals("qwant.com") || domain.endsWith(".qwant.com") ||
            domain.equals("searx.me") || domain.endsWith(".searx.me") ||
            domain.equals("baidu.com") || domain.endsWith(".baidu.com") ||
            domain.equals("yandex.com") || domain.endsWith(".yandex.com") ||
            domain.equals("wolframalpha.com") || domain.endsWith(".wolframalpha.com") ||
            domain.equals("archive.org") || domain.endsWith(".archive.org") ||
            domain.equals("imdb.com") || domain.endsWith(".imdb.com") ||
            domain.equals("rottentomatoes.com") || domain.endsWith(".rottentomatoes.com") ||
            // Travel, Logistics & Local Booking
            domain.equals("booking.com") || domain.endsWith(".booking.com") ||
            domain.equals("agoda.com") || domain.endsWith(".agoda.com") ||
            domain.equals("airbnb.com") || domain.endsWith(".airbnb.com") ||
            domain.equals("expedia.com") || domain.endsWith(".expedia.com") ||
            domain.equals("makemytrip.com") || domain.endsWith(".makemytrip.com") ||
            domain.equals("irctc.co.in") || domain.endsWith(".irctc.co.in") ||
            domain.equals("goibibo.com") || domain.endsWith(".goibibo.com") ||
            domain.equals("cleartrip.com") || domain.endsWith(".cleartrip.com") ||
            domain.equals("tripadvisor.com") || domain.endsWith(".tripadvisor.com") ||
            domain.equals("uber.com") || domain.endsWith(".uber.com") ||
            domain.equals("ola.cabs") || domain.endsWith(".ola.cabs") ||
            domain.equals("rapido.bike") || domain.endsWith(".rapido.bike") ||
            // International E-Commerce
            domain.equals("shopee.com") || domain.endsWith(".shopee.com") ||
            domain.equals("lazada.com") || domain.endsWith(".lazada.com") ||
            domain.equals("tokopedia.com") || domain.endsWith(".tokopedia.com") ||
            domain.equals("taobao.com") || domain.endsWith(".taobao.com") ||
            domain.equals("tmall.com") || domain.endsWith(".tmall.com") ||
            domain.equals("jd.com") || domain.endsWith(".jd.com") ||
            // Cloud, Serverless & Web Hosting Platforms
            domain.equals("docker.com") || domain.endsWith(".docker.com") ||
            domain.equals("npmjs.com") || domain.endsWith(".npmjs.com") ||
            domain.equals("pypi.org") || domain.endsWith(".pypi.org") ||
            domain.equals("render.com") || domain.endsWith(".render.com") ||
            domain.equals("fly.io") || domain.endsWith(".fly.io") ||
            domain.equals("supabase.co") || domain.endsWith(".supabase.co") ||
            domain.equals("supabase.com") || domain.endsWith(".supabase.com") ||
            domain.equals("firebase.google.com") || domain.endsWith(".firebase.google.com") ||
            domain.equals("firebaseio.com") || domain.endsWith(".firebaseio.com") ||
            // Education & MOOCs
            domain.equals("coursera.org") || domain.endsWith(".coursera.org") ||
            domain.equals("edx.org") || domain.endsWith(".edx.org") ||
            domain.equals("udemy.com") || domain.endsWith(".udemy.com") ||
            domain.equals("khanacademy.org") || domain.endsWith(".khanacademy.org") ||
            // Global Search Engines & Browser Infrastructure
            domain.equals("bing.com") || domain.endsWith(".bing.com") ||
            domain.equals("yahoo.com") || domain.endsWith(".yahoo.com") ||
            domain.equals("duckduckgo.com") || domain.endsWith(".duckduckgo.com") ||
            domain.equals("brave.com") || domain.endsWith(".brave.com") ||
            // Captive Portals & Network Login Detection
            domain.equals("connectivitycheck.gstatic.com") ||
            domain.equals("connectivitycheck.android.com") ||
            domain.equals("clients3.google.com") ||
            domain.equals("captive.apple.com") ||
            domain.equals("appleiphonecell.com") ||
            domain.equals("www.msftconnecttest.com") ||
            domain.equals("ipv6.msftconnecttest.com") ||
            domain.equals("msftncsi.com") ||
            domain.equals("detectportal.firefox.com") ||
            domain.equals("connectivity.samsung.com") ||
            domain.equals("captive.vivo.com") ||
            domain.equals("connect.rom.miui.com") ||
            domain.equals("nmcheck.gnome.org") ||
            domain.equals("network-test.debian.org") ||
            // Authentication, SSO & Security Handshakes
            domain.equals("accounts.google.com") || domain.endsWith(".accounts.google.com") ||
            domain.equals("login.microsoftonline.com") ||
            domain.equals("appleid.apple.com") ||
            domain.equals("auth0.com") || domain.endsWith(".auth0.com") ||
            domain.equals("recaptcha.net") || domain.endsWith(".recaptcha.net") ||
            domain.equals("hcaptcha.com") || domain.endsWith(".hcaptcha.com") ||
            domain.equals("challenges.cloudflare.com") ||
            // Global Web Assets, UI Frameworks & Essential CDNs
            domain.equals("floating-ui.com") || domain.endsWith(".floating-ui.com") ||
            domain.equals("b-cdn.net") || domain.endsWith(".b-cdn.net") ||
            domain.equals("bunnycdn.com") || domain.endsWith(".bunnycdn.com") ||
            domain.equals("ad.nl") || domain.endsWith(".ad.nl") ||
            // Global Productivity & Enterprise Communication
            domain.equals("slack.com") || domain.endsWith(".slack.com") ||
            domain.equals("zoom.us") || domain.endsWith(".zoom.us") ||
            domain.equals("notion.so") || domain.endsWith(".notion.so") ||
            domain.equals("figma.com") || domain.endsWith(".figma.com") ||
            domain.equals("linear.app") || domain.endsWith(".linear.app") ||
            // Global Retail & Banking Gateways
            domain.equals("temu.com") || domain.endsWith(".temu.com") ||
            domain.equals("shein.com") || domain.endsWith(".shein.com") ||
            domain.equals("chase.com") || domain.endsWith(".chase.com") ||
            domain.equals("bankofamerica.com") || domain.endsWith(".bankofamerica.com") ||
            domain.equals("wellsfargo.com") || domain.endsWith(".wellsfargo.com") ||
            domain.equals("hdfcbank.com") || domain.endsWith(".hdfcbank.com") ||
            domain.equals("icicibank.com") || domain.endsWith(".icicibank.com") ||
            domain.equals("sbi.co.in") || domain.endsWith(".sbi.co.in");
    }

    /**
     * Matches a domain name against all loaded protection layers.
     * Evaluates exact match, all parent domain suffixes, and heuristic subdomains.
     */
    public static MatchResult evaluate(String rawDomain) {
        if (rawDomain == null) {
            return new MatchResult(Decision.CLEAN, "Clean Traffic", "Whitelisted");
        }

        String domain = rawDomain.trim().toLowerCase(java.util.Locale.US);
        if (domain.endsWith(".")) {
            domain = domain.substring(0, domain.length() - 1);
        }

        // 0. SNOOZE / PAUSE PROTECTION (auto-resumes immediately once timer expires)
        if (isPaused) {
            long until = pauseUntilTimestamp;
            if (until <= 0L || System.currentTimeMillis() < until) {
                return new MatchResult(Decision.CLEAN, "Defense Snoozed/Paused", "Snoozed");
            }
            isPaused = false;
            pauseUntilTimestamp = 0L;
        }

        // 1. CUSTOM USER WHITELIST (Highest Priority 1 - Instant Override)
        String current = domain;
        while (current.contains(".")) {
            if (CUSTOM_WHITELIST.contains(current)) {
                return new MatchResult(Decision.CLEAN, "User Custom Whitelist", "User_Whitelist:" + current);
            }
            int nextDot = current.indexOf('.');
            if (nextDot == -1) break;
            current = current.substring(nextDot + 1);
        }

        // 2. CUSTOM USER BLACKLIST (Priority 2 - Instant User Sinkhole)
        current = domain;
        while (current.contains(".")) {
            if (CUSTOM_BLACKLIST.contains(current)) {
                return new MatchResult(Decision.BLOCK_CUSTOM, "User Custom Blacklist", "User_Blacklist:" + current);
            }
            int nextDot = current.indexOf('.');
            if (nextDot == -1) break;
            current = current.substring(nextDot + 1);
        }

        // 3. FAST-PATH WHITELIST: Essential services skip all filtering instantly in < 0.001ms
        if (isEssentialService(domain)) {
            return new MatchResult(Decision.CLEAN, "Essential Service", "Whitelisted");
        }

        // 4. Suffix walk: sub.adservice.google.com -> adservice.google.com -> google.com
        current = domain;
        while (current.contains(".")) {
            if (SHARED_HOSTING_SUFFIXES.contains(current) && !domain.equals(current)) {
                break;
            }
            if (blockAds && AD_DOMAINS.contains(current)) {
                return new MatchResult(Decision.BLOCK_AD, "Display & Video Ad", "Aegis_Ad_Core:" + current);
            }
            if (blockPopups && POPUP_DOMAINS.contains(current)) {
                return new MatchResult(Decision.BLOCK_POPUP, "Popup & Redirect Gateway", "Aegis_Popup_Core:" + current);
            }
            if (blockTrackers && TRACKER_DOMAINS.contains(current)) {
                return new MatchResult(Decision.BLOCK_TRACKER, "Mobile App Telemetry", "Aegis_Tracker_Core:" + current);
            }
            if (blockFingerprint && FINGERPRINT_DOMAINS.contains(current)) {
                return new MatchResult(Decision.BLOCK_FINGERPRINT, "Device Fingerprinting", "Aegis_Fingerprint:" + current);
            }
            if (blockOem && OEM_DOMAINS.contains(current)) {
                return new MatchResult(Decision.BLOCK_OEM, "OEM System Telemetry", "Aegis_OEM_Telemetry:" + current);
            }
            if (blockMalware && MALWARE_DOMAINS.contains(current)) {
                return new MatchResult(Decision.BLOCK_MALWARE, "Malware & Phishing Threat", "Aegis_Malware:" + current);
            }
            if (blockCryptominers && CRYPTOMINER_DOMAINS.contains(current)) {
                return new MatchResult(Decision.BLOCK_CRYPTOMINER, "In-Browser Cryptominer", "Aegis_CryptoMiner:" + current);
            }

            int nextDot = current.indexOf('.');
            if (nextDot == -1) break;
            current = current.substring(nextDot + 1);
        }

        // 4.5 DYNAMIC AUTO-UPDATED THREAT & EXCEPTION ENGINE (Zero-Breakage Guarded):
        // Evaluates merged live Ads, Trackers, Fingerprinting, and upstream @@|| unbreak exceptions.
        MatchResult dynamicResult = evaluateDynamicRules(domain);
        if (dynamicResult != null) {
            return dynamicResult;
        }

        // 5. Fast Heuristic detection on standard ad, banner, tracker & fingerprinting subdomains
        // Strictly requires at least TWO dots (e.g. ads.example.com, NEVER apex ad.nl or banner.com)
        int firstDot = domain.indexOf('.');
        int lastDot = domain.lastIndexOf('.');
        if (firstDot > 0 && firstDot != lastDot) {
            String parent = domain.substring(firstDot + 1);
            if (!SHARED_HOSTING_SUFFIXES.contains(parent)) {
                // Universal Multi-Label Subdomain Inspection (e.g. us.ads.example.com -> checks "us", "ads")
                String[] labels = domain.split("\\.");
                int subCount = labels.length - 2;
                if (labels.length >= 3 && SHARED_HOSTING_SUFFIXES.contains(labels[labels.length - 2] + "." + labels[labels.length - 1])) {
                    subCount = labels.length - 3;
                }
                for (int i = 0; i < subCount; i++) {
                    String label = labels[i];
                    if (blockAds) {
                        if (AD_SUBDOMAIN_LABELS.contains(label)) {
                            return new MatchResult(Decision.BLOCK_AD, "Heuristic Ad Subdomain", "Aegis_Heuristic:" + domain);
                        }
                        // Numbered or hyphenated ad subdomains (e.g. ads1, ads-us, adserver2, banner-cdn, mobileads-sdk)
                        if (label.startsWith("ads") && label.length() > 3) {
                            char next = label.charAt(3);
                            if ((next >= '0' && next <= '9') || next == '-' || next == '_') {
                                return new MatchResult(Decision.BLOCK_AD, "Heuristic Ad Subdomain", "Aegis_Heuristic:" + domain);
                            }
                        }
                        if (label.startsWith("adserver") || label.startsWith("adservice") ||
                            label.startsWith("ad-server") || label.startsWith("ad-service") ||
                            label.startsWith("adsystem") || label.startsWith("ad-system") ||
                            label.startsWith("adcontent") || label.startsWith("ad-content") ||
                            label.startsWith("addelivery") || label.startsWith("ad-delivery") ||
                            label.startsWith("admanager") || label.startsWith("ad-manager") ||
                            label.startsWith("adcdn") || label.startsWith("ad-cdn") || label.startsWith("ads-cdn") ||
                            label.startsWith("bannerad") || label.startsWith("banner-") || label.startsWith("banner_") ||
                            label.startsWith("banners-") || label.startsWith("banners_") ||
                            label.startsWith("inappad") || label.startsWith("in-app-ad") ||
                            label.startsWith("mobilead") || label.startsWith("mobile-ad") ||
                            label.startsWith("videoad") || label.startsWith("video-ad") ||
                            label.startsWith("nativead") || label.startsWith("native-ad") ||
                            label.startsWith("interstitial") || label.startsWith("rewarded") ||
                            label.startsWith("fullscreen") || label.startsWith("full-screen") ||
                            label.startsWith("appopen") || label.startsWith("app-open") ||
                            label.startsWith("splash") || label.startsWith("playable") ||
                            label.startsWith("mraid") || label.startsWith("preroll") ||
                            label.startsWith("midroll") || label.startsWith("postroll") ||
                            label.startsWith("admediation") || label.startsWith("ad-mediation") ||
                            label.startsWith("ad-auction") || label.startsWith("ad-bidding") ||
                            label.startsWith("sponsoredad") || label.startsWith("promotedad") ||
                            label.startsWith("sponsor-") || label.startsWith("sponsored-") ||
                            label.startsWith("promo-") || label.startsWith("promoted-") ||
                            label.startsWith("popunder")) {
                            return new MatchResult(Decision.BLOCK_AD, "Heuristic Ad Subdomain", "Aegis_Heuristic:" + domain);
                        }
                    }

                    if (blockFingerprint) {
                        if (FINGERPRINT_SUBDOMAIN_LABELS.contains(label) || label.startsWith("fingerprint") || label.equals("fp") || label.startsWith("fp-")) {
                            if (!isProtectedWebsite(domain) && !isEssentialService(domain)) {
                                return new MatchResult(Decision.BLOCK_FINGERPRINT, "Heuristic Fingerprinting Subdomain", "Aegis_Fingerprint_Heuristic:" + domain);
                            }
                        }
                    }

                    if (blockTrackers) {
                        if (TRACKER_SUBDOMAIN_LABELS.contains(label) || label.startsWith("telemetry") || label.startsWith("mobile-telemetry") || label.startsWith("app-telemetry")) {
                            if (!isProtectedWebsite(domain) && !isEssentialService(domain)) {
                                return new MatchResult(Decision.BLOCK_TRACKER, "Heuristic Tracker Subdomain", "Aegis_Tracker_Heuristic:" + domain);
                            }
                        }
                    }
                }

                if (blockAds) {
                    if (domain.startsWith("adserver.") || domain.startsWith("adservers.") ||
                        domain.startsWith("adservice.") || domain.startsWith("adsystem.") ||
                        domain.startsWith("adsystems.") || domain.startsWith("ads-api.") ||
                        domain.startsWith("ad-delivery.") || domain.startsWith("adcontent.") ||
                        domain.startsWith("adcdn.") || domain.startsWith("ads-cdn.") ||
                        domain.startsWith("admanager.") || domain.startsWith("mobileads.") ||
                        domain.startsWith("videoads.") || domain.startsWith("interstitial.") ||
                        domain.startsWith("rewarded.") || domain.startsWith("fullscreen.") ||
                        domain.startsWith("full-screen.") || domain.startsWith("appopen.") ||
                        domain.startsWith("app-open.") || domain.startsWith("splash.") ||
                        domain.startsWith("splashad.") || domain.startsWith("playable.") ||
                        domain.startsWith("playableads.") || domain.startsWith("mraid.") ||
                        domain.startsWith("preroll.") || domain.startsWith("midroll.") ||
                        domain.startsWith("postroll.") || domain.startsWith("adtrack.") ||
                        domain.startsWith("adtracker.") || domain.startsWith("adx.") ||
                        domain.startsWith("appads.") || domain.startsWith("app-ads.") ||
                        domain.startsWith("bannerads.") || domain.startsWith("inappads.") ||
                        domain.startsWith("static-ads.") || domain.startsWith("nativeads.") ||
                        domain.startsWith("displayads.") || domain.startsWith("popup.") ||
                        domain.startsWith("popunder.") || domain.startsWith("servedby.") ||
                        domain.startsWith("sponsored.") || domain.startsWith("promoted.") ||
                        domain.startsWith("adclick.")) {
                        return new MatchResult(Decision.BLOCK_AD, "Heuristic Ad Subdomain", "Aegis_Heuristic:" + domain);
                    }
                }

                if (blockFingerprint) {
                    if (domain.startsWith("fingerprint.") || domain.startsWith("fingerprinting.") || domain.startsWith("device-metrics.") || domain.startsWith("fp.")) {
                        if (!isProtectedWebsite(domain) && !isEssentialService(domain)) {
                            return new MatchResult(Decision.BLOCK_FINGERPRINT, "Heuristic Fingerprinting Subdomain", "Aegis_Fingerprint_Heuristic:" + domain);
                        }
                    }
                }

                if (blockTrackers) {
                    if (domain.startsWith("telemetry.") || domain.startsWith("app-analytics.") || domain.startsWith("mobile-telemetry.") || domain.startsWith("stats-collector.")) {
                        if (!isProtectedWebsite(domain) && !isEssentialService(domain)) {
                            return new MatchResult(Decision.BLOCK_TRACKER, "Heuristic Tracker Subdomain", "Aegis_Tracker_Heuristic:" + domain);
                        }
                    }
                }
            }
        }

        return new MatchResult(Decision.CLEAN, "Clean Traffic", "Whitelisted");
    }

    private static boolean isDynamicException(String domain) {
        if (liveDynamicExceptions.isEmpty() || domain == null) {
            return false;
        }
        String current = domain;
        while (current.contains(".")) {
            if (liveDynamicExceptions.contains(current)) {
                return true;
            }
            int nextDot = current.indexOf('.');
            if (nextDot == -1) break;
            current = current.substring(nextDot + 1);
        }
        return false;
    }

    private static MatchResult evaluateDynamicRules(String domain) {
        if (isProtectedWebsite(domain) || isEssentialService(domain)) {
            return DYNAMIC_DOMAINS.contains(domain)
                ? new MatchResult(Decision.CLEAN, "Protected Web Asset", "Whitelisted")
                : null;
        }
        if (isDynamicException(domain)) {
            return new MatchResult(Decision.CLEAN, "Upstream Unbreak Exception", "Aegis_Dynamic_Exception:" + domain);
        }
        if (blockAds && DYNAMIC_DOMAINS.contains(domain)) {
            return new MatchResult(Decision.BLOCK_AD, "Global Threat Feed (Auto-Updated)", "Aegis_Dynamic_Cloud:" + domain);
        }

        Set<String> fpSet = liveDynamicFingerprints;
        Set<String> trkSet = liveDynamicTrackers;
        Set<String> adSet = liveDynamicAds;
        if (fpSet.isEmpty() && trkSet.isEmpty() && adSet.isEmpty()) {
            return null;
        }

        // Safe suffix walk stops at shared hosting or global protected roots to prevent collateral breakage
        String current = domain;
        while (current.contains(".")) {
            if (SHARED_HOSTING_SUFFIXES.contains(current) || GLOBAL_PROTECTED_ROOTS.contains(current)) {
                break;
            }
            if (blockFingerprint && fpSet.contains(current)) {
                return new MatchResult(Decision.BLOCK_FINGERPRINT, "Auto-Updated Fingerprinting Shield", "Aegis_Live_Fingerprint:" + current);
            }
            if (blockTrackers && trkSet.contains(current)) {
                return new MatchResult(Decision.BLOCK_TRACKER, "Auto-Updated Tracker Shield", "Aegis_Live_Tracker:" + current);
            }
            if (blockAds && adSet.contains(current)) {
                return new MatchResult(Decision.BLOCK_AD, "Auto-Updated Ad Shield", "Aegis_Live_Ad:" + current);
            }
            int nextDot = current.indexOf('.');
            if (nextDot == -1) break;
            current = current.substring(nextDot + 1);
        }
        return null;
    }

    public static int getTotalRulesCount() {
        return AD_DOMAINS.size() + POPUP_DOMAINS.size() + TRACKER_DOMAINS.size() + 
               FINGERPRINT_DOMAINS.size() + OEM_DOMAINS.size() + MALWARE_DOMAINS.size() +
               CRYPTOMINER_DOMAINS.size() + CUSTOM_BLACKLIST.size() + getDynamicRulesCount();
    }
}
