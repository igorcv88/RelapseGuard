package io.github.igorcv88.relapseguard.core

import org.json.JSONObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs

/** D03: mesmos casos do coordenador Python. */
class EnvelopeTest {
    private val doc = JSONObject(File(System.getProperty("relapseguard.envelopeCases")).readText())
    private val mac = EnvelopeCodec.hmac(EnvelopeCodec.unhex(doc.getString("key_hex")))

    @Test fun sharedCases() {
        val cases = doc.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val r = EnvelopeCodec.open(mac, c.getString("raw"))
            if (c.getBoolean("valid")) {
                val ok = assertIs<Opened.Ok>(r, c.getString("name"))
                // Reassinar em Kotlin reproduz o MAC do Python.
                assertEquals(JSONObject(c.getString("raw")).getString("mac"), JSONObject(EnvelopeCodec.seal(mac, ok.envelope)).getString("mac"))
                assertEquals(ok, EnvelopeCodec.open(mac, EnvelopeCodec.seal(mac, ok.envelope)))
            } else {
                assertEquals(Opened.Invalid(c.getString("reason")), r, c.getString("name"))
            }
        }
    }
}
