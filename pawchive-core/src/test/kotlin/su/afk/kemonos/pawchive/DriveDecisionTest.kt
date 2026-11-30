package su.afk.kemonos.pawchive

import org.junit.Assert.assertEquals
import org.junit.Test
import su.afk.kemonos.pawchive.download.PawFileKind
import su.afk.kemonos.pawchive.drive.DriveAccountMode
import su.afk.kemonos.pawchive.drive.DriveAccountSettings
import su.afk.kemonos.pawchive.drive.DriveCreatorRule
import su.afk.kemonos.pawchive.drive.DriveDecision
import su.afk.kemonos.pawchive.drive.creatorKey
import su.afk.kemonos.pawchive.drive.decide

/** Which Google account a link that needs a sign-in is fetched with. */
class DriveDecisionTest {

    private val a = "first@example.com"
    private val b = "second@example.com"
    private val key = creatorKey("patreon", "123")

    @Test
    fun `asks by default, also when there is no account yet`() {
        assertEquals(DriveDecision.Ask, decide(DriveAccountSettings(), key))
        assertEquals(DriveDecision.Ask, decide(DriveAccountSettings(accounts = listOf(a)), key))
    }

    @Test
    fun `a remembered account for the creator is used without asking`() {
        val settings = DriveAccountSettings(
            accounts = listOf(a, b),
            defaultAccount = a,
            rules = mapOf(key to DriveCreatorRule(b, "Creator")),
        )

        assertEquals(DriveDecision.Use(listOf(b), remember = false), decide(settings, key))
        /** Another creator still gets the question. */
        assertEquals(DriveDecision.Ask, decide(settings, creatorKey("patreon", "999")))
    }

    @Test
    fun `a creator marked not to download is skipped, whatever the mode`() {
        val rules = mapOf(key to DriveCreatorRule(null, "Creator"))

        assertEquals(DriveDecision.Skip, decide(DriveAccountSettings(accounts = listOf(a), rules = rules), key))
        assertEquals(DriveDecision.Skip, decide(DriveAccountSettings(accounts = listOf(a), mode = DriveAccountMode.AUTO, rules = rules), key))
    }

    @Test
    fun `without asking, the default account goes first and the others follow, and the one that opens is remembered`() {
        val settings = DriveAccountSettings(accounts = listOf(a, b), defaultAccount = b, mode = DriveAccountMode.AUTO)

        assertEquals(DriveDecision.Use(listOf(b, a), remember = true), decide(settings, key))
        assertEquals(DriveDecision.Ask, decide(DriveAccountSettings(mode = DriveAccountMode.AUTO), key))
    }

    @Test
    fun `never using an account skips the link`() {
        assertEquals(DriveDecision.Skip, decide(DriveAccountSettings(accounts = listOf(a), mode = DriveAccountMode.NEVER), key))
    }

    @Test
    fun `a rule for an account that was removed is no longer an answer`() {
        val settings = DriveAccountSettings(accounts = listOf(a), rules = mapOf(key to DriveCreatorRule(b, "Creator")))

        assertEquals(DriveDecision.Ask, decide(settings, key))
    }

    @Test
    fun `google drive is offered only where it can be downloaded`() {
        assertEquals(false, PawFileKind.DRIVE in PawFileKind.choices(driveSupported = false))
        assertEquals(PawFileKind.entries, PawFileKind.choices(driveSupported = true))
        assertEquals(null, PawFileKind.classify("folder", "gdrive://file/abc"))
    }
}
