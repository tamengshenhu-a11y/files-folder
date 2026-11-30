package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import su.afk.kemonos.pawchive.account.LoginOutcome
import su.afk.kemonos.pawchive.account.interpretLoginResponse
import su.afk.kemonos.pawchive.account.sessionFromSetCookie
import su.afk.kemonos.pawchive.download.PawDownloadRequest
import su.afk.kemonos.pawchive.download.PawFileKind

class PawLoginTest {

    @Test
    fun successIsARedirectAwayFromTheFormWithASession() {
        val outcome = interpretLoginResponse(
            code = 302,
            location = "https://pawchive.pw/artists",
            session = "abc",
        )

        assertEquals(LoginOutcome.Success("abc"), outcome)
    }

    @Test
    fun redirectBackToTheFormIsARejection() {
        val outcome = interpretLoginResponse(
            code = 303,
            location = "https://pawchive.pw/account/login?error=1",
            session = "ignored",
        )

        assertEquals(LoginOutcome.Rejected, outcome)
    }

    @Test
    fun nonRedirectIsAFailure() {
        val outcome = interpretLoginResponse(code = 500, location = null, session = null)
        assertTrue(outcome is LoginOutcome.Failed)
    }

    @Test
    fun sessionCookieIsTheValueBeforeAttributes() {
        assertEquals(
            "sess",
            sessionFromSetCookie(listOf("other=1", "session=sess; Path=/; HttpOnly")),
        )
        assertNull(sessionFromSetCookie(listOf("theme=dark")))
    }

    @Test
    fun sameCreatorAndKindsShareAWorkName() {
        val first = PawDownloadRequest(
            service = "onlyfans",
            creatorId = "1",
            creatorName = "A",
            postId = null,
            kinds = setOf(PawFileKind.ZIP, PawFileKind.IMAGE),
        )
        val second = first.copy(kinds = setOf(PawFileKind.IMAGE, PawFileKind.ZIP))
        val onePost = first.copy(postId = "9", kinds = setOf(PawFileKind.VIDEO))

        assertEquals(first.uniqueName(), second.uniqueName())
        assertTrue(onePost.uniqueName().contains(":9:"))
        assertTrue(first.uniqueName().endsWith(":IMAGE-ZIP"))
    }
}
