package io.github.miuzarte.scrcpyforandroid.services

import org.junit.Assert.assertEquals
import org.junit.Test

class FileOperationNamesTest {

    @Test
    fun `name without conflict is unchanged`() {
        assertEquals("a.txt", uniqueName(emptySet(), "a.txt"))
        assertEquals("a.txt", uniqueName(setOf("b.txt"), "a.txt"))
    }

    @Test
    fun `conflicting name takes the first free index`() {
        assertEquals("a (1).txt", uniqueName(setOf("a.txt"), "a.txt"))
        assertEquals("a (2).txt", uniqueName(setOf("a.txt", "a (1).txt"), "a.txt"))
    }

    @Test
    fun `extension is only the part after the last dot`() {
        assertEquals("a.tar (1).gz", uniqueName(setOf("a.tar.gz"), "a.tar.gz"))
    }

    @Test
    fun `extensionless and hidden names keep the whole name as stem`() {
        assertEquals("folder (1)", uniqueName(setOf("folder"), "folder"))
        assertEquals(".bashrc (1)", uniqueName(setOf(".bashrc"), ".bashrc"))
    }

    @Test
    fun `trailing dot is treated as part of the stem`() {
        assertEquals("name (1).", uniqueName(setOf("name."), "name."))
    }
}
