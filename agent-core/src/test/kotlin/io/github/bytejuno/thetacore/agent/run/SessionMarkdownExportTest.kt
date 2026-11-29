package io.github.bytejuno.thetacore.agent.run

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.AgentDatabase
import io.github.bytejuno.thetacore.agent.protocol.*
import org.junit.Test
import java.io.StringWriter
import java.io.Writer
import java.nio.file.Files
import java.time.Instant
import kotlin.test.*

class SessionMarkdownExportTest {
    @Test fun credentialsKeepContextAcrossLinesPartsAndBatches() = database().use { db ->
        SqliteRunHistory.create(db,"s").use { h ->
            h.append(0,listOf(message(Role.USER,textPart("{\n\"password\":\n"), textPart("\"hidden-value\"\n}\nordinary prose"))))
            h.append(1,listOf(message(Role.ASSISTANT,textPart("-----BEGIN PRIVATE KEY-----"))))
            h.append(2,listOf(message(Role.USER,textPart("private-body\n-----END PRIVATE KEY-----\nafter key"))))
            h.append(3,listOf(message(Role.ASSISTANT,textPart("configured-"),textPart("multiline\nsecret\nend"))))
            val out=StringWriter()
            exportSessionMarkdown(h,"Title",out,ExportRedactor(listOf("configured-multiline\nsecret")))
            val text=out.toString()
            for (secret in listOf("hidden-value","private-body","configured-","multiline","secret")) assertFalse(text.contains(secret),secret)
            for (plain in listOf("ordinary prose","after key","end")) assertTrue(text.contains(plain),plain)
        }
    }
    @Test fun multilineQuotedAndBlockCredentialsAreHiddenWithoutEatingFollowingProse() {
        val text=ExportRedactor().text("password: \"first-fragment\nlast-fragment\"\nafter quote\nsecret: |\n  block-one\n  block-two\nafter block")
        for (secret in listOf("first-fragment","last-fragment","block-one","block-two")) assertFalse(text.contains(secret),secret)
        assertTrue(text.contains("after quote")); assertTrue(text.contains("after block"))
    }
    private fun database() = AgentDatabase.open(Files.createTempDirectory("markdown-export").resolve(AgentDatabase.FILE_NAME),BundledSQLiteDriver())
    @Test fun chronologicalBatchesStreamWithoutCollectingFullConversation() = database().use { db ->
        SqliteRunHistory.create(db,"s").use { h ->
            repeat(135) { n -> h.append(h.revision(),listOf(message(Role.USER,textPart("message $n")))) }
            var batches = 0
            h.exportBatches { assertEquals(1,it.size); assertEquals("message $batches",(it.single().parts.single() as ContentPart.Text).text); batches++ }
            assertEquals(135,batches)
            val before = h.io()
            val out = StringWriter()
            exportSessionMarkdown(h,"Title",out,ExportRedactor(),Instant.parse("2026-11-29T00:00:00Z"))
            assertEquals(135,h.io().messagesDecoded-before.messagesDecoded)
            val text = out.toString()
            assertTrue(text.startsWith("# Title\n\nExported: 2026-11-29T00:00:00Z"))
            assertTrue(text.indexOf("message 0\n") < text.indexOf("message 134\n"))
        }
    }
    @Test fun excludesReplayArgumentsResultsMediaAndRedactsAllTextSurfaces() = database().use { db ->
        SqliteRunHistory.create(db,"s").use { h ->
            val binding = callBinding("p","req",null,0,"wire")
            val replay = replayData("opaque","model","replay-secret")
            h.append(0,listOf(message(Role.USER,textPart("hello configured-credential\npassword: hidden-password\nhttps://user:pass@host/path?key=hidden-url\nsk-hiddenKey123"),
                mediaPart(MediaKind.IMAGE,blobRef("img","image/png",1_000_000))),
                message(Role.ASSISTANT,textPart("answer",replay),reasoningPart("thought configured-credential",replay),
                    toolCallPart(binding,"search","{\"secret\":\"arguments-secret\"}",replay)),
                message(Role.TOOL,toolResultPart(binding.callId,"result-secret"))))
            val out = StringWriter()
            exportSessionMarkdown(h,"configured-credential title",out,ExportRedactor(listOf("configured-credential")))
            val text=out.toString()
            for (secret in listOf("configured-credential","hidden-password","hidden-url","hiddenKey123","replay-secret","arguments-secret","result-secret","img")) assertFalse(text.contains(secret),secret)
            for (expected in listOf("# [REDACTED] title","## User","## Assistant","Reasoning summary","Tool call: search","Tool result: completed","[Attachment omitted]")) assertTrue(text.contains(expected),expected)
        }
    }
    @Test fun longPartsAndBinaryAreOmittedAndWriterFailuresPropagate(): Unit = database().use { db ->
        SqliteRunHistory.create(db,"s").use { h ->
            h.append(0,listOf(message(Role.USER,textPart("x".repeat(70_000)),textPart("A".repeat(1024)))))
            val out=StringWriter(); exportSessionMarkdown(h,"t",out,ExportRedactor())
            assertTrue(out.toString().length < 1000)
            assertTrue(out.toString().contains("[Long content omitted]")); assertTrue(out.toString().contains("[Encoded content omitted]"))
            val broken=object:Writer(){ override fun write(c:CharArray,o:Int,l:Int){throw java.io.IOException("full")}; override fun flush(){};override fun close(){} }
            assertFailsWith<java.io.IOException>{exportSessionMarkdown(h,"t",broken,ExportRedactor())}
        }
    }
    @Test fun oversizedLegacyBatchIsRejectedBeforeDecoding() = database().use { db ->
        SqliteRunHistory.create(db,"s").use { h ->
            h.append(0,listOf(message(Role.USER,textPart("x".repeat(MAX_RUNTIME_BATCH_BYTES.toInt()+1)))))
            val before=h.io()
            assertFailsWith<HistoryViewLimitException>{h.exportBatches{fail("must not decode")}}
            assertEquals(before.messagesDecoded,h.io().messagesDecoded)
        }
    }
    @Test fun commonCredentialAndMarkupFormsAreRemoved() {
        val redact=ExportRedactor(listOf("raw key"))
        val input="api_key=abc\n{\"access_token\":\"def\"}\nAuthorization: Bearer ghi\n密码：秘密\nraw key\n-----BEGIN PRIVATE KEY-----\nopaque\n-----END PRIVATE KEY-----\n<script>bad</script>"
        val text=redact.text(input)
        for (secret in listOf("abc","def","ghi","秘密","raw key","opaque","<script>")) assertFalse(text.contains(secret),secret)
    }
    @Test fun longMultilineTextKeepsItsTailAndLedgerUnknownStatusIsExplicit() = database().use { db ->
        SqliteRunHistory.create(db,"s").use { h ->
            val binding=callBinding("p","r",null,0,"w")
            h.append(0,listOf(message(Role.USER,textPart("ordinary line\n".repeat(8000)+"tail retained")),
                message(Role.ASSISTANT,toolCallPart(binding,"tool","{}")),message(Role.TOOL,toolResultPart(binding.callId,"opaque"))))
            val out=StringWriter()
            exportSessionMarkdown(h,"t",out,ExportRedactor(),toolStatus={"CANCELLED / UNKNOWN"})
            assertTrue(out.toString().contains("tail retained"))
            assertTrue(out.toString().contains("Tool result: CANCELLED / UNKNOWN"))
        }
    }
}
