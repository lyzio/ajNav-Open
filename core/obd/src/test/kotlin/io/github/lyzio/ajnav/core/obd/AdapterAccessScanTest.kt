package io.github.lyzio.ajnav.core.obd

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Lock 2 (design §4.3 B): breaks the build if any code other than the guarded senders can talk to
 * the adapter. It scans every Kotlin/Java source file in the repository (tests excluded).
 */
class AdapterAccessScanTest {

    private val root: File = System.getProperty("ajnav.repoRoot")?.let(::File) ?: findRoot()

    private val sources: List<File> = root.walkTopDown()
        .onEnter { it.name !in setOf(".git", "build", ".gradle", "test", "androidTest", "node_modules", "tools") }
        .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
        .toList()

    private fun rel(f: File) = f.relativeTo(root).invariantSeparatorsPath

    private val bleManager = "core/obd-ble/src/main/kotlin/io/github/lyzio/ajnav/core/obd/ble/ObdBleManager.kt"
    private val adapterLink = "core/obd/src/main/kotlin/io/github/lyzio/ajnav/core/obd/AdapterLink.kt"

    @Test
    fun sourcesWereFound() {
        assertTrue("scan found too few files under $root", sources.size > 20)
        assertTrue("$bleManager must exist", File(root, bleManager).isFile)
    }

    @Test
    fun onlyTheBluetoothManagerUsesBluetoothWrites() {
        val patterns = listOf(
            Regex("""\bwriteCharacteristic\s*\("""),
            Regex("""\bwriteDescriptor\s*\("""),
            Regex("""\bBluetoothSocket\b"""),
            Regex("""\bcreate(Insecure)?RfcommSocket"""),
            Regex("""\bBluetoothGatt\b"""),
            Regex("""\bconnectGatt\s*\("""),
        )
        val offenders = sources.filter { rel(it) != bleManager }.filter { f ->
            val text = f.readText()
            patterns.any { it.containsMatchIn(text) }
        }.map(::rel)
        assertEquals("Only ObdBleManager may write to Bluetooth devices", emptyList<String>(), offenders)
    }

    @Test
    fun onlyGuardedClassesImplementAdapterLink() {
        // A supertype list: ") : …AdapterLink", "class X : …AdapterLink" or "object : …AdapterLink".
        val implementsLink = Regex("""(\)|\bobject|\bclass\s+\w+(<[^>]*>)?)\s*:\s*([\w<>, ().]*,\s*)?AdapterLink\b(?!\.)""")
        val offenders = sources.filter { f ->
            val text = f.readText()
            implementsLink.findAll(text).any { m ->
                // Skip function return types ("fun x(): AdapterLink").
                val before = text.substring(maxOf(0, m.range.first - 300), m.range.first)
                val decl = maxOf(before.lastIndexOf("class "), before.lastIndexOf("object"))
                before.lastIndexOf("fun ") <= decl
            }
        }.map(::rel).filterNot { it == adapterLink || it == bleManager }
        assertEquals("Classes implementing AdapterLink must extend GuardedAdapterLink", emptyList<String>(), offenders)
    }

    @Test
    fun theBluetoothSenderRunsTheGuardBeforeWriting() {
        val text = File(root, bleManager).readText()
        val send = text.indexOf("override suspend fun send(")
        assertTrue("ObdBleManager must have exactly one send()", send >= 0 && text.indexOf("override suspend fun send(", send + 1) < 0)
        val guardCall = text.indexOf("guard.validateOrThrow(", send)
        val write = text.indexOf("writeCharacteristic(", send)
        assertTrue("send() must call the guard", guardCall > send)
        assertTrue("the guard must run before the write", write < 0 || guardCall < write)
        // The only write to the adapter is inside send(): no other writeCharacteristic before it.
        assertTrue("no writes outside send()", text.indexOf("writeCharacteristic(") >= send)
        assertEquals("exactly one write call", 1, Regex("""writeCharacteristic\(""").findAll(text).count())
    }

    @Test
    fun outOfScopeCommandsAppearNowhereInTheApp() {
        // A literal for a blocked command in app code would be a red flag even though the guard refuses it.
        val literal = Regex("\"(ATRV|0902|19 ?02|22 ?F1 ?90)\"")
        val offenders = sources.filter { literal.containsMatchIn(it.readText()) }.map(::rel)
            .filterNot { it.endsWith("ReadOnlyObdGuard.kt") }
        assertEquals(emptyList<String>(), offenders)
    }

    private fun findRoot(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null && !File(dir, "settings.gradle.kts").isFile) dir = dir.parentFile
        return dir ?: error("repository root not found")
    }
}
