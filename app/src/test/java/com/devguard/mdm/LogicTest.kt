// DeviceGuard MDM — Author: Sakthivel J
package com.devguard.mdm

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** Unit tests for pure logic (A-04). Run: gradlew testDebugUnitTest */
class LogicTest {

    // ---------- PcLink ----------

    @Test fun linkAcceptsOnlyThePairedToken() {
        val a = PcLink.sha256("token-a".toByteArray())
        val entries = setOf("$a|Home PC", "${PcLink.sha256("token-b".toByteArray())}|Work PC")
        assertEquals(64, a.length)
        assertEquals("$a|Home PC", PcLink.match(entries, a))
        assertNull(PcLink.match(entries, PcLink.sha256("token-c".toByteArray())))
        assertNull(PcLink.match(entries, PcLink.sha256(ByteArray(0)))) // no token sent
        assertNull(PcLink.match(emptySet(), a))
    }

    // ---------- ScreenTime.isActive ----------

    /** A Calendar on a given weekday (Calendar.MONDAY …) at hh:mm. */
    private fun at(weekday: Int, hh: Int, mm: Int): Calendar = Calendar.getInstance().apply {
        set(2026, Calendar.NOVEMBER, 23, hh, mm, 0) // 23 Nov 2026 is a Monday
        add(Calendar.DAY_OF_YEAR, (weekday - Calendar.MONDAY + 7) % 7)
    }

    private fun schedule(days: Int, start: Int, end: Int, enabled: Boolean = true) =
        ScreenTime.Schedule("id", "Test", days, start, end, emptySet(), enabled)

    private val MON = 1
    private val TUE = 2
    private val ALL = 127

    @Test fun dayScheduleIsActiveInsideItsWindow() {
        val s = schedule(MON, 9 * 60, 17 * 60)
        assertTrue(ScreenTime.isActive(s, at(Calendar.MONDAY, 9, 0)))
        assertTrue(ScreenTime.isActive(s, at(Calendar.MONDAY, 16, 59)))
        assertFalse(ScreenTime.isActive(s, at(Calendar.MONDAY, 17, 0))) // end is exclusive
        assertFalse(ScreenTime.isActive(s, at(Calendar.MONDAY, 8, 59)))
        assertFalse(ScreenTime.isActive(s, at(Calendar.TUESDAY, 10, 0))) // other day
    }

    @Test fun overnightScheduleBelongsToTheDayItStarts() {
        val s = schedule(MON, 22 * 60, 6 * 60) // Monday 22:00 → Tuesday 06:00
        assertTrue(ScreenTime.isActive(s, at(Calendar.MONDAY, 23, 0)))
        assertTrue(ScreenTime.isActive(s, at(Calendar.TUESDAY, 5, 59)))
        assertFalse(ScreenTime.isActive(s, at(Calendar.TUESDAY, 6, 0)))
        assertFalse(ScreenTime.isActive(s, at(Calendar.TUESDAY, 23, 0))) // Tuesday isn't selected
        assertFalse(ScreenTime.isActive(s, at(Calendar.MONDAY, 5, 0)))   // Sunday night isn't selected
    }

    @Test fun sundayIsBitSix() {
        val s = schedule(1 shl 6, 0, 60)
        assertTrue(ScreenTime.isActive(s, at(Calendar.SUNDAY, 0, 30)))
        assertFalse(ScreenTime.isActive(s, at(Calendar.SATURDAY, 0, 30)))
    }

    @Test fun disabledEmptyOrZeroLengthSchedulesNeverApply() {
        assertFalse(ScreenTime.isActive(schedule(ALL, 0, 23 * 60, enabled = false), at(Calendar.MONDAY, 12, 0)))
        assertFalse(ScreenTime.isActive(schedule(0, 0, 23 * 60), at(Calendar.MONDAY, 12, 0)))
        assertFalse(ScreenTime.isActive(schedule(ALL, 600, 600), at(Calendar.MONDAY, 10, 0)))
        assertTrue(ScreenTime.isActive(schedule(MON or TUE, 0, 23 * 60), at(Calendar.TUESDAY, 12, 0)))
    }

    // ---------- Totp (RFC 6238 test vectors, SHA-1, last 6 of the 8 digits) ----------

    private val rfcSecret = "GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ" // base32 of "12345678901234567890"

    @Test fun totpMatchesRfcVectors() {
        assertEquals(1L, Totp.matchStep(rfcSecret, "287082", 59_000L))                        // 94287082
        assertEquals(1111111109L / 30, Totp.matchStep(rfcSecret, "081804", 1111111109_000L))  // 07081804
        assertEquals(1234567890L / 30, Totp.matchStep(rfcSecret, "005924", 1234567890_000L))  // 89005924
    }

    @Test fun totpAcceptsOneStepOfClockDriftOnly() {
        val t = 1111111109_000L
        assertNotNull(Totp.matchStep(rfcSecret, "081804", t + 30_000L)) // phone 30 s ahead
        assertNotNull(Totp.matchStep(rfcSecret, "081804", t - 30_000L)) // phone 30 s behind
        assertNull(Totp.matchStep(rfcSecret, "081804", t + 90_000L))    // 3 steps away
    }

    @Test fun totpRejectsMalformedCodes() {
        assertNull(Totp.matchStep(rfcSecret, "28708", 59_000L))
        assertNull(Totp.matchStep(rfcSecret, "abcdef", 59_000L))
        assertEquals(1L, Totp.matchStep(rfcSecret, "287 082", 59_000L)) // spaces are ignored
    }

    @Test fun newTotpSecretIsBase32() {
        val s = Totp.newSecret()
        assertEquals(32, s.length) // 20 random bytes
        assertTrue(s.all { it in "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567" })
    }

    // ---------- SocialBlock (package input from the PC, block list) ----------

    @Test fun socialParsesPackageNamesAndPlayLinks() {
        assertEquals("com.example.app", SocialBlock.parse("com.example.app"))
        assertEquals("com.example.app", SocialBlock.parse("  com.example.app  "))
        assertEquals("com.zhiliaoapp.musically", SocialBlock.parse("https://play.google.com/store/apps/details?id=com.zhiliaoapp.musically&hl=en"))
        assertEquals("com.whatsapp", SocialBlock.parse("https://play.google.com/store/apps/details?hl=en&id=com.whatsapp"))
    }

    @Test fun socialRejectsNonPackages() {
        assertNull(SocialBlock.parse("whatsapp"))
        assertNull(SocialBlock.parse("https://example.com/page"))
        assertNull(SocialBlock.parse("1com.bad.start"))
        assertNull(SocialBlock.parse(""))
    }

    @Test fun whatsAppAndSnapchatAreNeverOnTheBuiltInList() {
        assertFalse(SocialBlock.WHATSAPP in SocialBlock.APPS)
        assertFalse(SocialBlock.SNAPCHAT in SocialBlock.APPS)
        assertTrue("com.instagram.android" in SocialBlock.APPS)
    }

    @Test fun blockedSetHonoursPcAllowAndExtraBlocks() {
        val builtIn = setOf("com.instagram.android", "org.telegram.messenger")
        val self = "com.devguard.mdm"
        // Default: the built-in list.
        assertEquals(builtIn, SocialBlock.blockedSet(builtIn, emptySet(), emptySet(), self))
        // Allowed from the PC: unblocked.
        assertEquals(setOf("com.instagram.android"), SocialBlock.blockedSet(builtIn, emptySet(), setOf("org.telegram.messenger"), self))
        // Blocked from the PC (an app not on the list, e.g. Snapchat): added.
        assertTrue(SocialBlock.SNAPCHAT in SocialBlock.blockedSet(builtIn, setOf(SocialBlock.SNAPCHAT), emptySet(), self))
        // DeviceGuard never blocks itself.
        assertFalse(self in SocialBlock.blockedSet(builtIn, setOf(self), emptySet(), self))
    }

    // ---------- ScreenTime: PC-locked daily limits ----------

    @Test fun theAppCanOnlyAddOrTightenALimit() {
        assertTrue(ScreenTime.appMayChange(null, 30))   // add
        assertTrue(ScreenTime.appMayChange(60, 30))     // stricter
        assertTrue(ScreenTime.appMayChange(30, 30))     // same
        assertFalse(ScreenTime.appMayChange(30, 60))    // raise: PC only
        assertFalse(ScreenTime.appMayChange(30, null))  // remove: PC only
        assertTrue(ScreenTime.appMayChange(null, null)) // nothing to remove
    }

    @Test fun extraTimeIsAddedToTodaysLimit() {
        val min = 60_000L
        assertEquals(75, ScreenTime.withExtra(45, 10 * min, 30))      // before the limit: 45 + 30
        assertEquals(87, ScreenTime.withExtra(45, 57 * min, 30))      // already past it: 30 more from now
        assertEquals(88, ScreenTime.withExtra(45, 57 * min + 1, 30))  // a started minute isn't taken away
        assertEquals(90, ScreenTime.withExtra(75, 50 * min, 15))      // twice: it adds up
    }

    // ---------- AppBlock: finding Tor ----------
    @Test fun torAppsAreRecognised() {
        listOf("org.torproject.torbrowser", "org.torproject.torbrowser_alpha", "org.torproject.android", "org.torproject.vpn")
            .forEach { assertTrue(it, AppBlock.isTorPackage(it)) }
        listOf("com.utorrent.client", "org.torprojectx.app", "com.android.chrome").forEach { assertFalse(it, AppBlock.isTorPackage(it)) }
        listOf("lib/arm64-v8a/libTor.so", "lib/arm64-v8a/libtor.so", "lib/x86_64/libarti_mobile.so", "lib/arm64-v8a/libonionmasq_mobile.so")
            .forEach { assertTrue(it, AppBlock.isTorLibrary(it)) }
        listOf("lib/arm64-v8a/libtorrent.so", "lib/arm64-v8a/libtorch.so", "lib/arm64-v8a/libarticle.so", "assets/libtor.so.txt")
            .forEach { assertFalse(it, AppBlock.isTorLibrary(it)) }
    }

    // ---------- PrivateDns.phoneMayChoose ----------
    @Test fun phoneSwitchesOnlyBetweenFamilyFilters() {
        assertEquals(setOf("family.adguard-dns.com", "family.cloudflare-dns.com"), PrivateDns.PHONE_CHOICES.map { it.host }.toSet())
        PrivateDns.PHONE_CHOICES.forEach {
            assertTrue(PrivateDns.phoneMayChoose(it.host))
            assertTrue(SmartDns.bootstrap(it.host!!).isNotEmpty()) // testable while the current filter blocks its name
        }
        assertFalse(PrivateDns.phoneMayChoose(null))              // off: PC only
        assertFalse(PrivateDns.phoneMayChoose("dns.example.com")) // custom: PC only
        assertFalse(PrivateDns.phoneMayChoose("security.cloudflare-dns.com")) // no adult filter: PC only
    }

    // ---------- PrivateDns.normalizeHost ----------

    @Test fun normalizeHostKeepsOnlyTheHostName() {
        assertEquals("family.adguard-dns.com", PrivateDns.normalizeHost("  Family.AdGuard-DNS.com  "))
        assertEquals("dns.example.com", PrivateDns.normalizeHost("tls://dns.example.com:853"))
        assertEquals("dns.example.com", PrivateDns.normalizeHost("https://dns.example.com/dns-query"))
        assertEquals("one.one.one.one", PrivateDns.normalizeHost("one.one.one.one."))
    }

    @Test fun normalizeHostRejectsNonHosts() {
        assertNull(PrivateDns.normalizeHost("localhost"))
        assertNull(PrivateDns.normalizeHost("not a host"))
        assertNull(PrivateDns.normalizeHost(""))
    }

    // ---------- Prefs.pinProblem ----------

    @Test fun pinRules() {
        assertNull(Prefs.pinProblem("482915", "482915"))
        assertNotNull(Prefs.pinProblem("4829", "4829"))           // too short
        assertNotNull(Prefs.pinProblem("4829153748291", "4829153748291")) // 13 digits
        assertNotNull(Prefs.pinProblem("48291a", "48291a"))       // not digits
        assertNotNull(Prefs.pinProblem("777777", "777777"))       // all the same
        assertNotNull(Prefs.pinProblem("123456", "123456"))       // in a row
        assertNotNull(Prefs.pinProblem("876543", "876543"))       // in a row, down
        assertNotNull(Prefs.pinProblem("482915", "482916"))       // don't match
    }

    // ---------- SiteLock.Screens ----------
    @Test fun siteLockSeesOnlyOpenWellbeingScreens() {
        val w = SiteLock.WELLBEING
        val s = SiteLock.Screens()
        s.add(1, "com.android.chrome", "Tab"); assertFalse(s.visible)
        s.add(1, w, "Gateway"); assertTrue(s.visible)
        s.add(2, w, "Gateway"); s.add(1, w, "Details"); s.add(23, w, "Gateway"); assertTrue(s.visible) // late stop of the old screen
        s.add(2, w, "Details"); assertFalse(s.visible)
        s.add(1, w, "Details"); s.add(2, w, "Details"); assertFalse(s.visible) // same events read again
    }
}
