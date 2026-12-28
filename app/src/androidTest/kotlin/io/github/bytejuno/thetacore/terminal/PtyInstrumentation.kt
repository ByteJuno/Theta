package io.github.bytejuno.thetacore.terminal

import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import android.view.KeyCharacterMap
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.setContent
import io.github.bytejuno.thetacore.MainActivity
import io.github.bytejuno.thetacore.root.rootSupervisorScript
import io.github.bytejuno.thetacore.sdk.TerminalMode
import io.github.bytejuno.thetacore.sdk.terminalExecRequest
import io.github.bytejuno.thetacore.ui.theme.ThetaTheme
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** Exercises the APK's actual JNI, controlling tty, xterm renderer and Compose host. */
class PtyInstrumentation : Instrumentation() {
    private var preview = 0L
    private var stage = "start"
    override fun onCreate(arguments: Bundle?) {
        super.onCreate(arguments)
        preview = arguments?.getString("preview")?.toLongOrNull()?.coerceIn(0, 600) ?: 0L
        start()
    }

    override fun onStart() {
        val result = Bundle()
        try {
            runBlocking { verify() }
            result.putString("stream", "PASS PTY: tty, resize, raw UTF-8, Ctrl+C, private session, xterm, alternate screen, reattach, IME, large output, foreground and background cleanup, supervised tty.\n")
            finish(-1, result)
        } catch (error: Throwable) {
            result.putString("stream", "FAIL $stage: ${error.stackTraceToString().take(2500)}\n")
            finish(0, result)
        }
    }

    private suspend fun until(name: String, predicate: () -> Boolean) {
        stage = name
        withTimeout(15000) { while (!predicate()) delay(40) }
    }

    private fun findWeb(view: View): WebView? {
        if (view is WebView) return view
        if (view is ViewGroup) for (i in 0 until view.childCount) findWeb(view.getChildAt(i))?.let { return it }
        return null
    }

    private fun screen(activity: MainActivity): String {
        val reply = ArrayBlockingQueue<String>(1)
        runOnMainSync {
            val web = findWeb(activity.window.decorView)
            if (web == null) reply.offer("") else web.evaluateJavascript(
                "document.querySelector('.xterm-rows')?.innerText || ''",
            ) { reply.offer(it) }
        }
        return reply.poll(2, TimeUnit.SECONDS).orEmpty()
    }

    private suspend fun verify() {
        val app = targetContext.applicationContext
        val dir = File(app.cacheDir, "pty-test").apply { mkdirs() }.canonicalFile
        stage = "spawn raw"
        val raw = AndroidPtyBackend(app).start(TerminalStartSpec(
            "test -t 0 && test -t 1 && test -t 2 && tty && stty raw -echo && echo RAW && dd bs=1 count=3 2>/dev/null",
            TerminalMode.SHELL, dir, emptyMap(), true))
        try {
            val pty = checkNotNull(raw.pty)
            fun transcript() = pty.output.read(0).data.decodeToString()
            until("raw mode") { "RAW" in transcript() || !raw.isAlive }
            check("/dev/pts/" in transcript()) { transcript() }
            check(pty.send("界".toByteArray()))
            until("raw read without enter") { !raw.isAlive }
            check(raw.exitCode == 0 && transcript().endsWith("界")) { transcript() }
        } finally { raw.close() }

        stage = "spawn interactive"
        val executor = HostTerminalExecutor({ dir }, LocalShellBackend { error("wrong backend") },
            LinuxEnvironmentManager(File(dir, "linux")), ptyBackend = AndroidPtyBackend(app))
        val request = ManualTerminalRequest(terminalExecRequest(CONSOLE_SHELL_COMMAND), emptyList())
        val id = executor.openQuickShell(request, "Shell").sessionId
        val jobs = listOf("background", "foreground").map { File(dir, it).apply { delete() } }
        try {
            check(executor.listSessions().isEmpty() && executor.stopAllSessions() == 0)
            check(runCatching { executor.writeSessionInput(id, "exit", true) }.isFailure)
            check(runCatching { executor.readSessionOutput(id) }.isFailure)
            val session = checkNotNull(executor.consolePty(id))
            fun type(keys: String) = check(session.send(keys.toByteArray()))
            fun transcript() = session.output.read(0).data.decodeToString()
            until("shell prompt") { dir.path in transcript() }
            session.resize(91, 31)
            type("stty size; echo \$TERM\r")
            until("TIOCSWINSZ") { "31 91" in transcript() && "xterm-256color" in transcript() }
            type("sleep 30\r")
            delay(350)
            type(3.toChar().toString())
            delay(150)
            type("echo sig-$((6*7))\r")
            until("foreground interrupt") { "sig-42" in transcript() }
            stage = "start activity"
            val activity = startActivitySync(Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
            fun mount() = runOnMainSync {
                activity.setContent { ThetaTheme { TerminalScreen(executor, {}, {}, directShell = true) } }
            }
            mount()
            until("render terminal") { "sig-42" in screen(activity) }
            runOnMainSync { session.screen!!.paste("echo view-$((9*7))"); session.screen!!.send("kenter") }
            until("xterm input") { "view-63" in screen(activity) }
            type("printf '\\033[?1049h\\033[2J\\033[H\\033[32mALT-%d\\033[0m' 123\r")
            until("alternate screen") { val text = screen(activity); "ALT-123" in text && "sig-42" !in text }
            val before = session.screen
            runOnMainSync { activity.setContent {} }
            until("detach") { screen(activity).isEmpty() }
            type("echo away-$((8*9))\r")
            mount()
            until("reattach") { val text = screen(activity); "away-72" in text && "ALT-123" in text }
            check(session.screen === before && executor.openQuickShell(request, "Shell").sessionId == id)
            type("printf '\\033[?1049l'\r")
            until("restore normal buffer") { "sig-42" in screen(activity) }
            stage = "foreground keyboard focus"
            until("focus after reattaching") {
                var focused = false
                runOnMainSync { focused = findWeb(activity.window.decorView)?.hasFocus() == true }
                focused
            }
            val keys = KeyCharacterMap.load(KeyCharacterMap.VIRTUAL_KEYBOARD)
            runOnMainSync {
                keys.getEvents("echo abcdefghijklmnopqrstuvwxyz1234567890".toCharArray()).forEach(activity::dispatchKeyEvent)
                session.screen!!.send("kenter")
            }
            until("fast keyboard input") { "abcdefghijklmnopqrstuvwxyz1234567890" in transcript() }
            runOnMainSync { session.screen!!.paste("echo 终端中文"); session.screen!!.send("kenter") }
            until("UTF-8 paste") { "终端中文" in screen(activity) }
            type("seq 1 110000; echo end-$((6*7))\r")
            until("stream beyond byte journal") { "end-42" in screen(activity) }
            runOnMainSync { session.screen!!.paste("echo after-$((8*8))"); session.screen!!.send("kenter") }
            until("responsive after large output") { "after-64" in screen(activity) }
            if (preview > 0) {
                type("clear\r")
                delay(preview * 1000)
            }
            stage = "close"
            runOnMainSync { activity.finish() }
            type("sleep 120 & echo \$! > background; sh -c 'echo \$\$ > foreground; exec sleep 120'\r")
            until("job control") { jobs.all { it.length() > 0 } }
        } finally {
            withTimeout(5000) { executor.stopAllConsoleSessions() }
            check(executor.activeSessionCount.value == 0)
        }
        verifySupervisedTty(dir)
        for (job in jobs) {
            val pid = job.readText().trim().toInt()
            until("reap " + job.name) { !File("/proc/$pid").exists() }
        }
    }

    // Exercise the supervisor's setsid/controlling-tty path under the test UID, without su.
    private suspend fun verifySupervisedTty(dir: File) {
        stage = "supervised tty"
        val receipts = java.nio.file.Files.createTempDirectory(dir.toPath(), "supervisor").toFile()
        val command = "test -t 0 && test -t 1 && test -t 2 && tty && echo READY && read line && echo ok-\$line"
        val script = "set -x\n" + rootSupervisorScript(command, receipts, interactive = true, pty = true)
            .replace("!= 0 ]", "!= " + android.os.Process.myUid() + " ]")
        val fields = listOf(dir.path, "/system/bin/sh", script, "PATH=/system/bin")
        val pair = IntArray(2)
        check(NativePty.spawn(fields.joinToString("\u0000", postfix = "\u0000").toByteArray(), true, pair) == 0)
        val output = StringBuilder()
        val buffer = ByteArray(4096)
        var reaped = false
        try {
            fun read() {
                val n = NativePty.read(pair[0], buffer, 50)
                if (n > 0) output.append(buffer.decodeToString(0, n))
                check(n >= 0 || "ok-42" in output) { output.toString() }
            }
            until("supervised input") { read(); "READY" in output }
            check(NativePty.write(pair[0], "42\r".toByteArray(), 0) == 3)
            until("supervised output") { read(); "ok-42" in output }
            var status = -1
            until("supervisor exit") { read(); status = NativePty.exitCode(pair[1]); reaped = status >= 0; reaped }
            while (true) {
                val n = NativePty.read(pair[0], buffer, 0)
                if (n <= 0) break
                output.append(buffer.decodeToString(0, n))
            }
            check(File(receipts, "clean").exists()) { "status=$status files=" + receipts.list()?.joinToString() + " " + output.takeLast(1700) }
            check("/dev/pts/" in output && File(receipts, "clean").readText() == "clean") { output.toString() }
        } finally {
            if (!reaped) {
                File(receipts, "stop").writeText("stop")
                until("supervisor cleanup") { NativePty.exitCode(pair[1]) >= 0 }
            }
            NativePty.release(pair[0])
            receipts.listFiles()?.forEach { it.delete() }
            receipts.delete()
        }
    }
}
