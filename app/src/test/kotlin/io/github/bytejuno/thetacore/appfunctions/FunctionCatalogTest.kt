package io.github.bytejuno.thetacore.appfunctions

import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class FunctionCatalogTest {
    private suspend fun search(raw: String, rows: List<FunctionFields>) =
        FunctionQuery.parse(raw).page(rows) { it }

    @Test fun exactFunctionAndShortNameWinBeforeTruncation() = runBlocking {
        val broad = (1..90).map { FunctionFields("a.notes", "Notes", "Notes#createDraft$it") }
        val short = FunctionFields("z.notes", "Notes", "Notes#create")
        val exact = FunctionFields("z.notes", "Notes", "create")
        val rows = broad + short + exact
        val page = search("  CREATE  ", rows)
        assertEquals(listOf(exact, short), page.entries.take(2))
        assertEquals(64, page.entries.size)
        assertTrue(page.truncated)
        assertEquals(page, search("create", rows.reversed()))
        assertEquals(short, search("Notes#create", rows).entries.first())
    }

    @Test fun separateTermsCanMatchDifferentFieldsButAllAreRequired() = runBlocking {
        val mixed = FunctionFields("a.example", "日历", "calendar#read", "查询", "事件")
        val direct = mixed.copy(id = "calendar#查询事件", packageName = "z.example")
        val partial = mixed.copy(category = "日期")
        val result = search("事件 查询", listOf(mixed, partial, direct))
        assertEquals(listOf(direct, mixed), result.entries)
        assertFalse(result.truncated)
        assertEquals(listOf(mixed), search("日历 a.example", listOf(mixed, direct)).entries)
    }

    @Test fun providersOnlyRankByExactPackageThenLabelWithoutNewSearchFields() = runBlocking {
        val exact = FunctionFields("example.notes", "笔记")
        val similar = FunctionFields("a.example.notes", "笔记助手")
        val label = FunctionFields("b.example", "example.notes")
        val providers = listOf(similar, label, exact)
        assertEquals(listOf(exact, label, similar), search("Example.Notes", providers).entries)
        assertEquals(listOf(exact, similar), search("笔记", providers).entries)
        assertTrue(search("create", providers).entries.isEmpty())
    }

    @Test fun blankQueriesKeepSourceOrderAndSkipLabels() = runBlocking {
        val rows = (100 downTo 1).toList()
        val page = FunctionQuery.parse("   ").page(rows) { error("unnecessary metadata lookup") }
        assertEquals(rows.take(64), page.entries)
        assertTrue(page.truncated)
    }

    @Test fun scanStaysBoundedEvenWhenLastEligibleRowIsExact() = runBlocking {
        var inspected = 0
        val page = FunctionQuery.parse("read").page((1..4200).toList()) { number ->
            inspected++
            FunctionFields("app.notes", "Read notes", if (number >= 4096) "read" else "list")
        }
        assertEquals(4096, inspected)
        assertEquals(4096, page.entries.first())
        assertTrue(page.truncated)
        assertFalse(page.entries.any { it > 4096 })
    }

    @Test fun cancelledSearchStopsLoadingLabels() = runBlocking {
        var inspected = 0
        val job = launch {
            FunctionQuery.parse("find").page((1..500).toList()) {
                if (++inspected == 3) cancel()
                FunctionFields("app.example", "Find")
            }
        }
        job.join()
        assertTrue(job.isCancelled)
        assertEquals(3, inspected)
    }

    @Test fun longEscapedIdentifiersAreNeverPartiallyEmitted() {
        val rows = (1..64).map { n ->
            buildJsonObject {
                put("package", "example.notes")
                put("function_id", "Notes#$n" + "\\".repeat(490))
            }
        }
        val page = FunctionCatalogPage<JsonElement>(rows, false).fitDiscoveryBudget()
        assertTrue(page.truncated)
        assertTrue(page.entries.size in 1..63)
        assertEquals(rows.take(page.entries.size), page.entries)
        val response = buildJsonObject {
            put("providers_only", false)
            put("functions", JsonArray(page.entries))
            put("truncated", page.truncated)
        }
        assertTrue(response.toString().length <= FUNCTION_REPLY_LIMIT)
        assertTrue(FunctionCatalogPage<JsonElement>(rows.take(1), true).fitDiscoveryBudget().truncated)
        val small = FunctionCatalogPage<JsonElement>(rows.take(1), false)
        assertEquals(small, small.fitDiscoveryBudget())
    }
}
