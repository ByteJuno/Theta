package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteStatement
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

// Each result row is <= 8 KiB of payload plus ordinal/column/row overhead. Metadata
// has only a UUID, revision, size and SHA-256; no unbounded record field is a SQL column.
internal const val RECORD_CHUNK_SIZE = 8192
private val recordHashPattern = Regex("[0-9a-f]{64}")

internal const val RECORD_BATCH_SIZE = 64
internal data class RecordHeader(val rowId: Long, val id: String, val revision: Long, val size: Long, val hash: String)

// Keep the rowid scan outermost and seek the (call_id, ordinal) primary key for each
// record. No OFFSET, contiguous rowid assumption, or batch-sized payload buffer.
internal fun SQLiteConnection.readRecordBatch(headers: List<RecordHeader>, consume: (RecordHeader, ByteArray) -> Unit) {
    require(headers.size in 1..RECORD_BATCH_SIZE)
    prepare("SELECT i.rowid, ${integerColumn("c.ordinal")}, ${blobColumn("c.bytes", RECORD_CHUNK_SIZE)} " +
        "FROM invocations i CROSS JOIN record_chunks c ON c.call_id=i.call_id " +
        "WHERE i.rowid BETWEEN ? AND ? ORDER BY i.rowid,c.ordinal").use { chunks ->
        chunks.bindLong(1, headers.first().rowId)
        chunks.bindLong(2, headers.last().rowId)
        var positioned = chunks.step()
        for (header in headers) {
            try {
                require(header.id.length <= 36 && header.revision > 0) { "Invalid call identity or revision" }
                // A missing group must fail even if the join returned no rows for it.
                require(positioned && chunks.getLong(0) == header.rowId) { "Missing record chunks" }
                val record = RecordChunks(header.size, header.hash)
                do {
                    record.append(chunks)
                    positioned = chunks.step()
                } while (positioned && chunks.getLong(0) == header.rowId)
                consume(header, record.finish())
            } catch (error: Exception) { throw StoreException("Invalid invocation ${header.id}", cause = error) }
        }
        require(!positioned) { "Unexpected record chunks" }
    }
}

private class RecordChunks(private val size: Long, private val hash: String) {
    init {
        require(size > 0 && hash.matches(recordHashPattern)) { "Invalid record metadata" }
    }
    private val output = ByteArrayOutputStream(minOf(size, RECORD_CHUNK_SIZE.toLong()).toInt())
    private val digest = MessageDigest.getInstance("SHA-256")
    private var count = 0L
    private var ordinal = 0L

    fun append(row: SQLiteStatement) {
        require(row.getLong(1) == ordinal) { "Record chunk order/missing chunk" }
        require(!row.isNull(2)) { "Invalid chunk storage type" }
        val bytes = row.getBlob(2)
        require(count < size && bytes.size.toLong() == minOf(RECORD_CHUNK_SIZE.toLong(), size - count)) { "Record chunk size/extra chunk" }
        digest.update(bytes); output.write(bytes)
        count += bytes.size; ordinal++
    }

    fun finish(): ByteArray {
        require(count == size) { "Incomplete record" }
        require(digest.digest().toHexString() == hash) { "Record checksum mismatch" }
        return output.toByteArray()
    }
}

internal fun SQLiteConnection.writeRecordChunks(id: String, payload: ByteArray, afterChunk: () -> Unit = {}) {
    prepare("DELETE FROM record_chunks WHERE call_id=?").use { it.bindText(1, id); it.step() }
    prepare("INSERT INTO record_chunks(call_id,ordinal,bytes) VALUES(?,?,?)").use {
        var start = 0
        var ordinal = 0L
        while (start < payload.size) {
            val end = start + minOf(RECORD_CHUNK_SIZE, payload.size - start)
            it.bindText(1, id); it.bindLong(2, ordinal++)
            it.bindBlob(3, payload.copyOfRange(start, end)); it.step(); it.reset()
            start = end
            afterChunk()
        }
    }
}
