package com.androidguardian

import com.androidguardian.service.AdultBlockReason
import com.androidguardian.service.AdultDomainIndex
import com.androidguardian.service.AdultSiteBlocker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.IDN
import java.nio.ByteBuffer

class AdultSiteBlockerTest {

    // Gradle runs unit tests from the module directory, so this is the index that ships in the APK.
    private val shipped: AdultDomainIndex by lazy {
        AdultDomainIndex.parse(ByteBuffer.wrap(File("src/main/assets/adult_domains.bin").readBytes()))
    }

    private fun evaluate(host: String) = AdultSiteBlocker.evaluateHost(host, shipped)

    @Test
    fun shippedIndexIsLargeAndSorted() {
        assertTrue("only ${shipped.size} domains", shipped.size > 400_000)
        assertTrue(shipped.builtAtEpochSec > 1_700_000_000L)
    }

    @Test
    fun listedDomainsAndTheirSubdomainsAreBlocked() {
        // Names chosen because no TLD or name rule matches them: only the index can block these.
        for (host in listOf("erome.com", "missav.ws", "simpcity.cr", "jable.tv", "thisvid.com", "motherless.com")) {
            assertEquals(host, AdultBlockReason.BLOCKLIST, evaluate(host))
            assertEquals(host, AdultBlockReason.BLOCKLIST, evaluate("WWW.$host."))
            assertEquals(host, AdultBlockReason.BLOCKLIST, evaluate("m.cdn.$host"))
            assertNull("$host must need the index", AdultSiteBlocker.evaluateHost(host, null))
        }
        assertNull(evaluate("noterome.com"))
    }

    @Test
    fun unlistedSitesAreCaughtByNameAndTld() {
        assertEquals(AdultBlockReason.ADULT_TLD, AdultSiteBlocker.evaluateHost("anything-new.xxx", null))
        assertEquals(AdultBlockReason.ADULT_TLD, AdultSiteBlocker.evaluateHost("brand.porn", null))
        for (host in listOf(
            "brandnewporn2027.example",
            "xvideos-k9.com",
            "free-sex.example",
            "sex100.co",
            "porn.someblog.example",
            "videosxnxx.cam",
            "порно-видео.example",
            IDN.toASCII("порно-видео.example")
        )) {
            assertEquals(host, AdultBlockReason.ADULT_NAME, AdultSiteBlocker.evaluateHost(host, null))
        }
    }

    @Test
    fun ordinarySitesStayReachable() {
        for (host in listOf(
            "google.com", "youtube.com", "instagram.com", "wikipedia.org", "github.com", "amazon.com",
            "whatsapp.com", "netflix.com", "ipv4-c001.1.oca.nflxvideo.net", "jeuxvideo.com", "xxxlutz.de",
            "mixxx.org", "milforddailynews.com", "emilfrey.ch", "essex.ac.uk", "sussex.ac.uk",
            "middlesex.edu", "wessexcameraclub.co.uk", "sexeducation.example", "analytics.google.com",
            "titsworth.example", "java.com", "pussycatdolls.com", "b-cdn.net", "blogspot.com"
        )) {
            assertNull("$host should not be blocked", evaluate(host))
        }
    }

    @Test
    fun nonPornographicMatureSitesStayReachable() {
        for (host in listOf(
            "grindr.com", "meetic.fr", "lovehoney.co.uk", "kaotic.com", "effedupmovies.com", "wnycstudios.org",
            "dalailama.com", "xiachufang.com", "imdb.com", "liveleak.com", "bbc.co.uk", "ford-escort.example",
            "same-sex-marriage.example", "sex-education.example", "sex-trafficking-help.example",
            "pornaddiction-help.example", "quitporn.example", "sexy-dresses.example", "something.sexy"
        )) {
            assertNull("$host should not be blocked", evaluate(host))
        }
        for (host in listOf("nonstopporn.example", "pornoporn.example", "free-sex.example")) {
            assertEquals(host, AdultBlockReason.ADULT_NAME, AdultSiteBlocker.evaluateHost(host, null))
        }
    }
    @Test
    fun excludedAndRecoverySitesStayReachable() {
        for (host in listOf(
            "tinder.com", "scarleteen.com", "unex.es", "webtoons.com", "plannedparenthood.org",
            "yourbrainonporn.com", "www.yourbrainonporn.com", "pornhelp.org", "nofap.com", "fightthenewdrug.org"
        )) {
            assertNull("$host should not be blocked", evaluate(host))
        }
        // Lookalikes of an allowed recovery site are not allowed.
        assertEquals(AdultBlockReason.ADULT_NAME, AdultSiteBlocker.evaluateHost("notyourbrainonporn.com", null))
    }

    @Test
    fun nonHostInputIsIgnoredAndCorruptIndexIsRejected() {
        for (text in listOf("", "  ", "porn", "localhost")) assertNull(evaluate(text))
        assertThrows(IllegalArgumentException::class.java) { AdultDomainIndex.parse(ByteBuffer.allocate(8)) }
        assertThrows(IllegalArgumentException::class.java) { AdultDomainIndex.parse(ByteBuffer.allocate(64)) }
    }
}
