package io.github.jonjonesbr.jangada

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class JobDeepLinkTest {

    @Test
    fun interpretaQueryEPath() {
        assertEquals(
            JobDeepLink.Target("claude-code", "meu-app"),
            JobDeepLink.parse("jangada://job?agent=claude-code&folder=meu-app"),
        )
        assertEquals(
            JobDeepLink.Target("codex", "proj_1"),
            JobDeepLink.parse("jangada://job/codex/proj_1"),
        )
        assertEquals(
            JobDeepLink.Target("opencode", ""),
            JobDeepLink.parse("jangada://job?agent=opencode"),
        )
    }

    @Test
    fun rejeitaEsquemaHostAgenteOuPastaInvalidos() {
        assertNull(JobDeepLink.parse(null))
        assertNull(JobDeepLink.parse("https://job?agent=claude-code"))
        assertNull(JobDeepLink.parse("jangada://other?agent=claude-code"))
        assertNull(JobDeepLink.parse("jangada://job?agent=../evil"))
        assertNull(JobDeepLink.parse("jangada://job?agent=claude-code&folder=.hidden"))
        assertNull(JobDeepLink.parse("jangada://job?agent=claude-code&folder=a/b"))
    }
}
