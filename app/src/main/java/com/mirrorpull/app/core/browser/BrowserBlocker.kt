package com.mirrorpull.app.core.browser

import com.mirrorpull.app.core.engine.HttpHeaderUtils
import java.net.URI
import java.util.Locale

enum class NavigationAction {
    ALLOW,
    BLOCK_AD_DOMAIN,
    BLOCK_APP_HIJACK,
    BLOCK_REDIRECT
}

data class NavigationDecision(
    val action: NavigationAction,
    val targetHost: String,
    val reason: String
) {
    val isBlocked: Boolean get() = action != NavigationAction.ALLOW
}

/**
 * Pure-JVM multi-layer blocker for download sites:
 * 1. Curated ad, popunder, push-spam, redirector, tracker & miner domain blocklist + user custom list
 * 2. Top-level redirect guard (blocks ad domains, intent:// hijacks, and cross-domain auto-redirects)
 * 3. Registrable base-domain helper so legitimate subdomains (e.g. dl.site.com) stay allowed
 * 4. Lightweight JS anti-popunder shield injected when AdBlock/Popup blocking is active
 */
object BrowserBlocker {

    val DEFAULT_BLOCKED_DOMAINS: Set<String> = setOf(
        // Major ad networks
        "doubleclick.net", "googlesyndication.com", "googleadservices.com", "adservice.google.com",
        "adnxs.com", "amazon-adsystem.com", "criteo.com", "criteo.net", "pubmatic.com",
        "rubiconproject.com", "openx.net", "smartadserver.com", "casalemedia.com", "advertising.com",
        "adform.net", "adsrvr.org", "media.net", "taboola.com", "outbrain.com", "mgid.com",
        "revcontent.com", "zergnet.com", "infolinks.com", "bidvertiser.com", "buysellads.com",
        "carbonads.net", "moatads.com", "adroll.com", "yieldmo.com", "sharethrough.com",
        "triplelift.com", "33across.com", "lijit.com", "sovrn.com", "indexww.com",
        "contextweb.com", "teads.tv", "undertone.com", "kargo.com", "gumgum.com",
        // Notorious download-site popunder, redirect & clickjack networks
        "popads.net", "popcash.net", "popmyads.com", "propellerads.com", "propellerclick.com",
        "adsterra.com", "highperformanceformat.com", "highcpmrevenuegate.com", "profitablegatecpm.com",
        "profitabledisplaynetwork.com", "effectivegatecpm.com", "monetag.com", "alwingulla.com",
        "onclickalgo.com", "onclickads.net", "onclickmax.com", "onclickmega.com", "onclickperformance.com",
        "clickadu.com", "ad-maven.com", "admaven.com", "galaksion.com", "hilltopads.net",
        "hilltopads.com", "exoclick.com", "exosrv.com", "magsrv.com", "pemsrv.com", "realsrv.com",
        "tsyndicate.com", "trafficjunky.net", "trafficstars.com", "juicyads.com", "adcash.com",
        "acscdn.com", "acint.net", "a-ads.com", "yllix.com", "adf.ly", "bc.vc", "ouo.io",
        "ouo.press", "linkvertise.com", "exe.io", "shrinkme.io", "shortest.link", "sh.st",
        "adfly.com", "clksite.com", "clkmein.com", "clk.sh", "za.gl", "fc.lc", "tii.la",
        "cpmlink.net", "ay.live", "gplinks.co", "droplink.co", "mdiskshortner.link",
        "tnlink.in", "rocklinks.net", "shareus.io", "adshrink.it", "cuty.io", "shrinkearn.com",
        "zerocdn.com", "whourl.com", "bestadbid.com", "syndication.realsrv.com",
        "delivery.clickadilla.com", "clickadilla.com", "adskeeper.com", "adskeeper.co.uk",
        "betterbanners.org", "cpmstar.com", "erolove.in", "fastclick.net", "go2cloud.org",
        "hasoffers.com", "intentiq.com", "linkbux.com", "megapush.com", "pushground.com",
        "richpush.co", "richads.com", "notix.io", "notifpush.com", "onesignal.com",
        "pushwelcome.com", "evadav.com", "rollerads.com", "kadam.net", "adtarget.me",
        "adspyglass.com", "twinrdsrv.com", "twinrdengine.com", "dwin1.com", "awstrack.me",
        "skimresources.com", "viglink.com", "jdoqocy.com", "tkqlhce.com", "anrdoezrs.net",
        // Analytics, session recorders & trackers
        "google-analytics.com", "googletagmanager.com", "scorecardresearch.com", "quantserve.com",
        "hotjar.com", "clarity.ms", "fullstory.com", "mixpanel.com", "branch.io", "app.link",
        // Crypto miners & shady redirectors
        "coinhive.com", "coin-hive.com", "jsecoin.com", "cryptoloot.pro", "minero.cc"
    )

    private val BLOCKED_HOST_KEYWORDS = listOf(
        "popunder", "popads", "popcash", "onclickad", "adserver", "clicktrack",
        "adredir", "redirect.php", "trackclick"
    )

    private val BLOCKED_HIJACK_SCHEMES = setOf(
        "intent", "market", "tg", "whatsapp", "fb", "instagram", "twitter",
        "snssdk", "shopee", "amzn", "tel", "sms", "mailto", "itms-apps"
    )

    private val TWO_PART_PUBLIC_SUFFIXES = setOf(
        "co.uk", "org.uk", "ac.uk", "co.in", "net.in", "org.in", "gov.in",
        "com.au", "net.au", "org.au", "co.jp", "co.kr", "com.br", "co.za"
    )

    /**
     * Parses a comma/space/newline separated string of user-blocked domains.
     */
    fun parseDomainList(raw: String): Set<String> = raw
        .split(Regex("""[\s,;]+"""))
        .map { normalizeHost(it) }
        .filter { it.isNotBlank() && it.contains('.') }
        .toSet()

    fun normalizeHost(input: String): String {
        val trimmed = input.trim().lowercase(Locale.ROOT)
        val withoutScheme = trimmed.substringAfter("://", trimmed)
        return withoutScheme
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore(':')
            .removePrefix("www.")
            .trim('.')
    }

    fun extractHost(url: String): String =
        runCatching { URI(url).host?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty() }
            .getOrDefault("")

    fun extractScheme(url: String): String =
        url.substringBefore(':', "").trim().lowercase(Locale.ROOT)

    /**
     * Returns registrable base domain (e.g. "dl1.mediafire.com" -> "mediafire.com",
     * "cdn.example.co.in" -> "example.co.in").
     */
    fun registrableDomain(host: String): String {
        val clean = normalizeHost(host)
        val parts = clean.split('.').filter { it.isNotBlank() }
        if (parts.size <= 2) return clean
        val lastTwo = "${parts[parts.size - 2]}.${parts.last()}"
        return if (lastTwo in TWO_PART_PUBLIC_SUFFIXES && parts.size >= 3) {
            "${parts[parts.size - 3]}.$lastTwo"
        } else {
            lastTwo
        }
    }

    fun isSameSite(urlA: String, urlB: String): Boolean {
        val hostA = extractHost(urlA)
        val hostB = extractHost(urlB)
        if (hostA.isBlank() || hostB.isBlank()) return false
        return registrableDomain(hostA) == registrableDomain(hostB)
    }

    fun isBlockedHost(
        host: String,
        customBlockedDomains: Set<String> = emptySet(),
        allowlistedHosts: Set<String> = emptySet()
    ): Boolean {
        val clean = normalizeHost(host)
        if (clean.isBlank()) return false
        if (allowlistedHosts.any { allowed ->
                val a = normalizeHost(allowed)
                clean == a || clean.endsWith(".$a")
            }
        ) {
            return false
        }
        if (customBlockedDomains.any { b -> clean == b || clean.endsWith(".$b") }) {
            return true
        }
        if (DEFAULT_BLOCKED_DOMAINS.any { b -> clean == b || clean.endsWith(".$b") }) {
            return true
        }
        return BLOCKED_HOST_KEYWORDS.any { clean.contains(it) }
    }

    fun evaluateNavigation(
        targetUrl: String,
        currentPageUrl: String,
        hasUserGesture: Boolean,
        adBlockEnabled: Boolean,
        blockRedirects: Boolean,
        customBlockedDomains: Set<String> = emptySet(),
        allowlistedHosts: Set<String> = emptySet()
    ): NavigationDecision {
        val scheme = extractScheme(targetUrl)
        val targetHost = extractHost(targetUrl)

        if (scheme.isNotBlank() && scheme !in setOf("http", "https", "about", "data", "blob")) {
            if (scheme in BLOCKED_HIJACK_SCHEMES || !hasUserGesture) {
                return NavigationDecision(
                    action = NavigationAction.BLOCK_APP_HIJACK,
                    targetHost = scheme,
                    reason = "Blocked redirect to external app ($scheme://)"
                )
            }
        }

        if (scheme !in setOf("http", "https")) {
            return NavigationDecision(NavigationAction.ALLOW, targetHost, "")
        }

        if (adBlockEnabled && isBlockedHost(targetHost, customBlockedDomains, allowlistedHosts)) {
            return NavigationDecision(
                action = NavigationAction.BLOCK_AD_DOMAIN,
                targetHost = targetHost,
                reason = "Blocked ad/popup domain: $targetHost"
            )
        }

        // Block unsolicited cross-domain auto-redirects (classic download-site hijack)
        val hasOrigin = currentPageUrl.startsWith("http://") || currentPageUrl.startsWith("https://")
        val targetIsAllowed = allowlistedHosts.any { a ->
            val na = normalizeHost(a)
            targetHost == na || targetHost.endsWith(".$na")
        }
        if (blockRedirects && hasOrigin && !hasUserGesture && !targetIsAllowed &&
            !isSameSite(currentPageUrl, targetUrl) &&
            !HttpHeaderUtils.isLikelyDownloadUrl(targetUrl, null)
        ) {
            return NavigationDecision(
                action = NavigationAction.BLOCK_REDIRECT,
                targetHost = targetHost,
                reason = "Blocked automatic redirect to $targetHost"
            )
        }

        return NavigationDecision(NavigationAction.ALLOW, targetHost, "")
    }

    /**
     * Lightweight anti-popunder script injected when popup blocking is enabled.
     * Neutralizes window.open spam and full-screen invisible click-jack overlays.
     */
    const val ANTI_POPUP_JS: String = """
        (function() {
          if (window.__mirrorPullShield) return;
          window.__mirrorPullShield = true;
          var origOpen = window.open;
          window.open = function(url, name, specs) {
            try {
              var u = (url || '').toString();
              if (!u || u === 'about:blank') return null;
              if (navigator.userActivation && !navigator.userActivation.isActive) return null;
              return null;
            } catch (e) { return null; }
          };
          function stripOverlays() {
            try {
              var els = document.querySelectorAll('div, a, section');
              var vw = window.innerWidth || 1, vh = window.innerHeight || 1;
              for (var i = 0; i < els.length; i++) {
                var el = els[i];
                var cs = window.getComputedStyle(el);
                if (!cs) continue;
                var z = parseInt(cs.zIndex, 10);
                if ((cs.position === 'fixed' || cs.position === 'absolute') && z >= 9999) {
                  var r = el.getBoundingClientRect();
                  var coversScreen = r.width >= vw * 0.75 && r.height >= vh * 0.75;
                  var invisible = parseFloat(cs.opacity) <= 0.05 || cs.backgroundColor === 'rgba(0, 0, 0, 0)';
                  if (coversScreen && invisible && !el.querySelector('input, video, form')) {
                    el.style.pointerEvents = 'none';
                  }
                }
              }
            } catch (e) {}
          }
          setTimeout(stripOverlays, 800);
          setTimeout(stripOverlays, 2500);
        })();
    """
}
