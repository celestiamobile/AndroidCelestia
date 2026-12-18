package space.celestia.celestiaui.di

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class PlatformTest {
    @Test
    fun playDistributionQueriesCountryForEachRequest() = runBlocking {
        var country: String? = "US"
        var queries = 0
        val platform = Platform("android", "play") {
            queries++
            country
        }

        assertEquals("play.US", platform.distribution())
        country = "GB"
        assertEquals("play.GB", platform.distribution())
        country = null
        assertEquals("play", platform.distribution())
        assertEquals(3, queries)
        assertEquals("play", platform.flavor)
    }

    @Test
    fun otherDistributionsDoNotQueryBilling() = runBlocking {
        for (flavor in listOf("sideload", "unofficial", null)) {
            val platform = Platform("android", flavor) { error("Billing must not be queried") }
            assertEquals(flavor, platform.distribution())
        }
    }

    @Test
    fun unavailableOrMalformedCountriesUseBaseDistribution() = runBlocking {
        for (country in listOf(null, "", "us", "USA", "U1")) {
            assertEquals("play", Platform("android", "play") { country }.distribution())
        }
    }
}
