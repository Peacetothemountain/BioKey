package com.android.BioKey.core.data

import android.content.pm.ApplicationInfo
import java.util.Locale

/** What kind of app something is: chooses the profile auto-sort puts it in. Never shown. */
enum class AppCategory { FINANCE, AUTH, SOCIAL, WORK, PRIVACY, SYSTEM, GENERAL }

/**
 * Classifies installed apps for profile auto-sort using a precision-first pipeline:
 *
 * 1. Curated exact package IDs and verified package prefixes (highest confidence, beats Play
 *    categories and ambiguous labels — e.g. `com.gemini.android.app` is Finance while Google
 *    Gemini `com.google.android.apps.bard` is untouched).
 * 2. Non-sensitive Android `ApplicationInfo.CATEGORY_*` guard (never auto-locks games, audio,
 *    video, news, maps, or accessibility tools).
 * 3. Everyday utility & system tool guard (never auto-locks calculators, clocks, cameras,
 *    weather, calendars, keyboards, launchers, fitness trackers, photo editors, scanners, etc.).
 * 4. High-precision keyword matching ordered Finance → Auth → Social → Work → Personal, avoiding
 *    generic substring traps and never mapping `CATEGORY_PRODUCTIVITY` or `CATEGORY_IMAGE` to a
 *    locked profile (Android places calculators, utilities, and banking apps under productivity).
 * 5. Conservative `CATEGORY_SOCIAL` fallback for non-system, non-utility apps.
 */
object AppClassifier {

    /**
     * Exact package names (lowercased) with unambiguous categories. Checked before any Play
     * category or utility filter so real sensitive apps are always placed accurately.
     */
    private val EXACT_PACKAGES: Map<String, AppCategory> = buildMap {
        fun addAll(category: AppCategory, vararg pkgs: String) {
            for (pkg in pkgs) put(pkg.lowercase(Locale.ROOT), category)
        }

        // ---- FINANCE: Banks, credit unions, cards, payments, brokerages, tax, accounting, crypto ----
        addAll(
            AppCategory.FINANCE,
            // Major US banks & credit unions
            "com.chase.sig.android",
            "com.infonow.bofa",
            "com.wf.wellsfargomobile",
            "com.citi.citimobile",
            "com.konylabs.capitalone",
            "com.discoverfinancial.mobile",
            "com.usbank.mobilebanking",
            "com.pnc.ecommerce.mobile",
            "com.usaa.mobile.android.usaa",
            "com.truist.mobile.android",
            "com.navyfederal.android",
            "com.tdbank",
            "com.td",
            "com.bmo.mobile",
            "com.bmoharris",
            "com.huntington.m",
            "com.regions.mobbanking",
            "com.clairmail.fth",
            "com.citizensbank",
            "com.mtb.mbanking",
            "com.key.android",
            "com.ally.mobilebanking",
            "com.sofi.mobile",
            "com.synchrony.mysynchrony",
            "com.gs.marcus",
            "com.onedebit.chime",
            "com.varomoney.bank",
            "com.current.app",
            "com.mercury.banking",
            "com.brex.mobile",
            "com.ramp.android",
            "com.becu.android",
            "org.penfed.mobile",
            "com.alliantcreditunion.mobile",
            "com.golden1.mobile",
            "com.dcu.mobile",
            // International banks & neobanks
            "com.monzo.android",
            "com.starlingbank.android",
            "com.barclays.android.barclaysmobilebanking",
            "uk.co.hsbc.hsbcukmobilebanking",
            "com.grppl.android.shell.cmblloyds",
            "com.rbs.mobile.android.natwest",
            "com.grppl.android.shell.halifax",
            "uk.co.santander.santanderuk",
            "uk.co.nationwide.mobile",
            "de.number26.android",
            "com.bunq.android",
            "com.revolut.revolut",
            "com.transferwise.android",
            "com.nu.production",
            "br.com.intermedium",
            "com.itau",
            "com.bradesco",
            "com.starfinanz.smob.android.sfinanzstatus",
            "com.db.pwcc.dbmobile",
            "de.commerzbanking.mobil",
            "com.ing.mobile",
            "com.bbva.bbvacontigo",
            "es.lacaixa.mobile.android.newwapicon",
            "nl.rabomobiel",
            "com.abnamro.nl.mobile.payments",
            "com.rbc.mobile.android",
            "com.scotiabank.banking",
            "com.cibc.android.mobi",
            "com.tangerine.mobile",
            "com.wealthsimple",
            "com.questrade.mobile",
            "com.commbank.netbank",
            "com.anz.android.gomoney",
            "org.westpac.bank",
            "au.com.nab.mobile",
            "com.dbs.sg.dbsmbanking",
            "com.ocbc.mobile",
            "com.uob.mightyapp",
            // Wallets, P2P, BNPL & merchant payments
            "com.google.android.apps.walletnfcrel",
            "com.google.android.apps.nbu.paisa.user",
            "com.samsung.android.spay",
            "com.venmo",
            "com.paypal.android.p2pmobile",
            "com.paypal.merchant.client",
            "com.squareup.cash",
            "com.squareup",
            "com.zellepay.zelle",
            "net.one97.paytm",
            "jp.ne.paypay.android.app",
            "com.phonepe.app",
            "com.globe.gcash.android",
            "com.paymaya",
            "com.mercadopago.wallet",
            "com.eg.android.alipaygphone",
            "viva.republica.toss",
            "com.dreamplug.androidapp",
            "com.klarna.android",
            "com.affirm.central",
            "com.afterpaymobile.us",
            "com.remitly.androidapp",
            "com.westernunion.android.mtapp",
            "com.moneygram.mobile",
            "com.stripe.android.dashboard",
            // Brokerages, investing & retirement
            "com.fidelity.android",
            "com.vanguard",
            "com.schwab.mobile",
            "com.etrade.mobilepro.activity",
            "com.tdameritrade.mobile3",
            "com.robinhood.android",
            "com.webull.trade",
            "com.moomoo.trade",
            "at.interactivebrokers.ibkr",
            "com.tastytrade.mobile",
            "com.wealthfront.app",
            "com.betterment",
            "com.acorns.android",
            "com.stash.stashinvest",
            "com.public.app",
            "com.m1finance.android",
            "com.merrill.myml",
            "com.morganstanley.clientmobile.prod",
            "com.empower.android",
            "com.personalcapital.pcapandroid",
            "com.troweprice.mobile",
            "com.principal.mobile",
            "org.tiaa.mobile",
            "com.edwardjones.mobile",
            "com.computershare.mobile",
            "com.carta.mobile",
            "com.avuscapital.trading212",
            "nl.degiro.trader",
            "com.etoro.openbook",
            "com.zerodha.kite3",
            "com.nextbillion.groww",
            // Budgeting, credit scores, taxes & accounting
            "com.youneedabudget.evergreen.app",
            "com.monarchmoney.mobile",
            "com.rocketmoney.app",
            "com.copilot.money",
            "com.splitwise.splitwisemobile",
            "com.nerdwallet.android",
            "com.creditkarma.mobile",
            "com.intuit.ck",
            "com.intuit.turbotax.mobile",
            "com.intuit.quickbooks",
            "com.intuit.qbse",
            "com.xero.touch",
            "com.freshbooks.andromeda",
            "com.quicken.simplifi",
            "com.expensify.chat",
            "com.experian.android",
            "com.equifax.myequifax",
            "com.transunion.tuapp",
            "com.hrblock.blockmobile",
            "com.taxact.express",
            // Crypto exchanges & self-custody wallets
            "com.coinbase.android",
            "org.toshi",
            "com.binance.dev",
            "com.binance.us",
            "com.kraken.invest.app",
            "com.kraken.trade",
            "com.gemini.android.app",
            "co.mona.android",
            "com.kucoin.android",
            "com.bybit.app",
            "com.okinc.okex.gp",
            "net.bitstamp.android",
            "com.uphold.wallet",
            "zapsolutions.strike",
            "com.river.app",
            "com.foldapp",
            "io.metamask",
            "com.wallet.crypto.trustapp",
            "app.phantom",
            "exodusmovement.exodus",
            "me.rainbow",
            "com.debank.rabbymobile",
            "com.ledger.live",
            "io.trezor.suite",
            "org.electrum.electrum",
            "io.bluewallet.bluewallet",
            "io.muun.apollo",
            "com.solflare.mobile",
            "com.uniswap.mobile",
            "com.chainapsis.keplr",
            "com.ton_keeper",
            "com.bitpay.wallet",
            "piuk.blockchain.android"
        )

        // ---- AUTH: Password managers & 2FA authenticators (filed into Personal) ----
        addAll(
            AppCategory.AUTH,
            PasswordManager.VIRTUAL_PACKAGE,
            PasswordManager.CREDENTIAL_MANAGER,
            "com.google.android.apps.authenticator2",
            "com.azure.authenticator",
            "com.authy.authy",
            "com.twofasapp",
            "com.beemdevelopment.aegis",
            "io.ente.auth",
            "org.fedorahosted.freeotp",
            "org.liberty.android.freeotpplus",
            "com.yubico.yubioath",
            "com.duosecurity.duomobile",
            "com.okta.android.auth",
            "com.pingidentity.pingid",
            "com.x8bit.bitwarden",
            "com.onepassword.android",
            "com.agilebits.onepassword",
            "proton.android.pass",
            "com.nordpass.android.app.password.manager",
            "com.dashlane",
            "com.lastpass.lpandroid",
            "com.callpod.android_apps.keeper",
            "com.kunzisoft.keepass.free",
            "com.kunzisoft.keepass.libre",
            "com.kunzisoft.keepass.pro",
            "keepass2android.keepass2android",
            "keepass2android.keepass2android_nonet",
            "io.enpass.app",
            "com.siber.roboform",
            "com.samsung.android.samsungpass"
        )

        // ---- SOCIAL: Messaging, social networks & dating ----
        addAll(
            AppCategory.SOCIAL,
            "com.whatsapp",
            "com.whatsapp.w4b",
            "org.telegram.messenger",
            "org.thunderdog.challegram",
            "org.thoughtcrime.securesms",
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "com.facebook.orca",
            "com.facebook.mlite",
            "com.facebook.katana",
            "com.facebook.lite",
            "com.instagram.android",
            "com.instagram.barcelona",
            "com.twitter.android",
            "com.snapchat.android",
            "com.zhiliaoapp.musically",
            "com.ss.android.ugc.trill",
            "com.discord",
            "com.reddit.frontpage",
            "com.pinterest",
            "com.tumblr",
            "com.linkedin.android",
            "org.joinmastodon.android",
            "xyz.blueskyweb.app",
            "com.tencent.mm",
            "jp.naver.line.android",
            "com.viber.voip",
            "com.kakao.talk",
            "im.vector.app",
            "io.element.android.x",
            "network.loki.messenger",
            "ch.threema.app",
            "org.briarproject.briar.android",
            "com.beeper.android",
            "com.groupme.android",
            "kik.android",
            "com.nextdoor",
            "com.bereal.ft",
            "com.textra",
            "com.moez.qksms",
            "org.fossify.messages",
            "xyz.klinker.messenger",
            "co.hinge.app",
            "com.tinder",
            "com.bumble.app",
            "com.grindrapp.android",
            "com.badoo.mobile",
            "com.okcupid.okcupid",
            "com.match.android.matchmobile",
            "co.feeld",
            "com.coffeemeetsbagel"
        )

        // ---- WORK: Strictly workplace comms, office suites, cloud work docs, dev, CRM, HR, eSign ----
        addAll(
            AppCategory.WORK,
            "com.slack",
            "com.microsoft.teams",
            "us.zoom.videomeetings",
            "com.cisco.wx2.android",
            "com.google.android.apps.meetings",
            "com.google.android.apps.dynamite",
            "com.microsoft.office.outlook",
            "com.google.android.apps.docs",
            "com.google.android.apps.docs.editors.docs",
            "com.google.android.apps.docs.editors.sheets",
            "com.google.android.apps.docs.editors.slides",
            "com.microsoft.office.officehubrow",
            "com.microsoft.office.word",
            "com.microsoft.office.excel",
            "com.microsoft.office.powerpoint",
            "com.microsoft.office.onenote",
            "com.microsoft.skydrive",
            "com.microsoft.sharepoint",
            "com.microsoft.windowsintune.companyportal",
            "com.dropbox.android",
            "com.box.android",
            "notion.id",
            "com.evernote",
            "io.coda.android",
            "com.atlassian.android.jira.core",
            "com.atlassian.android.confluence.core",
            "com.atlassian.bitbucket",
            "com.trello",
            "com.asana.app",
            "com.monday.monday",
            "co.mangotechnologies.clickup",
            "com.linear",
            "com.basecamp.bc3",
            "com.basecamp.bc4",
            "com.github.android",
            "com.gitlab.mobile",
            "com.figma.mirror",
            "com.realtimeboard",
            "com.salesforce.chatter",
            "com.hubspot.android",
            "com.zendesk.android",
            "io.intercom.android",
            "com.workday.workdroidapp",
            "com.adpmobile.android",
            "com.rippling.mobile",
            "com.bamboohr.bamboohr",
            "com.docusign.ink",
            "com.adobe.echosign"
        )

        // ---- PRIVACY (Personal profile): Personal email, browsers, galleries, notes, files, medical, VPN ----
        addAll(
            AppCategory.PRIVACY,
            // Personal email
            "com.google.android.gm",
            "ch.protonmail.android",
            "com.fastmail.app",
            "de.tutao.tutanota",
            "com.yahoo.mobile.client.android.mail",
            "net.thunderbird.android",
            "com.fsck.k9",
            "eu.faircode.email",
            "com.readdle.spark",
            "com.superhuman.mail",
            "com.samsung.android.email.provider",
            "com.easilydo.mail",
            "me.bluemail.mail",
            "io.canarymail.android",
            // Web browsers
            "com.android.chrome",
            "com.chrome.beta",
            "com.chrome.dev",
            "com.chrome.canary",
            "org.mozilla.firefox",
            "org.mozilla.firefox_beta",
            "org.mozilla.fenix",
            "org.mozilla.focus",
            "org.mozilla.klar",
            "org.mozilla.fennec_fdroid",
            "us.spotco.fennec_dos",
            "org.ironfoxoss.ironfox",
            "net.waterfox.android.release",
            "com.brave.browser",
            "com.duckduckgo.mobile.android",
            "com.opera.browser",
            "com.opera.mini.native",
            "com.opera.gx",
            "com.vivaldi.browser",
            "com.microsoft.emmx",
            "org.torproject.torbrowser",
            "org.torproject.torbrowser_alpha",
            "com.sec.android.app.sbrowser",
            "org.cromite.cromite",
            "app.vanadium.browser",
            "com.kiwibrowser.browser",
            "company.thebrowser.arc",
            // Private photo galleries (never Camera apps or photo editors)
            "com.google.android.apps.photos",
            "com.google.android.apps.photosgo",
            "com.sec.android.gallery3d",
            "com.oneplus.gallery",
            "com.coloros.gallery3d",
            "com.miui.gallery",
            "com.motorola.motgallery2",
            "com.simplemobiletools.gallery.pro",
            "org.fossify.gallery",
            "deckers.thibault.aves",
            "io.ente.photos",
            "app.alextran.immich",
            "com.diune.pictures",
            "com.amazon.clouddrive.photos",
            // Personal notes & private journals
            "com.google.android.keep",
            "com.samsung.android.app.notes",
            "com.standardnotes",
            "com.streetwriters.notesnook",
            "com.dayoneapp.dayone",
            "com.journey.app",
            "net.cozic.joplin",
            "com.automattic.simplenote",
            "md.obsidian",
            "com.socialnmobile.dictapps.notepad.color.note",
            "me.proton.android.drive",
            // File managers & encrypted vaults
            "com.google.android.apps.nbu.files",
            "com.android.documentsui",
            "com.google.android.documentsui",
            "com.sec.android.app.myfiles",
            "pl.solidexplorer2",
            "com.mixplorer",
            "com.mixplorer.silver",
            "me.zhanghai.android.files",
            "org.fossify.filemanager",
            "org.cryptomator",
            // Medical & pharmacy portals (never fitness/running trackers)
            "epic.mychart.android",
            "com.ecw.healow",
            "com.onemedical.android",
            "com.teladoc.members",
            "com.zocdoc.android",
            "org.iggymedia.periodtracker",
            "com.clue.android",
            "com.cvs.launchers.cvs",
            "com.usablenet.mobile.walgreen",
            "com.goodrx",
            "org.kp.m",
            "com.mobile.uhc",
            "com.aetna.aetnahealth",
            "com.cigna.mobile.mycigna",
            "com.questdiagnostics.myquest",
            "com.labcorp.patient",
            // Privacy VPNs
            "ch.protonvpn.android",
            "net.mullvad.mullvadvpn",
            "com.nordvpn.android",
            "com.expressvpn.vpn",
            "com.surfshark.vpnclient.android",
            "net.ivpn.client",
            "com.tailscale.ipn",
            "com.wireguard.android"
        )
    }

    /** Verified package prefixes for multi-region banking/enterprise app families. */
    private val PACKAGE_PREFIXES: List<Pair<String, AppCategory>> = listOf(
        "com.americanexpress." to AppCategory.FINANCE,
        "com.chase." to AppCategory.FINANCE,
        "com.citi." to AppCategory.FINANCE,
        "com.usbank." to AppCategory.FINANCE,
        "com.wellsfargo." to AppCategory.FINANCE,
        "com.barclays." to AppCategory.FINANCE,
        "com.hsbc." to AppCategory.FINANCE,
        "com.santander." to AppCategory.FINANCE,
        "com.scotiabank." to AppCategory.FINANCE,
        "com.intuit." to AppCategory.FINANCE,
        "com.fidelity." to AppCategory.FINANCE,
        "com.schwab." to AppCategory.FINANCE,
        "com.starfinanz." to AppCategory.FINANCE,
        "com.binance." to AppCategory.FINANCE,
        "com.kraken." to AppCategory.FINANCE,
        "com.coinbase." to AppCategory.FINANCE,
        "com.microsoft.office." to AppCategory.WORK,
        "com.atlassian." to AppCategory.WORK,
        "com.salesforce." to AppCategory.WORK
    )

    /**
     * Everyday tools, utilities, carriers, fitness trackers, shopping, and system apps that
     * auto-sort must NEVER lock, regardless of Play category or incidental words.
     */
    private val EXCLUDED_PACKAGES: Set<String> = setOf(
        "com.google.android.calculator",
        "com.sec.android.app.popupcalculator",
        "com.android.calculator2",
        "com.google.android.deskclock",
        "com.sec.android.app.clockpackage",
        "com.google.android.googlecamera",
        "com.sec.android.app.camera",
        "com.google.android.calendar",
        "com.samsung.android.calendar",
        "com.google.android.apps.recorder",
        "com.google.android.apps.translate",
        "com.google.android.apps.weather",
        "com.google.android.apps.bard",
        "com.google.android.apps.chromecast.app",
        "com.google.android.apps.wellbeing",
        "com.google.android.apps.tips",
        "com.google.android.contacts",
        "com.google.android.dialer",
        "com.google.android.googlequicksearchbox",
        "com.google.android.inputmethod.latin",
        "com.android.vending",
        "com.android.settings",
        "com.strava",
        "com.garmin.android.apps.connectmobile",
        "com.fitbit.fitbitmobile",
        "com.myfitnesspal.android",
        "com.sec.android.app.shealth",
        "com.google.android.apps.fitness",
        "com.footlocker.approved",
        "com.mintmobile.app",
        "com.walmart.sparkdriver"
    )

    /** Whole words indicating everyday tools/utilities/editors/fitness/shopping that must not be auto-locked. */
    private val NON_SENSITIVE_WORDS: Set<String> = setOf(
        "calculator", "popupcalculator", "calc",
        "clock", "deskclock", "alarm", "stopwatch", "timer",
        "camera", "googlecamera", "opencamera",
        "weather", "forecast",
        "calendar",
        "flashlight", "torch", "compass", "magnifier", "ruler", "level",
        "qrcode", "barcode", "camscanner",
        "launcher", "launcher3", "keyboard", "gboard", "swiftkey",
        "wallpaper", "wallpapers", "ringtone", "ringtones", "iconpack", "widgets",
        "editor", "collage", "stickers", "sticker", "meme", "memes", "photoshop", "lightroom", "snapseed", "canva", "picsart",
        "recorder", "translate", "translator", "dictionary", "thesaurus",
        "strava", "garmin", "fitbit", "myfitnesspal", "peloton", "workout", "pedometer", "fitness",
        "footlocker", "mintmobile", "sparkdriver", "doordash", "instacart", "ubereats",
        "speedtest", "benchmark", "remote", "printer", "chromecast", "radio", "podcast", "podcasts",
        "duolingo", "wellbeing"
    )

    /** Android Play categories that never represent private/financial/work vaults. */
    private val NON_SENSITIVE_PLAY_CATEGORIES: Set<Int> = setOf(
        ApplicationInfo.CATEGORY_GAME,
        ApplicationInfo.CATEGORY_AUDIO,
        ApplicationInfo.CATEGORY_VIDEO,
        ApplicationInfo.CATEGORY_NEWS,
        ApplicationInfo.CATEGORY_MAPS,
        ApplicationInfo.CATEGORY_ACCESSIBILITY
    )

    private val FINANCE = listOf(
        "bank", "banking", "mbanking", "ebanking", "mobilebanking", "creditunion", "fcu",
        "crypto", "bitcoin", "ethereum", "blockchain", "wallet", "pay", "cash", "cashapp",
        "venmo", "paypal", "paytm", "paypay", "phonepe", "gpay", "googlepay", "samsungpay",
        "zelle", "chime", "wise", "transferwise", "revolut", "monzo", "starling", "nubank",
        "mercadopago", "gcash", "remitly", "westernunion", "moneygram",
        "robinhood", "coinbase", "binance", "kraken", "kucoin", "bybit", "okx", "bitstamp", "uphold",
        "metamask", "trustwallet", "exodus", "trezor", "electrum", "bluewallet", "solflare", "uniswap", "keplr", "tonkeeper", "bitpay",
        "fidelity", "vanguard", "schwab", "etrade", "webull", "moomoo", "acorns", "stash",
        "wealthfront", "betterment", "interactivebrokers", "ibkr", "thinkorswim", "tastytrade",
        "trading212", "degiro", "etoro", "wealthsimple", "questrade", "zerodha", "groww",
        "merrill", "morganstanley", "jpmorgan", "edwardjones", "computershare",
        "ynab", "monarchmoney", "rocketmoney", "truebill", "splitwise", "nerdwallet", "creditkarma",
        "experian", "equifax", "transunion", "myfico", "credit",
        "amex", "americanexpress", "chase", "wellsfargo", "bofa", "citibank", "citimobile", "citi",
        "capitalone", "discoverfinancial", "barclays", "hsbc", "santander", "allybank", "ally",
        "sofi", "pnc", "usaa", "truist", "navyfederal", "synchrony", "bmo", "tdbank", "td",
        "rbc", "scotiabank", "cibc", "commbank", "westpac", "sparkasse", "deutschebank", "commerzbank", "bbva", "n26", "bunq",
        "affirm", "klarna", "afterpay", "stripe", "expensify",
        "turbotax", "hrblock", "taxact", "intuit", "quickbooks", "xero", "freshbooks", "quicken", "simplifi",
        "irs", "tax", "taxes", "finance", "financial", "invest", "investing", "brokerage", "trading", "stocks", "money", "mortgage", "budget"
    )

    private val AUTH = listOf(
        "authenticator", "authy", "2fas", "totp", "aegis", "freeotp",
        "bitwarden", "1password", "dashlane", "lastpass", "keepass", "enpass",
        "nordpass", "protonpass", "roboform", "samsungpass",
        "yubico", "okta", "duo", "pingid", "passwordmanager", "credentialmanager", "passkey"
    )

    private val SOCIAL = listOf(
        "whatsapp", "telegram", "securesms", "messenger", "instagram", "facebook",
        "twitter", "snapchat", "tiktok", "musically", "discord", "reddit",
        "pinterest", "tumblr", "linkedin", "mastodon", "bluesky", "wechat", "line", "viber",
        "kakaotalk", "threema", "groupme", "nextdoor", "bereal",
        "tinder", "bumble", "grindr", "badoo", "okcupid", "feeld",
        "messages", "messaging"
    )

    private val WORK = listOf(
        "slack", "webex", "outlook", "onedrive", "dropbox", "sharepoint",
        "notion", "evernote", "onenote", "trello", "asana", "jira", "confluence",
        "clickup", "basecamp", "github", "gitlab", "bitbucket",
        "salesforce", "hubspot", "zendesk", "workday", "adp", "rippling", "bamboohr",
        "docusign", "powerpoint"
    )

    private val PRIVACY = listOf(
        "gallery", "filemanager", "solidexplorer", "mixplorer", "cryptomator",
        "diary", "journal", "dayone", "notesnook", "standardnotes", "obsidian",
        "mychart", "healow", "teladoc", "zocdoc", "patient", "pharmacy", "walgreens", "cvs", "flo", "clue",
        "gmail", "protonmail", "fastmail", "tutanota", "thunderbird", "fairemail", "bluemail", "webmail", "email",
        "chrome", "firefox", "duckduckgo", "vivaldi", "torbrowser", "cromite", "vanadium",
        "protonvpn", "nordvpn", "expressvpn", "mullvad", "surfshark", "tailscale", "wireguard"
    )

    /**
     * Keywords that only match as whole words in the package name or label so short or common
     * tokens never fire inside unrelated words ("pay" in "display", "citi" in "citizen", "td" in
     * "std", "line" in "lineageos", "duo" in "duolingo", "chrome" in "chromecast").
     */
    private val WHOLE_WORDS = setOf(
        "pay", "cash", "wise", "ynab", "amex", "chase", "citi", "hsbc", "ally", "sofi",
        "irs", "pnc", "usaa", "bmo", "td", "bofa", "rbc", "cibc", "fcu", "n26", "bunq", "bbva",
        "okx", "ibkr", "gpay", "xero", "tax", "taxes", "credit", "money", "stocks", "budget",
        "2fas", "totp", "okta", "duo", "aegis", "passkey",
        "line", "messages", "messaging",
        "adp", "slack", "jira", "asana", "trello",
        "gallery", "diary", "journal", "patient", "pharmacy", "flo", "clue", "cvs", "email", "chrome"
    )

    private val LABEL_SEPARATORS = Regex("[^\\p{L}\\p{N}]+")

    /** Regional credit-union package suffixes (e.g. `*fcu`, `*commcu` such as `com.northeastcommcu.mobile`). */
    private fun isCreditUnionToken(word: String): Boolean =
        (word.length >= 4 && word.endsWith("fcu")) || (word.length >= 7 && word.endsWith("commcu"))

    fun categorize(packageName: String, label: String, playCategory: Int = ApplicationInfo.CATEGORY_UNDEFINED): AppCategory {
        val pkgLower = packageName.lowercase(Locale.ROOT)
        val isGoogleOrAndroid = pkgLower.startsWith("com.android.") || pkgLower.startsWith("com.google.android.")

        // 1. High-confidence exact package IDs and verified prefixes win unconditionally.
        EXACT_PACKAGES[pkgLower]?.let { return it }
        for ((prefix, category) in PACKAGE_PREFIXES) {
            if (pkgLower.startsWith(prefix)) return category
        }

        // 2. Explicit utility/system exclusions and non-sensitive Play categories never auto-lock.
        if (pkgLower in EXCLUDED_PACKAGES || playCategory in NON_SENSITIVE_PLAY_CATEGORIES) {
            return if (isGoogleOrAndroid) AppCategory.SYSTEM else AppCategory.GENERAL
        }

        val words = HashSet<String>()
        for (part in pkgLower.split('.', '_', '-')) if (part.isNotEmpty()) words.add(part)
        for (part in label.lowercase(Locale.ROOT).split(LABEL_SEPARATORS)) if (part.isNotEmpty()) words.add(part)

        if (words.any { it in NON_SENSITIVE_WORDS }) {
            return if (isGoogleOrAndroid) AppCategory.SYSTEM else AppCategory.GENERAL
        }

        fun matches(keys: List<String>) = keys.any { key ->
            if (key in WHOLE_WORDS) key in words else words.any { it.contains(key) }
        }

        return when {
            matches(FINANCE) || words.any(::isCreditUnionToken) -> AppCategory.FINANCE
            matches(AUTH) -> AppCategory.AUTH
            matches(SOCIAL) -> AppCategory.SOCIAL
            matches(WORK) -> AppCategory.WORK
            matches(PRIVACY) -> AppCategory.PRIVACY
            // System packages not explicitly matched above stay unlocked (never swept by broad categories).
            isGoogleOrAndroid -> AppCategory.SYSTEM
            // Only CATEGORY_SOCIAL is specific enough to use as a fallback; CATEGORY_PRODUCTIVITY
            // and CATEGORY_IMAGE cover calculators, utilities, banking apps, editors, and wallpapers.
            playCategory == ApplicationInfo.CATEGORY_SOCIAL -> AppCategory.SOCIAL
            else -> AppCategory.GENERAL
        }
    }

    /** The built-in profile auto-sort puts this kind of app in, if any. */
    fun presetProfileFor(category: AppCategory): String? = when (category) {
        AppCategory.FINANCE -> SecurityProfile.PRESET_FINANCE
        AppCategory.SOCIAL -> SecurityProfile.PRESET_SOCIAL
        AppCategory.WORK -> SecurityProfile.PRESET_WORK
        // Password managers, 2FA authenticators, personal email, browsers, galleries, notes, and medical apps belong in Personal.
        AppCategory.AUTH, AppCategory.PRIVACY -> SecurityProfile.PRESET_PERSONAL
        AppCategory.SYSTEM, AppCategory.GENERAL -> null
    }
}
