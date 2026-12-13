package com.android.BioKey

import android.content.pm.ApplicationInfo
import com.android.BioKey.core.data.AppCategory
import com.android.BioKey.core.data.AppClassifier
import com.android.BioKey.core.data.SecurityProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * What auto-sort recognises. It is on by default and locks what it files, so a false match
 * means an app that suddenly asks for a fingerprint.
 */
class AppClassifierTest {

    private fun category(
        pkg: String,
        label: String,
        playCategory: Int = ApplicationInfo.CATEGORY_UNDEFINED
    ) = AppClassifier.categorize(pkg, label, playCategory)

    @Test
    fun theAppsItIsForAreRecognised() {
        val expected = listOf(
            // Finance — banks, wallets, fintech, accounting, brokerages, crypto (even under CATEGORY_PRODUCTIVITY)
            Triple("com.chase.sig.android", "Chase", AppCategory.FINANCE),
            Triple("com.infonow.bofa", "Bank of America", AppCategory.FINANCE),
            Triple("com.wf.wellsfargomobile", "Wells Fargo", AppCategory.FINANCE),
            Triple("com.pnc.ecommerce.mobile", "PNC Mobile", AppCategory.FINANCE),
            Triple("com.usaa.mobile.android.usaa", "USAA", AppCategory.FINANCE),
            Triple("com.truist.mobile.android", "Truist", AppCategory.FINANCE),
            Triple("com.navyfederal.android", "Navy Federal", AppCategory.FINANCE),
            Triple("com.clairmail.fth", "Fifth Third", AppCategory.FINANCE),
            Triple("com.americanexpress.android.acctsvcs.us", "American Express", AppCategory.FINANCE),
            Triple("com.citi.citimobile", "Citi Mobile", AppCategory.FINANCE),
            Triple("com.starfinanz.smob.android.sfinanzstatus", "Sparkasse", AppCategory.FINANCE),
            Triple("com.frostbank.android", "Frost Bank", AppCategory.FINANCE),
            Triple("com.northeastcommcu.mobile", "Northeast Community CU", AppCategory.FINANCE),
            Triple("com.firsttechfcu.mobile", "First Tech", AppCategory.FINANCE),
            Triple("org.abcfcu.app", "ABC Mobile", AppCategory.FINANCE),
            Triple("com.google.android.apps.walletnfcrel", "Google Wallet", AppCategory.FINANCE),
            Triple("com.squareup.cash", "Cash App", AppCategory.FINANCE),
            Triple("com.google.android.apps.nbu.paisa.user", "Google Pay", AppCategory.FINANCE),
            Triple("net.one97.paytm", "Paytm", AppCategory.FINANCE),
            Triple("jp.ne.paypay.android.app", "PayPay", AppCategory.FINANCE),
            Triple("com.intuit.quickbooks", "QuickBooks", AppCategory.FINANCE),
            Triple("com.xero.touch", "Xero", AppCategory.FINANCE),
            Triple("com.monarchmoney.mobile", "Monarch", AppCategory.FINANCE),
            Triple("com.rocketmoney.app", "Rocket Money", AppCategory.FINANCE),
            Triple("at.interactivebrokers.ibkr", "IBKR Mobile", AppCategory.FINANCE),
            Triple("org.toshi", "Coinbase Wallet", AppCategory.FINANCE),
            Triple("co.mona.android", "Crypto.com", AppCategory.FINANCE),
            Triple("com.gemini.android.app", "Gemini", AppCategory.FINANCE),
            // Auth — password managers & 2FA authenticators (filed under Personal, not Work)
            Triple("com.google.android.apps.authenticator2", "Authenticator", AppCategory.AUTH),
            Triple("com.duosecurity.duomobile", "Duo Mobile", AppCategory.AUTH),
            Triple("com.x8bit.bitwarden", "Bitwarden", AppCategory.AUTH),
            Triple("com.onepassword.android", "1Password", AppCategory.AUTH),
            // Social — messaging, social networks, dating
            Triple("com.whatsapp", "WhatsApp", AppCategory.SOCIAL),
            Triple("org.thoughtcrime.securesms", "Signal", AppCategory.SOCIAL),
            Triple("com.google.android.apps.messaging", "Messages", AppCategory.SOCIAL),
            Triple("jp.naver.line.android", "LINE", AppCategory.SOCIAL),
            Triple("com.twitter.android", "X", AppCategory.SOCIAL),
            // Work — strictly workplace/office/enterprise apps
            Triple("com.Slack", "Slack", AppCategory.WORK),
            Triple("com.microsoft.teams", "Teams", AppCategory.WORK),
            Triple("com.microsoft.office.outlook", "Outlook", AppCategory.WORK),
            Triple("com.microsoft.office.word", "Word", AppCategory.WORK),
            Triple("com.google.android.apps.docs", "Drive", AppCategory.WORK),
            Triple("com.dropbox.android", "Dropbox", AppCategory.WORK),
            Triple("com.github.android", "GitHub", AppCategory.WORK),
            // Personal (PRIVACY) — personal email, browsers, galleries, notes, files, medical
            Triple("com.google.android.gm", "Gmail", AppCategory.PRIVACY),
            Triple("ch.protonmail.android", "Proton Mail", AppCategory.PRIVACY),
            Triple("com.google.android.apps.photos", "Photos", AppCategory.PRIVACY),
            Triple("com.google.android.keep", "Keep Notes", AppCategory.PRIVACY),
            Triple("com.android.chrome", "Chrome", AppCategory.PRIVACY),
            Triple("org.torproject.torbrowser", "Tor Browser", AppCategory.PRIVACY)
        )
        for ((pkg, label, expectedCategory) in expected) {
            assertEquals(pkg, expectedCategory, category(pkg, label, ApplicationInfo.CATEGORY_PRODUCTIVITY))
        }
    }

    @Test
    fun presetProfileMappingIsWellOrganized() {
        assertEquals(SecurityProfile.PRESET_FINANCE, AppClassifier.presetProfileFor(AppCategory.FINANCE))
        assertEquals(SecurityProfile.PRESET_SOCIAL, AppClassifier.presetProfileFor(AppCategory.SOCIAL))
        assertEquals(SecurityProfile.PRESET_WORK, AppClassifier.presetProfileFor(AppCategory.WORK))
        // Password managers and 2FA authenticators belong in Personal, not Work.
        assertEquals(SecurityProfile.PRESET_PERSONAL, AppClassifier.presetProfileFor(AppCategory.AUTH))
        assertEquals(SecurityProfile.PRESET_PERSONAL, AppClassifier.presetProfileFor(AppCategory.PRIVACY))
        assertNull(AppClassifier.presetProfileFor(AppCategory.SYSTEM))
        assertNull(AppClassifier.presetProfileFor(AppCategory.GENERAL))
    }

    @Test
    fun utilitiesGamesAndBroadProductivityAppsAreNeverAutoLocked() {
        // Calculators, clocks, cameras, calendars, and utilities MUST NOT land in Work even when
        // Android reports CATEGORY_PRODUCTIVITY or CATEGORY_IMAGE.
        val neverLocked = listOf(
            Triple("com.google.android.calculator", "Calculator", ApplicationInfo.CATEGORY_PRODUCTIVITY),
            Triple("com.sec.android.app.popupcalculator", "Calculator", ApplicationInfo.CATEGORY_PRODUCTIVITY),
            Triple("com.example.scientificcalc", "Scientific Calculator", ApplicationInfo.CATEGORY_PRODUCTIVITY),
            Triple("com.google.android.deskclock", "Clock", ApplicationInfo.CATEGORY_PRODUCTIVITY),
            Triple("com.google.android.GoogleCamera", "Camera", ApplicationInfo.CATEGORY_IMAGE),
            Triple("com.google.android.calendar", "Calendar", ApplicationInfo.CATEGORY_PRODUCTIVITY),
            Triple("com.google.android.apps.recorder", "Recorder", ApplicationInfo.CATEGORY_PRODUCTIVITY),
            Triple("com.google.android.apps.translate", "Translate", ApplicationInfo.CATEGORY_PRODUCTIVITY),
            Triple("com.google.android.apps.bard", "Gemini", ApplicationInfo.CATEGORY_PRODUCTIVITY),
            Triple("com.android.vending", "Google Play Store", ApplicationInfo.CATEGORY_UNDEFINED),
            Triple("com.google.android.apps.chromecast.app", "Google Home", ApplicationInfo.CATEGORY_PRODUCTIVITY),
            Triple("com.motorola.launcher3", "Moto App Launcher", ApplicationInfo.CATEGORY_UNDEFINED),
            Triple("com.example.planner", "Planner", ApplicationInfo.CATEGORY_PRODUCTIVITY),
            Triple("com.example.photoeditor", "Photo Editor", ApplicationInfo.CATEGORY_IMAGE),
            Triple("com.intsig.camscanner", "CamScanner", ApplicationInfo.CATEGORY_PRODUCTIVITY),
            Triple("com.strava", "Strava", ApplicationInfo.CATEGORY_UNDEFINED),
            Triple("com.garmin.android.apps.connectmobile", "Garmin Connect", ApplicationInfo.CATEGORY_UNDEFINED),
            Triple("com.footlocker.approved", "Foot Locker", ApplicationInfo.CATEGORY_UNDEFINED),
            Triple("com.mintmobile.app", "Mint Mobile", ApplicationInfo.CATEGORY_UNDEFINED),
            Triple("com.walmart.sparkdriver", "Spark Driver", ApplicationInfo.CATEGORY_UNDEFINED),
            Triple("com.example.radio", "Online Radio", ApplicationInfo.CATEGORY_AUDIO),
            Triple("com.example.game", "Goalkeeper Hero", ApplicationInfo.CATEGORY_GAME),
            Triple("com.example.cashfrenzy", "Cash Frenzy", ApplicationInfo.CATEGORY_GAME),
            Triple("com.example.wordscapes", "Wordscapes", ApplicationInfo.CATEGORY_GAME),
            Triple("com.example.royalmatch", "Royal Match", ApplicationInfo.CATEGORY_GAME),
            Triple("com.example.gamefcu", "Arcade FCU", ApplicationInfo.CATEGORY_GAME),
            Triple("com.duolingo", "Duolingo", ApplicationInfo.CATEGORY_UNDEFINED),
            Triple("org.lineageos.recorder", "Recorder", ApplicationInfo.CATEGORY_UNDEFINED)
        )
        for ((pkg, label, playCat) in neverLocked) {
            val cat = category(pkg, label, playCat)
            assertNull("Expected $pkg ($label) not to be auto-locked, but got $cat", AppClassifier.presetProfileFor(cat))
        }
    }

    @Test
    fun knownNamesBeatBroadCategoriesAndOnlySocialFallbackApplies() {
        assertEquals(AppCategory.PRIVACY, category("com.android.chrome", "Chrome", ApplicationInfo.CATEGORY_PRODUCTIVITY))
        assertEquals(AppCategory.PRIVACY, category("org.mozilla.firefox", "Firefox", ApplicationInfo.CATEGORY_PRODUCTIVITY))
        assertEquals(AppCategory.PRIVACY, category("com.google.android.gm", "Gmail", ApplicationInfo.CATEGORY_SOCIAL))
        assertEquals(AppCategory.WORK, category("com.Slack", "Slack", ApplicationInfo.CATEGORY_SOCIAL))
        // Unknown third-party social apps still classify via CATEGORY_SOCIAL.
        assertEquals(AppCategory.SOCIAL, category("com.example.circle", "Circle", ApplicationInfo.CATEGORY_SOCIAL))
        // Unknown productivity/image apps do NOT auto-lock.
        assertNotEquals(AppCategory.WORK, category("com.example.todo", "Simple Checklist", ApplicationInfo.CATEGORY_PRODUCTIVITY))
        assertNotEquals(AppCategory.PRIVACY, category("com.example.wallpapers", "HD Wallpapers", ApplicationInfo.CATEGORY_IMAGE))
    }
}
