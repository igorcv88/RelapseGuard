package io.github.igorcv88.relapseguard.core

import kotlin.test.Test
import kotlin.test.assertEquals

/** Formatos sintéticos equivalentes aos observados no build CP2A (Android 17 / One UI 9). */
class PmOutputTest {
    @Test fun userIdsDropNames() {
        val text = "Users:\n\tUserInfo{0:Someone:4c13} running\n\tUserInfo{150:Secure Folder:61090}\n"
        assertEquals(setOf(0, 150), PmOutput.userIds(text))
    }

    @Test fun packageListIsExact() {
        val text = "package:com.instagram.android\npackage:com.instagram.android.extra\npackage:com.android.chrome versionCode:1\njunk\n"
        assertEquals(setOf("com.instagram.android", "com.instagram.android.extra", "com.android.chrome"), PmOutput.packages(text))
    }

    @Test fun firstUserBlockWins() {
        val line = { u: Int, s: Boolean ->
            "    User $u: ceDataInode=1 deDataInode=2 installed=true hidden=false suspended=$s appLockEnabled=false distractionFlags=0 stopped=false enabled=1"
        }
        val text = listOf("Packages:", line(0, true), line(150, false), "Hidden system packages:", line(0, false)).joinToString("\n")
        assertEquals(mapOf(0 to PmOutput.UserState(true, true), 150 to PmOutput.UserState(true, false)), PmOutput.userStates(text))
    }
}
