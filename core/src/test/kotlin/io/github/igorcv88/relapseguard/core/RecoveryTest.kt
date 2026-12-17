package io.github.igorcv88.relapseguard.core

import org.json.JSONObject
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** A07: mesmos casos do coordenador Python. */
class RecoveryTest {
    @Test fun sharedCases() {
        val doc = JSONObject(File(System.getProperty("relapseguard.recoveryCases")).readText())
        val cj = doc.getJSONObject("custodian")
        val cust = Custodian(cj.getString("credential_id"), cj.getString("public_key_spki"), cj.getString("rp_id"), cj.getString("origin"))
        val cases = doc.getJSONArray("cases")
        for (i in 0 until cases.length()) {
            val c = cases.getJSONObject(i)
            val r = c.getJSONObject("request").let {
                RecoveryRequest(it.getString("request_id"), it.getString("device_id"), it.getString("action"), it.getString("created_at"), it.getString("expires_at"))
            }
            val g = c.getJSONObject("grant").let {
                RecoveryGrant(it.getString("request_id"), it.getString("credential_id"), it.getString("authenticator_data"), it.getString("client_data_json"), it.getString("signature"))
            }
            val used = c.optJSONArray("used")?.let { a -> (0 until a.length()).map(a::getString).toSet() } ?: emptySet()
            val res = RecoveryVerifier.verify(r, g, cust, c.getLong("now_ms"), used, c.optLong("last_counter", 0))
            val expected = c.getString("reason")
            if (expected.isEmpty()) assertEquals(RecoveryCheck.Valid(c.optLong("counter", 0)), res, c.getString("name"))
            else assertEquals(RecoveryCheck.Invalid(expected), res, c.getString("name"))
        }
    }
}
