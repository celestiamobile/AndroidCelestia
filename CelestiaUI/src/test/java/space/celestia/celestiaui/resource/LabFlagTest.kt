package space.celestia.celestiaui.resource

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import space.celestia.celestiaui.resource.model.LabFlag

class LabFlagTest {
    @Test
    fun explicitOverridesWinInEitherDirection() {
        assertTrue(LabFlag.MeshLod.resolve("1", false))
        assertFalse(LabFlag.ReverseZ.resolve("-1", true))
    }

    @Test
    fun defaultResetAndUnknownSelectionsFollowRollout() {
        for (selection in listOf("0", null, "invalid"))
            for (rollout in listOf(false, true))
                assertEquals(rollout, LabFlag.SystemFonts.resolve(selection, rollout))
    }
}
