package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import su.afk.kemonos.pawchive.posts.httpBackoffMs

class PawHttpTest {

    @Test
    fun tooManyRequestsWaitsForTheHeaderOrThirtySeconds() {
        assertEquals(15_000L, httpBackoffMs(429, "15"))
        assertEquals(30_000L, httpBackoffMs(503, null))
        assertEquals(120_000L, httpBackoffMs(429, "999"))
    }

    @Test
    fun ordinaryErrorsAreNotAPause() {
        assertNull(httpBackoffMs(404, "10"))
        assertNull(httpBackoffMs(200, null))
    }
}
