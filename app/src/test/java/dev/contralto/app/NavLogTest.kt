package dev.contralto.app

import dev.contralto.core.mode.Driving
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

class NavLogTest {
    @Test fun logsKindAndLengthsOnlyNeverPlacesOrAnswers() {
        val said = "新宿駅まであと12分、到着は14時05分です"
        val line = Orchestrator.navLogLine(Driving.Nav.Eta, true, said)
        assertEquals("nav answer kind=Eta answered=true chars=${said.length}", line)
        for (secret in listOf("新宿", "12分", "14時")) assertFalse(line.contains(secret), secret)
        val dest = Orchestrator.navLogLine(Driving.Nav.SetDestination("東京駅"), false, "読めませんでした")
        assertFalse(dest.contains("東京駅"))
        assertEquals("nav answer kind=SetDestination answered=false chars=8", dest)
    }
}
