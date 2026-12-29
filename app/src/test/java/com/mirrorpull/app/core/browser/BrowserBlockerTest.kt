package com.mirrorpull.app.core.browser

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserBlockerTest {

    @Test
    fun `isBlockedHost matches default domains subdomains keywords custom list and allowlist`() {
        assertTrue(BrowserBlocker.isBlockedHost("popads.net"))
        assertTrue(BrowserBlocker.isBlockedHost("cdn.sub.propellerads.com"))
        assertTrue(BrowserBlocker.isBlockedHost("xyz-popunder-host.org"))
        assertFalse(BrowserBlocker.isBlockedHost("github.com"))

        val custom = BrowserBlocker.parseDomainList("https://spam.example.com/path, bad-redir.net\nmyad.co.in")
        assertTrue(BrowserBlocker.isBlockedHost("sub.spam.example.com", customBlockedDomains = custom))
        assertTrue(BrowserBlocker.isBlockedHost("bad-redir.net", customBlockedDomains = custom))
        assertTrue(BrowserBlocker.isBlockedHost("www.myad.co.in", customBlockedDomains = custom))

        // Allowlist overrides default and custom lists
        assertFalse(
            BrowserBlocker.isBlockedHost(
                "sub.popads.net",
                customBlockedDomains = setOf("popads.net"),
                allowlistedHosts = setOf("popads.net")
            )
        )
    }

    @Test
    fun `registrableDomain and isSameSite handle standard and multi-part TLDs`() {
        assertEquals("mediafire.com", BrowserBlocker.registrableDomain("dl1.download.mediafire.com"))
        assertEquals("example.co.in", BrowserBlocker.registrableDomain("cdn.files.example.co.in"))
        assertTrue(BrowserBlocker.isSameSite("https://example.com/page", "https://cdn2.example.com/file"))
        assertFalse(BrowserBlocker.isSameSite("https://example.com/page", "https://evil-redirect.net/ad"))
    }

    @Test
    fun `evaluateNavigation blocks ad domains app hijacks and unsolicited cross-domain redirects`() {
        // 1. Ad domain blocked even with user gesture
        val adDecision = BrowserBlocker.evaluateNavigation(
            targetUrl = "https://track.adsterra.com/click?id=1",
            currentPageUrl = "https://filesite.org/item",
            hasUserGesture = true,
            adBlockEnabled = true,
            blockRedirects = true
        )
        assertEquals(NavigationAction.BLOCK_AD_DOMAIN, adDecision.action)
        assertTrue(adDecision.isBlocked)

        // 2. External app hijack scheme blocked
        val hijackDecision = BrowserBlocker.evaluateNavigation(
            targetUrl = "intent://promo/#Intent;scheme=https;end",
            currentPageUrl = "https://filesite.org/item",
            hasUserGesture = true,
            adBlockEnabled = true,
            blockRedirects = true
        )
        assertEquals(NavigationAction.BLOCK_APP_HIJACK, hijackDecision.action)

        // 3. Unsolicited cross-domain auto-redirect blocked
        val redirectDecision = BrowserBlocker.evaluateNavigation(
            targetUrl = "https://random-shady-landing.biz/offer",
            currentPageUrl = "https://filesite.org/item",
            hasUserGesture = false,
            adBlockEnabled = true,
            blockRedirects = true
        )
        assertEquals(NavigationAction.BLOCK_REDIRECT, redirectDecision.action)

        // 4. Same-site subdomain redirect allowed
        val sameSiteDecision = BrowserBlocker.evaluateNavigation(
            targetUrl = "https://cdn.filesite.org/dl/app",
            currentPageUrl = "https://filesite.org/item",
            hasUserGesture = false,
            adBlockEnabled = true,
            blockRedirects = true
        )
        assertEquals(NavigationAction.ALLOW, sameSiteDecision.action)

        // 5. Direct download URL on external CDN allowed even without gesture
        val downloadDecision = BrowserBlocker.evaluateNavigation(
            targetUrl = "https://mirror-cdn.example.net/releases/ubuntu-24.04.iso",
            currentPageUrl = "https://filesite.org/item",
            hasUserGesture = false,
            adBlockEnabled = true,
            blockRedirects = true
        )
        assertEquals(NavigationAction.ALLOW, downloadDecision.action)

        // 6. Explicit user tap on external non-ad link allowed
        val gestureDecision = BrowserBlocker.evaluateNavigation(
            targetUrl = "https://other-clean-mirror.org/page",
            currentPageUrl = "https://filesite.org/item",
            hasUserGesture = true,
            adBlockEnabled = true,
            blockRedirects = true
        )
        assertEquals(NavigationAction.ALLOW, gestureDecision.action)

        // 7. Allowlisted host bypasses auto-redirect guard
        val allowlistDecision = BrowserBlocker.evaluateNavigation(
            targetUrl = "https://trusted-redirect.org/handoff",
            currentPageUrl = "https://filesite.org/item",
            hasUserGesture = false,
            adBlockEnabled = true,
            blockRedirects = true,
            allowlistedHosts = setOf("trusted-redirect.org")
        )
        assertEquals(NavigationAction.ALLOW, allowlistDecision.action)
    }
}
