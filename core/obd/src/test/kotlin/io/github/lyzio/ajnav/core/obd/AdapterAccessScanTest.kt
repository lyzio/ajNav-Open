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
    fun theBluetoothSendersRunTheGuardBeforeAnythingIsSent() {
        val text = File(root, bleManager).readText()
        val bodies = functionBodies(text)
        // Exactly one Bluetooth write, inside the private transmit().
        assertEquals("exactly one write call", 1, Regex("""writeCharacteristic\(""").findAll(text).count())
        val transmit = bodies["transmit"] ?: error("ObdBleManager must have a private transmit()")
        assertTrue("the write must be inside transmit()", transmit.contains("writeCharacteristic("))
        assertTrue("transmit() must be private", Regex("""private suspend fun transmit\(""").containsMatchIn(text))
        // transmit() is called only from send() and listen(), each after its guard check.
        val callers = bodies.filter { (name, body) -> name != "transmit" && body.contains("transmit(") }.keys
        assertEquals("only send() and listen() may call transmit()", setOf("send", "listen"), callers)
        val send = bodies.getValue("send")
        assertTrue("send() must run the guard before sending", send.indexOf("guard.validateOrThrow(") in 0 until send.indexOf("transmit("))
        val listen = bodies.getValue("listen")
        assertTrue("listen() must run the listen guard first", listen.indexOf("guard.validateListenOrThrow(") in 0 until listen.indexOf("transmit("))
        assertEquals("one send() and one listen()", 1, Regex("""override suspend fun send\(""").findAll(text).count())
        assertEquals(1, Regex("""override suspend fun listen\(""").findAll(text).count())
    }

    @Test
    fun listeningIsNeverAllowedInNormalCommands() {
        val guard = ReadOnlyObdGuard.forProfile(TestProfiles.simple)
        assertTrue("ATMA must be refused by the normal guard", !guard.isAllowed("ATMA"))
        assertEquals("ATMA", guard.validateListenOrThrow("ATMA"))
        listOf("ATMA1", "ATMR", "ATMT", "STM", "STMA", "22A010", "ATZ").forEach { cmd ->
            try {
                guard.validateListenOrThrow(cmd)
                throw AssertionError("$cmd must not be accepted for listening")
            } catch (e: BlockedCommandException) {
                // expected
            }
        }
    }

    /** Splits a Kotlin file into function bodies by name (top-level functions of the class). */
    private fun functionBodies(text: String): Map<String, String> {
        val starts = Regex("""\n    (?:override |private |protected |internal )*(?:suspend )?fun (\w+)\(""").findAll(text).toList()
        return starts.mapIndexed { i, m ->
            val end = if (i + 1 < starts.size) starts[i + 1].range.first else text.length
            m.groupValues[1] to text.substring(m.range.first, end)
        }.toMap()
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
