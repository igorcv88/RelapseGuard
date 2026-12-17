package io.github.igorcv88.relapseguard.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

class ProtocolTest {
    private val event = SessionEvent(
        "11111111-aaaa", "22222222-bbbb", "device-aaaa", EventType.RISK_TRIGGER, RiskCode.KNOWN_PROFILE,
        1, 1, setOf(Category.INSTAGRAM, Category.DATING), 1_797_451_200_000L, 1_797_472_800_000L,
    )

    @Test fun roundTrip() {
        val raw = SessionEventCodec.encode(event)
        assertEquals(Decoded.Ok(event), SessionEventCodec.decode(raw))
        assertEquals(true, raw.contains("\"duration_s\":21600"))
    }

    @Test fun rejectsExtraFieldsSoContentCannotTravel() {
        val raw = SessionEventCodec.encode(event).replaceFirst("{", "{\"message\":\"x\",")
        assertIs<Decoded.Invalid>(SessionEventCodec.decode(raw))
    }

    @Test fun rejectsInconsistentDurationAndUnknownCodes() {
        val raw = SessionEventCodec.encode(event)
        assertIs<Decoded.Invalid>(SessionEventCodec.decode(raw.replace("21600", "99999")))
        assertIs<Decoded.Invalid>(SessionEventCodec.decode(raw.replace("\"dating\"", "\"shopping\"")))
        assertIs<Decoded.Invalid>(SessionEventCodec.decode(raw.replace("\"protocol_version\":1", "\"protocol_version\":2")))
        assertIs<Decoded.Invalid>(SessionEventCodec.decode("not json"))
    }
}

/** D01: mesmos casos usados pelo coordenador Python (`ha/`), para garantir interoperabilidade. */
class ProtocolInteropTest {
    private val cases = org.json.JSONObject(java.io.File(System.getProperty("relapseguard.protocolCases")).readText()).getJSONArray("cases")

    @Test fun sharedCasesDecodeIdenticallyAndValidOnesRoundTrip() {
        assertEquals(true, cases.length() >= 20)
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val raw = if (c.has("raw")) c.getString("raw") else c.getJSONObject("event").toString()
            val d = SessionEventCodec.decode(raw)
            if (c.getBoolean("valid")) {
                val ok = assertIs<Decoded.Ok>(d, c.getString("name"))
                assertEquals(d, SessionEventCodec.decode(SessionEventCodec.encode(ok.event)), c.getString("name"))
            } else {
                assertEquals(Decoded.Invalid(c.getString("reason")), d, c.getString("name"))
            }
        }
    }
}
