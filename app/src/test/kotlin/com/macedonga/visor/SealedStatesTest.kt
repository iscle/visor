package com.macedonga.visor

import com.macedonga.visor.data.media.AirshipSend
import com.macedonga.visor.domain.model.account.LinkOutcome
import com.macedonga.visor.domain.model.assistant.ModelsError
import com.macedonga.visor.domain.model.assistant.ModelsFailure
import com.macedonga.visor.domain.model.assistant.Refusal
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.WifiAnswer
import com.macedonga.visor.domain.model.settings.Topic
import com.macedonga.visor.domain.model.setup.BondFailed
import com.macedonga.visor.domain.model.setup.ProvisionFailure
import com.macedonga.visor.domain.model.setup.ProvisionStatus
import com.macedonga.visor.domain.model.setup.ProvisionStep
import com.macedonga.visor.presentation.navigation.TopicKey
import com.macedonga.visor.presentation.onboarding.BondState
import com.macedonga.visor.presentation.onboarding.LinkStep
import com.macedonga.visor.presentation.settings.RowState
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The states that took the place of flags and nullables: what each is made from, and what it says. */
class SealedStatesTest {
    private val target = GlassesTarget(GlassesLink.Bluetooth("AA:BB:CC:DD:EE:FF"), "S1")
    private val reached = listOf(ProvisionStep.TOKEN, ProvisionStep.CONNECT)

    @Test fun `the linking page's step, from the bond and the setup`() {
        val no = BondFailed.Why.NO_ANSWER
        // Before the setup runs, the page bonds, whether or not a bond is under way.
        assertEquals(LinkStep.Bonding, LinkStep.of(BondState.Idle, ProvisionStatus.Idle))
        assertEquals(LinkStep.Bonding, LinkStep.of(BondState.Waiting, ProvisionStatus.Idle))
        assertEquals(LinkStep.Bonding, LinkStep.of(BondState.Waiting, ProvisionStatus.Running(reached)))
        assertEquals(LinkStep.Owning(reached), LinkStep.of(BondState.Idle, ProvisionStatus.Running(reached)))
        // An owned pair wins over anything the bond says, a failed bond over a failed setup.
        assertEquals(LinkStep.Ready(target), LinkStep.of(BondState.Failed(no), ProvisionStatus.Done(target)))
        assertEquals(LinkStep.NotBonded(no), LinkStep.of(BondState.Failed(no), ProvisionStatus.Idle))
        assertEquals(LinkStep.NotBonded(no), LinkStep.of(BondState.Failed(no), ProvisionStatus.Failed(reached)))
        assertEquals(
            LinkStep.NotOwned(reached, ProvisionFailure.WrongOwner),
            LinkStep.of(BondState.Idle, ProvisionStatus.Failed(reached, ProvisionFailure.WrongOwner)),
        )
        assertEquals(LinkStep.NotOwned(reached, ProvisionFailure.Stopped), LinkStep.of(BondState.Waiting, ProvisionStatus.Failed(reached)))
        assertTrue(LinkStep.NotBonded(no).failed && LinkStep.NotOwned(reached, ProvisionFailure.Stopped).failed)
        assertFalse(LinkStep.Bonding.failed || LinkStep.Owning(reached).failed || LinkStep.Ready(target).failed)
    }

    @Test fun `svc47's status becomes an answer, the raw code kept on a refusal`() {
        assertEquals(WifiAnswer.Ok, WifiAnswer.of(0))
        assertEquals(WifiAnswer.WrongPassword, WifiAnswer.of(6))
        assertEquals(WifiAnswer.Refused(7), WifiAnswer.of(7))
        assertEquals(WifiAnswer.Refused(-1), WifiAnswer.of(-1))
        assertEquals(WifiAnswer.NoAnswer, WifiAnswer.of(null))
    }

    @Test fun `an airship send says why it did not go in the words the log has always had`() {
        assertEquals(null, AirshipSend.Sent.why)
        assertEquals("no answer to the offer", AirshipSend.NoAnswer.why)
        assertEquals("refused", AirshipSend.Refused.why)
        assertEquals("unexpected answer type 3", AirshipSend.Unexpected(3).why)
        assertEquals("dropped mid-transfer", AirshipSend.Dropped.why)
        assertEquals("no answer to the complete", AirshipSend.NoEnd.why)
    }

    @Test fun `a refused key is told from any other failure`() {
        assertEquals(ModelsFailure.KeyRefused(Refusal.KEY), ModelsError(refused = true, message = "no", why = Refusal.KEY).failure)
        assertEquals(ModelsFailure.KeyRefused(null), ModelsError(refused = true, message = "no").failure)
        // Gemini's 400 for a wrong key is no refusal by status: only its reason says so.
        assertEquals(ModelsFailure.Other(Refusal.KEY), ModelsError(refused = false, message = "bad", why = Refusal.KEY).failure)
        assertEquals("bad", ModelsError(refused = false, message = "bad").message)
    }

    @Test fun `an account row shows the outcome before it while it links again`() {
        assertEquals(null, RowState.Idle.outcome)
        assertEquals(null, RowState.Failed.outcome)
        assertEquals(LinkOutcome.REFUSED, RowState.Working(LinkOutcome.REFUSED).outcome)
        assertEquals(LinkOutcome.LINKED, RowState.Done(LinkOutcome.LINKED).outcome)
    }

    @Test fun `a topic's key is saved in the back stack as it always was`() {
        assertEquals("""{"name":"BAND"}""", Json.encodeToString(TopicKey.serializer(), TopicKey(Topic.BAND)))
        assertEquals(TopicKey(Topic.CAMERA), Json.decodeFromString(TopicKey.serializer(), """{"name":"CAMERA"}"""))
    }
}
