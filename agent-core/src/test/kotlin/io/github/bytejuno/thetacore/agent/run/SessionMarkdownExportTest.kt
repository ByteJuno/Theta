package io.github.bytejuno.thetacore.agent.run

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.bytejuno.thetacore.agent.ledger.normalizedSessionTitle
import io.github.bytejuno.thetacore.agent.ledger.AgentDatabase
import io.github.bytejuno.thetacore.agent.protocol.*
import org.junit.Test
import java.io.StringWriter
import java.io.Writer
import java.nio.file.Files
import java.time.Instant
import kotlin.test.*

class SessionMarkdownExportTest {
    @Test fun explicitExportTitleKeepsAll120CodePointsWhileAutomaticTitleRemainsAPreview() = database().use { db ->
        val title = "🎵".repeat(119) + "A"
        SqliteRunHistory.create(db, "s").use { history ->
            history.append(0, listOf(message(Role.USER, textPart(title))))
            for ((custom, expected) in listOf(title to title, null to ("🎵".repeat(59) + "…"))) {
                val out = StringWriter()
                exportSessionMarkdown(history, custom, out, ExportRedactor())
                assertEquals("# " + expected, out.toString().lineSequence().first())
            }
        }
    }

    @Test fun configuredSecretsCannotHideCredentialSyntaxFromTheScanner() {
        val configured = listOf("password", "token", "secret", "'first", "use `", "https", "sk-")
        for (label in listOf("password", "access_token", "client_secret")) {
            for (input in listOf(
                "$label: 'first\nprivate-tail'\nordinary prose.",
                "use `$label: first\nprivate-tail`\nordinary prose.",
                "$label: private-tail\nordinary prose."
            )) {
                for (parts in listOf(listOf(input), input.map { it.toString() })) {
                    assertPrivateExport(input, listOf("private-tail", "first", label), "ordinary prose", parts, configured)
                }
            }
        }
        val out = StringWriter()
        ExportRedactor(configured).stream(out).block("https://example.invalid/private-tail sk-privateValue ordinary prose."
            .asSequence().map { it.toString() })
        assertFalse(out.toString().contains("private-tail"))
        assertFalse(out.toString().contains("privateValue"))
        assertTrue(out.toString().endsWith("ordinary prose."))
        assertEquals("ordinary pro[REDACTED]", ExportRedactor(configured).text("ordinary prose"))
    }
    @Test fun escapedBackticksBeforeCredentialDoNotCloseItsMultilineValue() {
        for (slashes in listOf(1, 3)) {
            for (prefix in listOf("note ", "note\n", "ordinary ".repeat(20))) {
                for (label in listOf("password", "密码", "**api_key**")) {
                    val input = "\\".repeat(slashes) + "` " + prefix + label + ": `first\namberMoth729`\nordinary prose"
                    for (parts in listOf(listOf(input), input.map { it.toString() })) {
                        assertPrivateExport(input, listOf("first", "amberMoth729"), "ordinary prose", parts)
                    }
                }
            }
        }
    }
    @Test fun escapedBackslashesAndLiteralBackslashesInsideCodePreserveExactSpanEndings() {
        for (slashes in listOf(2, 4)) {
            for (ticks in listOf("`", "``")) {
                val input = "\\".repeat(slashes) + ticks + "use password: first\namberMoth729\\" + ticks + "\nordinary prose"
                for (parts in listOf(listOf(input), input.map { it.toString() })) {
                    assertPrivateExport(input, listOf("first", "amberMoth729"), "ordinary prose", parts)
                }
            }
        }
    }
    @Test fun codeSpanBeforeCredentialLabelSurvivesOrdinaryTextAndLineBoundaries() {
        for (ticks in listOf("`", "``")) {
            for (prefix in listOf("use ", "use\n", "use " + "ordinary ".repeat(20))) {
                for (label in listOf("password", "密码", "**api_key**")) {
                    val input = ticks + prefix + label + ": first\namberMoth729" + ticks + "\nordinary prose"
                    for (parts in listOf(listOf(input), input.map { it.toString() })) {
                        assertPrivateExport(input, listOf("first", "amberMoth729"), "ordinary prose", parts)
                    }
                }
            }
            assertPrivateExport(ticks + "use password: first\nprivate-tail", listOf("first", "private-tail"), null)
        }
    }
    @Test fun labelAdjacentBacktickRunMustMatchAsAWholeBeforeReleasingSensitiveContext() {
        for (ticks in listOf("`", "``")) {
            for (extra in listOf(1, 2, 3)) {
                val longer = ticks + "`".repeat(extra)
                val wrong = if (ticks.length == 1) "``" else "`"
                val input = ticks + "password:" + longer + "first\nprivate-mid" + wrong +
                    "\namberMoth729" + ticks + "\nordinary prose"
                for (parts in listOf(listOf(input), input.map { it.toString() })) {
                    assertPrivateExport(input, listOf("first", "private-mid", "amberMoth729"), "ordinary prose", parts)
                }
                val unmatched = ticks + "password:" + longer + "\nprivate-tail"
                assertPrivateExport(unmatched, listOf("private-tail"), null, unmatched.map { it.toString() })
            }
            // An exact label-only span must still permit a separate, quoted credential value.
            val exact = ticks + "use password:" + ticks + " 'first\namberMoth729'\nordinary prose"
            assertPrivateExport(exact, listOf("first", "amberMoth729"), "ordinary prose", exact.map { it.toString() })
        }
    }
    @Test fun codeSpanRecognitionIsBoundedBeforeAndAfterCredentialLabels() {
        for (ticks in listOf("`", "``")) {
            val tail = StringBuilder()
            var written = 0
            val sink = object : Writer() {
                override fun write(chars: CharArray, offset: Int, length: Int) {
                    written += length
                    for (i in offset until offset + length) {
                        if (tail.length == 64) tail.deleteCharAt(0)
                        tail.append(chars[i])
                    }
                }
                override fun flush() {}
                override fun close() {}
            }
            ExportRedactor().stream(sink).block(sequence {
                yield(ticks)
                repeat(128) { yield("x".repeat(65_537)) }
                yield(" password:")
                // A huge mismatched run must neither allocate a buffer nor split into closes.
                repeat(128) { yield("`".repeat(65_537)) }
                yield("\nprivate-tail")
                for (tick in ticks) yield(tick.toString())
                yield("\nordinary prose")
            })
            assertTrue(written < 20_000)
            assertFalse(tail.contains("private-tail"))
            assertTrue(tail.endsWith("ordinary prose"))
        }
    }
    @Test fun inlineCodeContainingBothLabelAndValueStaysPrivateUntilItsExactClose() {
        for (ticks in listOf("`", "``")) {
            for (label in listOf("password", "密码", "**api_key**")) {
                val input = ticks + label + ": first\namberMoth729" + ticks + "\nordinary prose"
                for (parts in listOf(listOf(input), input.map { it.toString() })) {
                    assertPrivateExport(input, listOf("first", "amberMoth729"), "ordinary prose", parts)
                }
            }
            val other = if (ticks.length == 1) "``" else "`"
            val mismatch = ticks + "password: first\nwrong" + other + "\nprivate-tail" + ticks + "\nordinary prose"
            assertPrivateExport(mismatch, listOf("first", "wrong", "private-tail"), "ordinary prose", mismatch.map { it.toString() })
            assertPrivateExport(ticks + "password: first\nprivate-tail", listOf("first", "private-tail"), null)
            assertPrivateExport(ticks + "password: first" + ticks + ", access_token:\n'other-private'\nordinary prose",
                listOf("first", "other-private"), "ordinary prose")
            val separated = ticks + "password:\nfirst\namberMoth729" + ticks + "\nordinary prose"
            assertPrivateExport(separated, listOf("first", "amberMoth729"), "ordinary prose", separated.map { it.toString() })
            val partialLabelClose = "``password:`first\namberMoth729``\nordinary prose"
            assertPrivateExport(partialLabelClose, listOf("first", "amberMoth729"), "ordinary prose", partialLabelClose.map { it.toString() })
        }
    }
    @Test fun oversizedPartsDoNotEndUrlsOrExposeTheirParameters() {
        for (scheme in listOf("https://", "HTTP://", "data:", "file:", "content:")) {
            val prefix = "x".repeat(65_536) + scheme + "example.invalid/download?ticket="
            val tail = "amberMoth729\nordinary prose"
            assertPrivateExport(prefix + tail, listOf("amberMoth729"), "ordinary prose", listOf(prefix, tail))
            for (split in 1 until scheme.length) {
                val first = "x".repeat(65_536) + scheme.take(split)
                val second = scheme.drop(split) + "example.invalid/download?ticket=amberMoth729\nordinary prose"
                assertPrivateExport(first + second, listOf("amberMoth729"), "ordinary prose", listOf(first, second))
            }
        }
        // URL termination still preserves ordinary text on the same line, as well as the next.
        val out = StringWriter()
        ExportRedactor().stream(out).block(sequenceOf("x".repeat(65_536) + "https://host/?ticket=", "amberMoth729 ordinary prose"))
        assertFalse(out.toString().contains("amberMoth729"))
        assertTrue(out.toString().contains("ordinary prose"))
        for (terminator in listOf(" ", "\t", "<", ">", "\n")) {
            val input = "https://host/?ticket=amberMoth729" + terminator + "ordinary prose"
            assertPrivateExport(input, listOf("amberMoth729"), "ordinary prose", input.map { it.toString() })
        }
        val opening = "`password: first\nhttps://host/"
        val overlapping = opening + "x".repeat(65_536) + "amberMoth729`\nordinary prose"
        assertPrivateExport(overlapping, listOf("first", "amberMoth729"), "ordinary prose",
            listOf(opening + "x".repeat(65_536), "amberMoth729`\nordinary prose"))
    }
    @Test fun enclosingCodeAndUrlContextRemainBoundedAcrossOversizedParts() {
        for (opening in listOf("`password: ", "``password: ", "https://host/?ticket=")) {
            val sink = object : Writer() {
                var written = 0
                val tail = StringBuilder()
                override fun write(chars: CharArray, offset: Int, length: Int) {
                    written += length
                    for (i in offset until offset + length) {
                        if (tail.length == 64) tail.deleteCharAt(0)
                        tail.append(chars[i])
                    }
                }
                override fun flush() {}
                override fun close() {}
            }
            ExportRedactor().stream(sink).block(sequence {
                yield(opening)
                repeat(256) { yield("x".repeat(65_537)) }
                yield("private-tail")
                for (tick in opening.takeWhile { it == '`' }) yield(tick.toString())
                yield("\nordinary prose")
            })
            assertTrue(sink.written < 20_000)
            assertFalse(sink.tail.contains("private-tail"))
            assertTrue(sink.tail.endsWith("ordinary prose"))
        }
    }

    @Test fun decoratedCredentialLabelsKeepTheirValuesPrivateAcrossTextParts() {
        for (name in listOf("password", "api_key", "token", "密码", "密钥")) {
            for (wrapper in listOf("**", "__", "`", "``", "**`")) {
                val close = wrapper.reversed()
                for (label in listOf("$wrapper$name$close:", "$wrapper$name:$close")) {
                    val input = "$label amberMoth729\nordinary prose"
                    for (parts in listOf(listOf(input), input.map { it.toString() })) {
                        assertPrivateExport(input, listOf("amberMoth729"), "ordinary prose", parts)
                    }
                }
            }
        }
        assertPrivateExport("**密码**：amberMoth729\nordinary prose", listOf("amberMoth729"), "ordinary prose")
    }
    @Test fun labelClosingMarkupCannotConsumeTheFollowingQuotedOrFencedValue() {
        for (label in listOf("**password:**", "__密码：__", "`password:`", "``密钥：``", "**`password:`**")) {
            for (value in listOf("\n```text\namberMoth729\n```", " \"first\namberMoth729\"", " `first\namberMoth729`")) {
                val input = "$label$value\nordinary prose"
                for (parts in listOf(listOf(input), input.map { it.toString() })) {
                    assertPrivateExport(input, listOf("amberMoth729", "first"), "ordinary prose", parts)
                }
            }
        }
    }
    @Test fun multilineInlineCredentialValuesRequireAnExactlyMatchingBacktickRun() {
        for (ticks in listOf("`", "``")) {
            val other = if (ticks.length == 1) "``" else "`"
            val input = "password: "+ticks+"first\n"+other+"wrong-close\nlast-private"+ticks+"\nordinary prose"
            for (parts in listOf(listOf(input), input.map { it.toString() })) {
                assertPrivateExport(input, listOf("first", "wrong-close", "last-private"), "ordinary prose", parts)
            }
            assertPrivateExport("password: "+ticks+"first\nlast-private", listOf("first", "last-private"), null)
            assertPrivateExport("password: "+ticks+"first\nlast-private"+other+"\nstill-private",
                listOf("first", "last-private", "still-private"), null)
            assertPrivateExport("password: "+ticks+"first\n  last-private"+ticks+", access_token:\n'other-private'\nordinary prose",
                listOf("first", "last-private", "other-private"), "ordinary prose")
            assertPrivateExport("password: "+ticks+"first"+ticks+", access_token:\n'other-private'\nordinary prose",
                listOf("first", "other-private"), "ordinary prose")
            assertPrivateExport("password: "+ticks+"first\\"+ticks+"\nordinary prose", listOf("first"), "ordinary prose")
        }
    }
    @Test fun decoratedInlineCredentialsStayBoundedBeyondTheLineCap() {
        for (ticks in listOf("`", "``")) {
            val sink = object : Writer() {
                var written = 0
                val tail = StringBuilder()
                override fun write(chars: CharArray, offset: Int, length: Int) {
                    written += length
                    for (i in offset until offset + length) {
                        if (tail.length == 64) tail.deleteCharAt(0)
                        tail.append(chars[i])
                    }
                }
                override fun flush() {}
                override fun close() {}
            }
            ExportRedactor().stream(sink).block(sequence {
                yield("**password:"); yield("** "+ticks)
                repeat(256) { yield("x".repeat(65_537)) }
                yield("\nprivate-tail"); for (tick in ticks) yield(tick.toString())
                yield("\nordinary prose")
            })
            assertTrue(sink.written < 20_000)
            assertFalse(sink.tail.contains("private-tail"))
            assertTrue(sink.tail.endsWith("ordinary prose"))
        }
        assertPrivateExport("x".repeat(65_536)+" **password:**\n``first\nprivate-tail``\nordinary prose",
            listOf("first", "private-tail"), "ordinary prose")
    }

    @Test fun yamlDoubledSingleQuotesKeepCredentialPrivateUntilTheClosingQuote() {
        for (value in listOf("first''fragment", "first''''fragment", "first\\''fragment")) {
            val input = "password: '$value\n  secret-tail'\nother: ordinary prose"
            for (parts in listOf(listOf(input), input.map { it.toString() })) {
                assertPrivateExport(input, listOf("first", "fragment", "secret-tail"), "other: ordinary prose", parts)
            }
        }
        assertPrivateExport("password: 'first''fragment\n  secret-tail", listOf("first", "fragment", "secret-tail"), null)
        assertPrivateExport("password: 'first''fragment', access_token:\n'other-private'\nordinary prose",
            listOf("first", "fragment", "other-private"), "ordinary prose")
        assertPrivateExport("password: '" + "x".repeat(65_536) + "''fragment\n  secret-tail'\nordinary prose",
            listOf("fragment", "secret-tail"), "ordinary prose")
    }
    @Test fun fencedCredentialsKeepTitleAndBodyPrivateUntilTheMatchingFence() {
        for ((open, close) in listOf("```text" to "```", "~~~~yaml" to "~~~~~", " ```" to "   ```\t")) {
            val input = "password:\n$open\nprivate-fenced-value\n$close\nordinary prose"
            for (parts in listOf(listOf(input), input.map { it.toString() })) {
                assertPrivateExport(input, listOf("private-fenced-value"), "ordinary prose", parts)
            }
        }
        val mismatched = "password:\n````text\nprivate-first\n```\nprivate-short\n~~~~\nprivate-other\n" +
            "```` suffix\nprivate-suffix\n    ````\nprivate-indent\n`````\nordinary prose"
        assertPrivateExport(mismatched,
            listOf("private-first", "private-short", "private-other", "private-suffix", "private-indent"),
            "ordinary prose", mismatched.map { it.toString() })
        assertPrivateExport("password:\n```text\nprivate-fenced-value\n``\nstill-private",
            listOf("private-fenced-value", "still-private"), null)
        assertPrivateExport("password:\n```" + "x".repeat(65_536) + "\nprivate-fenced-value\n```\nordinary prose",
            listOf("private-fenced-value"), "ordinary prose")
        for (value in listOf("`inline`", "~~plain")) {
            assertPrivateExport("password: $value\n  private-tail\nordinary prose", listOf(value, "private-tail"), "ordinary prose")
            assertPrivateExport("password: $value, access_token:\n'other-private'\nordinary prose",
                listOf(value, "other-private"), "ordinary prose")
        }
    }
    @Test fun fencedCredentialsStreamBeyondTheLineCapWithoutCollectingTheirBody() {
        val sink = object : Writer() {
            var written = 0
            val tail = StringBuilder()
            override fun write(chars: CharArray, offset: Int, length: Int) {
                written += length
                for (i in offset until offset + length) {
                    if (tail.length == 64) tail.deleteCharAt(0)
                    tail.append(chars[i])
                }
            }
            override fun flush() {}
            override fun close() {}
        }
        ExportRedactor().stream(sink).block(sequence {
            yield("password:\n``")
            yield("`text\n")
            repeat(256) { yield("x".repeat(65_537)) }
            yield("\n``")
            yield("`\nordinary prose")
        })
        assertTrue(sink.written < 20_000)
        assertTrue(sink.tail.endsWith("ordinary prose"))
    }
    @Test fun multipleCredentialFieldsKeepFollowingValuesPrivateInTitleAndBody() {
        assertPrivateExport(
            "{\"password\":\"first-value\",\"access_token\":\n\"second-value-private\"\n}\nordinary prose",
            listOf("first-value", "second-value-private"), "ordinary prose")
        assertPrivateExport(
            "password: \"first-fragment\nlast-fragment\", access_token:\n\"second-value-private\"\nordinary prose",
            listOf("first-fragment", "last-fragment", "second-value-private"), "ordinary prose")
        assertPrivateExport(
            "{\"password\":\"first\\\"quoted-value\",\"access_token\":\n\"second-value-private\"\n}\nordinary prose",
            listOf("quoted-value", "second-value-private"), "ordinary prose")
    }
    @Test fun yamlPlainCredentialContinuationsArePrivateInTitleAndBody() {
        assertPrivateExport(
            "password: first-fragment\n  continuation-private\n\n  final-fragment\nother: ordinary prose",
            listOf("first-fragment", "continuation-private", "final-fragment"), "other: ordinary prose")
    }
    @Test fun oversizedLinesStillTrackSensitiveContextInTitleAndBody() {
        for (padding in listOf(65_530, 65_536, 200_000)) {
            assertPrivateExport(
                " ".repeat(padding) + "-----BEGIN PRIVATE KEY-----\nprivate-pem-body\n-----END PRIVATE KEY-----\nordinary prose",
                listOf("private-pem-body"), "ordinary prose")
            assertPrivateExport(
                "x".repeat(padding) + " access_token:\n\"long-line-value-private\"\nordinary prose",
                listOf("long-line-value-private"), "ordinary prose")
            assertPrivateExport(
                "password" + " ".repeat(padding) + ": first-fragment\n  continuation-private\nordinary prose",
                listOf("first-fragment", "continuation-private"), "ordinary prose")
        }
        val boundary = StringWriter()
        ExportRedactor().stream(boundary).block(sequenceOf(
            " ".repeat(65_536) + "-----BE", "GIN PRIVATE KEY-----\nprivate-pem-body\n-----END PRIVATE KEY-----\nordinary prose"))
        assertFalse(boundary.toString().contains("private-pem-body"))
        assertTrue(boundary.toString().contains("ordinary prose"))
        val unknown = ExportRedactor().text(" ".repeat(65_536) + "-----BEGIN UNRECOGNIZED\nprivate-unknown-body")
        assertFalse(unknown.contains("private-unknown-body"))
        // Feed far more data than the line cap without collecting the input or output.
        val sink = object : Writer() {
            var written = 0
            override fun write(chars: CharArray, offset: Int, length: Int) { written += length }
            override fun flush() {}
            override fun close() {}
        }
        val stream = ExportRedactor().stream(sink)
        stream.block(sequence {
            repeat(256) { yield("x".repeat(65_537)) }
            yield("\nordinary prose")
        })
        assertTrue(sink.written < 20_000)
    }
    private fun assertPrivateExport(input: String, secrets: List<String>, following: String?,
        parts: List<String> = listOf(input), configured: List<String> = emptyList()) = database().use { db ->
        SqliteRunHistory.create(db, "s").use { history ->
            history.append(0, listOf(message(Role.USER, *parts.map { textPart(it) }.toTypedArray())))
            // Both automatic and explicit titles use the same redaction before compaction.
            val legalTitle = input.map { if (it.isWhitespace()) ' ' else it }.joinToString("").takeIf {
                it.codePointCount(0, it.length) <= io.github.bytejuno.thetacore.agent.ledger.SESSION_TITLE_LIMIT
            }?.let(::normalizedSessionTitle)
            for (title in listOfNotNull(input, legalTitle).distinct() + listOf(null)) {
                val out = StringWriter()
                exportSessionMarkdown(history, title, out, ExportRedactor(configured))
                val markdown = out.toString()
                val heading = markdown.substringBefore('\n')
                val body = markdown.substringAfter("## User\n\n")
                for (secret in secrets) {
                    assertFalse(heading.contains(secret), "title leaked $secret")
                    assertFalse(body.contains(secret), "body leaked $secret")
                }
                if (following != null) assertTrue(body.contains(following), "following prose missing")
                assertTrue(heading.length <= 128)
                assertTrue(markdown.length < 1500)
            }
        }
    }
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
