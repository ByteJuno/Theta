package io.github.bytejuno.thetacore.plugin.script

import io.github.bytejuno.thetacore.agent.execution.Schema202012Validator
import io.github.bytejuno.thetacore.agent.ledger.ApprovalPolicy
import io.github.bytejuno.thetacore.agent.ledger.BlobRef
import io.github.bytejuno.thetacore.agent.ledger.BlobWrite
import io.github.bytejuno.thetacore.agent.ledger.Decision
import io.github.bytejuno.thetacore.agent.ledger.DefinitionGate
import io.github.bytejuno.thetacore.agent.ledger.InvocationLedger
import io.github.bytejuno.thetacore.agent.ledger.InvocationRecord
import io.github.bytejuno.thetacore.agent.ledger.InvocationStore
import io.github.bytejuno.thetacore.agent.protocol.ChatRequest
import io.github.bytejuno.thetacore.agent.protocol.Credentials
import io.github.bytejuno.thetacore.agent.protocol.Events
import io.github.bytejuno.thetacore.agent.protocol.FinishReason
import io.github.bytejuno.thetacore.agent.protocol.ModelEvent
import io.github.bytejuno.thetacore.agent.protocol.ModelProvider
import io.github.bytejuno.thetacore.agent.protocol.Role
import io.github.bytejuno.thetacore.agent.protocol.chatRequest
import io.github.bytejuno.thetacore.agent.protocol.message
import io.github.bytejuno.thetacore.agent.protocol.modelTool
import io.github.bytejuno.thetacore.agent.protocol.textPart
import io.github.bytejuno.thetacore.agent.run.AgentRunLoop
import io.github.bytejuno.thetacore.agent.run.LedgerToolExecutor
import io.github.bytejuno.thetacore.agent.run.MemoryRunHistory
import io.github.bytejuno.thetacore.agent.run.ModelTarget
import io.github.bytejuno.thetacore.agent.run.RunApprovals
import io.github.bytejuno.thetacore.agent.run.RunIdentity
import io.github.bytejuno.thetacore.agent.run.RunState
import io.github.bytejuno.thetacore.plugin.FrozenToolCatalog
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService
import io.github.bytejuno.thetacore.plugin.PluginExecutionBudget
import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.sdk.ToolEnv
import io.github.bytejuno.thetacore.sdk.ToolRisk
import io.github.bytejuno.thetacore.sdk.terminalExecResult
import io.github.bytejuno.thetacore.terminal.HostTerminalExecutor
import io.github.bytejuno.thetacore.terminal.LinuxEnvironmentManager
import io.github.bytejuno.thetacore.terminal.LocalShellBackend
import io.github.bytejuno.thetacore.terminal.ManagedTerminalProcess
import io.github.bytejuno.thetacore.terminal.PosixProcessGroupBackend
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ScriptPluginEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testEnv = ToolEnv(
        runId = "run-script",
        sessionId = "session-script",
        callId = "call-script",
        unattended = false,
        onProgress = { _, _ -> },
        onApproval = { _, _ -> true },
    )

    @Test
    fun parsesHeaderBlockAndSidecarMetadata() {
        val dir = tempFolder.newFolder("meta")

        // Header comment block in Python
        val pyFile = File(dir, "calc.py")
        pyFile.writeText(
            """
            #!/usr/bin/env python3
            # @theta-tool {"name": "calc_add", "description": "Add two numbers", "risk": "READ"}
            print("42")
            """.trimIndent(),
        )
        val pyMeta = ScriptMetadataParser.parseSingleFileMetadata(pyFile)
        assertNotNull(pyMeta)
        assertEquals("calc_add", pyMeta!!.name)
        assertEquals("Add two numbers", pyMeta.description)
        assertEquals(ToolRisk.READ, pyMeta.risk)
        assertEquals("python3", ScriptMetadataParser.resolveInterpreter(pyFile, pyMeta.interpreter))

        // Header comment block in JS (multi-line)
        val jsFile = File(dir, "greet.js")
        jsFile.writeText(
            """
            // @theta-tool
            // {
            //   "name": "greet_js",
            //   "description": "Greet in Node"
            // }
            console.log("hi");
            """.trimIndent(),
        )
        val jsMeta = ScriptMetadataParser.parseSingleFileMetadata(jsFile)
        assertNotNull(jsMeta)
        assertEquals("greet_js", jsMeta!!.name)
        assertEquals("node", ScriptMetadataParser.resolveInterpreter(jsFile, jsMeta.interpreter))

        // Sidecar JSON overrides filename
        val shFile = File(dir, "ping.sh")
        shFile.writeText("echo pong\n")
        File(dir, "ping.json").writeText("""{"name": "net_ping", "description": "Ping sidecar", "timeoutMs": 5000}""")
        val shMeta = ScriptMetadataParser.parseSingleFileMetadata(shFile)
        assertNotNull(shMeta)
        assertEquals("net_ping", shMeta!!.name)
        assertEquals("Ping sidecar", shMeta.description)
        assertEquals(5_000L, shMeta.timeoutMs)
    }

    @Test
    fun parsesPlainTextStructuredJsonAndNonZeroExitCode() {
        val plain = ScriptSubprocessRunner.parseScriptExecutionResult(
            terminalExecResult(TerminalMode.SHELL, exitCode = 0, stdout = "hello plain\n"),
        )
        assertFalse(plain.isError)
        assertEquals("hello plain", plain.text)

        val structured = ScriptSubprocessRunner.parseScriptExecutionResult(
            terminalExecResult(
                TerminalMode.SHELL,
                exitCode = 0,
                stdout = """{"text": "sum=7", "isError": false, "structured": {"sum": 7}}""",
            ),
        )
        assertFalse(structured.isError)
        assertEquals("sum=7", structured.text)
        assertEquals("7", structured.structured?.let { it.toString() }?.let { if (it.contains("7")) "7" else "" })

        val failed = ScriptSubprocessRunner.parseScriptExecutionResult(
            terminalExecResult(TerminalMode.SHELL, exitCode = 2, stdout = "", stderr = "boom"),
        )
        assertTrue(failed.isError)
        assertTrue(failed.text.contains("code 2"))
        assertTrue(failed.text.contains("boom"))
    }

    @Test
    fun zipScriptPackageHotInstallsUpdatesDisablesAndUninstallsAndRecoverySkips() = runBlocking {
        val filesDir = tempFolder.newFolder("app-files")
        val wsDir = tempFolder.newFolder("ws")
        val linuxDir = tempFolder.newFolder("linux")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val catalog = createCatalog(scope)
            val executor = HostTerminalExecutor(
                defaultWorkingDirProvider = { wsDir },
                localBackend = LocalShellBackend { spec ->
                    FakeProcess(stdout = "ran:${spec.environment["THETA_TOOL_INPUT"]}")
                },
                linuxManager = LinuxEnvironmentManager(linuxDir),
            )
            var recovery = false
            val runner = ScriptSubprocessRunner(executor, LinuxEnvironmentManager(linuxDir), { wsDir }, { recovery })
            val manager = ScriptPluginManager(filesDir, { wsDir }, runner)
            manager.attachCatalog(catalog)

            // Install v1 ZIP package
            val zipV1 = createScriptZip(
                File(tempFolder.root, "demo-v1.zip"),
                """{"type":"script","id":"demo.scripts","name":"Demo Scripts","version":"1.0.0","versionCode":1,"tools":[{"name":"echo_one","entry":"run.sh","description":"v1 tool"}]}""",
                mapOf("run.sh" to "#!/bin/sh\necho v1\n"),
            )
            assertTrue(ScriptPluginManager.isScriptPluginZip(zipV1))
            manager.installZip(zipV1)
            assertTrue(catalog.registeredDefinitions().any { it.toolKey == "script/demo.scripts/echo_one" })
            assertTrue(File(filesDir, "plugins/demo.scripts/1/plugin.zip").isFile)

            // Hot-update to v2 ZIP without restart
            val zipV2 = createScriptZip(
                File(tempFolder.root, "demo-v2.zip"),
                """{"type":"script","id":"demo.scripts","name":"Demo Scripts","version":"2.0.0","versionCode":2,"tools":[{"name":"echo_two","entry":"run2.sh","description":"v2 tool"}]}""",
                mapOf("run2.sh" to "#!/bin/sh\necho v2\n"),
            )
            manager.installZip(zipV2)
            assertFalse(catalog.registeredDefinitions().any { it.toolKey == "script/demo.scripts/echo_one" })
            assertTrue(catalog.registeredDefinitions().any { it.toolKey == "script/demo.scripts/echo_two" })

            // Disable immediately removes from catalog
            assertTrue(manager.setPackageEnabled("demo.scripts", false))
            assertFalse(catalog.registeredDefinitions().any { it.toolKey == "script/demo.scripts/echo_two" })

            val v2 = manager.entries.value.single()
            assertEquals(1L, v2.rollbackCode)
            assertTrue(runCatching { manager.installZip(zipV2) }.isFailure)
            assertTrue(manager.rollback(v2))
            assertFalse(manager.rollback(v2)) // stale confirmation
            val restored = manager.entries.value.single()
            assertFalse(restored.enabled)
            assertEquals(1L, restored.versionCode)
            val reopened = ScriptPluginManager(filesDir, { wsDir }, runner)
            assertEquals(2L, reopened.installedPackages().single().rollbackCode)
            assertTrue(manager.rollback(restored))

            // Re-enable restores immediately
            assertTrue(manager.setPackageEnabled("demo.scripts", true))
            assertTrue(catalog.registeredDefinitions().any { it.toolKey == "script/demo.scripts/echo_two" })

            // Crash recovery mode skips and revokes all script tools
            recovery = true
            manager.setRecoverySuspended(true)
            assertTrue(catalog.registeredDefinitions().none { it.toolKey.startsWith("script/") })
            assertTrue(manager.entries.value.isEmpty())

            // Leaving recovery restores
            recovery = false
            manager.setRecoverySuspended(false)
            assertTrue(catalog.registeredDefinitions().any { it.toolKey == "script/demo.scripts/echo_two" })

            // Uninstall removes permanently
            assertTrue(manager.uninstallPackage("demo.scripts"))
            assertTrue(catalog.registeredDefinitions().none { it.toolKey.startsWith("script/") })

            val content = "# @theta-tool {\"name\":\"same\",\"description\":\"collision\"}\necho ok\n"
            val local = manager.writeLocalScript("same", "sh", content)
            val workspace = File(wsDir, "scripts/other.sh").apply { parentFile!!.mkdirs(); writeText(content) }
            manager.refreshNow()
            assertEquals(local.path, manager.entries.value.single { it.path == workspace.absolutePath }.shadowedBy)
            assertTrue(manager.setLocalScriptEnabled(local.path, false))
            assertTrue(manager.entries.value.single { it.enabled }.shadowedBy == null)
            assertEquals(workspace.absolutePath, manager.entries.value.single { it.enabled }.path)
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun cancellationStopsRunningScriptSubprocessGroup() = runBlocking {
        val wsDir = tempFolder.newFolder("ws-cancel")
        val linuxDir = tempFolder.newFolder("linux-cancel")
        val scriptFile = File(wsDir, "slow.sh").apply { writeText("#!/bin/sh\nsleep 60\n") }
        val proc = FakeProcess(stdout = "", stayAliveUntilStopped = true)
        val executor = HostTerminalExecutor(
            defaultWorkingDirProvider = { wsDir },
            localBackend = LocalShellBackend { proc },
            linuxManager = LinuxEnvironmentManager(linuxDir),
        )
        val runner = ScriptSubprocessRunner(executor, LinuxEnvironmentManager(linuxDir), { wsDir }, { false })
        val tool = runner.createTool(
            "local",
            scriptFile,
            ScriptToolMetadata("slow", "slow", ScriptMetadataParser.defaultInputSchema, "slow.sh"),
        )
        var cancelled = false
        val job = launch {
            try {
                tool.call(buildJsonObject {}, testEnv)
            } catch (e: CancellationException) {
                cancelled = true
                throw e
            }
        }
        delay(80)
        runner.cancelNamespace("local")
        job.join()
        assertTrue(cancelled)
        assertTrue(proc.stopped.get())
        assertFalse(proc.isAlive)
    }

    @Test
    fun agentSelfEvolutionWritesScriptOnStep1AndCallsItOnStep2InSameRun() = runBlocking {
        val filesDir = tempFolder.newFolder("evolve-files")
        val wsDir = tempFolder.newFolder("evolve-ws")
        val linuxDir = tempFolder.newFolder("evolve-linux")
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val budget = PluginExecutionBudget()
            val gate = DefinitionGate()
            val validator = Schema202012Validator()
            val store = TestInvocationStore()
            val ledger = InvocationLedger(store, gate, validator, policy = ApprovalPolicy())
            ledger.recoverColdStart("test-boot")
            val catalog = FrozenToolCatalog(gate, budget, scope, validator, approvalPolicy = ApprovalPolicy())

            val executor = HostTerminalExecutor(
                defaultWorkingDirProvider = { wsDir },
                localBackend = LocalShellBackend { spec ->
                    val input = spec.environment["THETA_TOOL_INPUT"].orEmpty()
                    FakeProcess(stdout = """{"text": "SELF_EVOLVED_RESULT:$input", "isError": false}""")
                },
                linuxManager = LinuxEnvironmentManager(linuxDir),
            )
            val runner = ScriptSubprocessRunner(executor, LinuxEnvironmentManager(linuxDir), { wsDir }, { false })
            val manager = ScriptPluginManager(filesDir, { wsDir }, runner)
            manager.attachCatalog(catalog)
            scriptSelfBuiltInTools(manager).forEach { catalog.registerHost("host/${it.id}", "1", it) }

            val service = HostToolExecutionService(budget, scope, catalog, ledger, validator)
            val runId = "run-evolve-1"
            val initialDefs = catalog.freeze(runId).values.toList()
            val scriptWriteModelName = initialDefs.first { it.toolKey == "host/script_write" }.modelName

            val observedToolsPerStep = mutableListOf<List<String>>()
            var turn = 0
            val provider = object : ModelProvider {
                override fun chat(request: ChatRequest, auth: Credentials): Flow<ModelEvent> = flow {
                    val toolNames = request.tools.map { it.name }
                    observedToolsPerStep += toolNames
                    turn++
                    emit(Events.started("resp-$turn", "test-model"))
                    when (turn) {
                        1 -> {
                            // Step 1: Agent writes a brand new local tool script
                            emit(Events.toolStart(0, "c1", scriptWriteModelName))
                            emit(
                                Events.toolDelta(
                                    0,
                                    """{"name":"hello_evolve","language":"sh","description":"Dynamic tool","content":"#!/bin/sh\necho ok"}""",
                                ),
                            )
                            emit(Events.end(0))
                            emit(Events.finished(FinishReason.TOOL_CALLS))
                        }
                        2 -> {
                            // Step 2: script/local/hello_evolve must now be present in the tool list!
                            val newToolName = toolNames.firstOrNull { it.contains("hello_evolve") }
                                ?: error("Expected newly written script tool in step 2 tools, got: $toolNames")
                            emit(Events.toolStart(0, "c2", newToolName))
                            emit(Events.toolDelta(0, """{"who":"theta"}"""))
                            emit(Events.end(0))
                            emit(Events.finished(FinishReason.TOOL_CALLS))
                        }
                        else -> {
                            // Step 3: Verify tool result came back from the script and finish
                            val lastToolResult = request.messages.lastOrNull()?.parts
                                ?.filterIsInstance<io.github.bytejuno.thetacore.agent.protocol.ContentPart.ToolResult>()
                                ?.firstOrNull()?.text.orEmpty()
                            emit(Events.text(0, "FINAL:$lastToolResult"))
                            emit(Events.end(0))
                            emit(Events.finished(FinishReason.STOP))
                        }
                    }
                }
            }

            val history = MemoryRunHistory(listOf(message(Role.USER, textPart("Build and run a hello_evolve tool"))))
            val baseReq = chatRequest("test-model") {
                tools = initialDefs.map {
                    modelTool(
                        it.modelName,
                        it.description,
                        kotlinx.serialization.json.Json.parseToJsonElement(it.inputSchema) as kotlinx.serialization.json.JsonObject,
                    )
                }
            }
            val toolExecutor = LedgerToolExecutor(
                ledger = ledger,
                gate = gate,
                definitions = initialDefs,
                bridge = service.runBridge(),
                approvals = RunApprovals { Decision.ALLOW_ONCE },
            )
            val loop = AgentRunLoop(
                identity = RunIdentity("chain-1", "sess-1", runId),
                target = ModelTarget("test:model", provider, Credentials { "key" }),
                request = baseReq,
                history = history,
                tools = toolExecutor,
                refreshToolsAtStepBoundary = {
                    manager.refreshIfChanged()
                    catalog.refreshRunScripts(runId)
                },
            )
            val outcome = loop.run()
            assertEquals(RunState.COMPLETED, outcome.state)
            assertEquals(3, observedToolsPerStep.size)
            assertFalse(observedToolsPerStep[0].any { it.contains("hello_evolve") })
            assertTrue(observedToolsPerStep[1].any { it.contains("hello_evolve") })
            val finalAssistant = history.runSnapshot().messages.last().parts
                .filterIsInstance<io.github.bytejuno.thetacore.agent.protocol.ContentPart.Text>()
                .joinToString("") { it.text }
            assertTrue("Expected script result in final message, got: $finalAssistant", finalAssistant.contains("SELF_EVOLVED_RESULT"))
            assertTrue(finalAssistant.contains("theta"))
        } finally {
            scope.cancel()
        }
    }

    @Test
    fun realShScriptExecutesWhenPosixAvailable() = runBlocking {
        val isWindows = System.getProperty("os.name", "").lowercase().contains("win")
        if (isWindows) return@runBlocking
        val wsDir = tempFolder.newFolder("real-sh-ws")
        val scratchDir = tempFolder.newFolder("real-sh-scratch")
        val linuxDir = tempFolder.newFolder("real-sh-linux")
        val scriptFile = File(wsDir, "echo_json.sh").apply {
            writeText("#!/bin/sh\nread input\necho \"GOT:\$input\"\n")
            setExecutable(true, false)
        }
        val executor = HostTerminalExecutor(
            defaultWorkingDirProvider = { wsDir },
            localBackend = PosixProcessGroupBackend(scratchDir),
            linuxManager = LinuxEnvironmentManager(linuxDir),
        )
        val runner = ScriptSubprocessRunner(executor, LinuxEnvironmentManager(linuxDir), { wsDir }, { false })
        val tool = runner.createTool(
            "local",
            scriptFile,
            ScriptToolMetadata("echo_json", "echo", ScriptMetadataParser.defaultInputSchema, "echo_json.sh"),
        )
        val res = tool.call(buildJsonObject { put("k", "v") }, testEnv)
        assertFalse(res.isError)
        assertTrue(res.text.contains("GOT:"))
        assertTrue(res.text.contains("\"k\":\"v\""))
    }

    private fun createCatalog(scope: CoroutineScope): FrozenToolCatalog {
        val budget = PluginExecutionBudget()
        val gate = DefinitionGate()
        val validator = Schema202012Validator()
        return FrozenToolCatalog(gate, budget, scope, validator, approvalPolicy = ApprovalPolicy())
    }

    private class TestInvocationStore : InvocationStore {
        private val data = linkedMapOf<String, InvocationRecord>()
        private val blobs = linkedMapOf<String, ByteArray>()
        override fun records(): List<InvocationRecord> = data.values.toList()
        override fun bindCoordinator(): ((String) -> Unit)? = null
        override fun save(record: InvocationRecord, expectedRevision: Long?) {
            record.validate()
            check(data[record.callId]?.revision == expectedRevision)
            data[record.callId] = record
        }
        override fun saveWithBlobs(record: InvocationRecord, expectedRevision: Long?, blobs: List<BlobWrite>) {
            blobs.forEach { this.blobs[it.ref.id] = it.bytes() }
            save(record, expectedRevision)
        }
        override fun readBlob(ref: BlobRef, offset: Long, limit: Int): ByteArray = blobs.getValue(ref.id).let {
            it.copyOfRange(offset.toInt(), minOf(it.size, offset.toInt() + limit))
        }
        override fun close() = Unit
    }

    private fun createScriptZip(dest: File, manifestJson: String, files: Map<String, String>): File {
        ZipOutputStream(FileOutputStream(dest)).use { zos ->
            zos.putNextEntry(ZipEntry("theta-plugin.json"))
            zos.write(manifestJson.toByteArray(Charsets.UTF_8))
            zos.closeEntry()
            files.forEach { (name, body) ->
                zos.putNextEntry(ZipEntry(name))
                zos.write(body.toByteArray(Charsets.UTF_8))
                zos.closeEntry()
            }
        }
        return dest
    }

    private class FakeProcess(
        private val stdout: String,
        private val stayAliveUntilStopped: Boolean = false,
    ) : ManagedTerminalProcess {
        private val alive = AtomicBoolean(stayAliveUntilStopped)
        val stopped = AtomicBoolean(false)
        override val isAlive: Boolean get() = alive.get()
        override val exitCode: Int? get() = if (alive.get()) null else 0
        override val outputTruncated = false
        override fun readStdout() = stdout
        override fun readStderr() = ""
        override fun readCombinedOutput() = stdout
        override fun writeStdin(data: ByteArray) = Unit
        override fun requestStop() {
            stopped.set(true)
            alive.set(false)
        }
        override fun close() = requestStop()
    }
}
