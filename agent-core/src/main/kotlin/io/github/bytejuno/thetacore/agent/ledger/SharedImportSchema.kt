package io.github.bytejuno.thetacore.agent.ledger

import androidx.sqlite.SQLiteConnection

/** Content-free delivery identities outlive session deletion; draft content still cascades. */
internal fun createSharedImportSchema(db: SQLiteConnection) {
    db.execute("""CREATE TABLE shared_import_receipts (
        request_id TEXT PRIMARY KEY NOT NULL, session_id TEXT NOT NULL) WITHOUT ROWID""")
    db.execute("""INSERT INTO shared_import_receipts(request_id,session_id)
        SELECT id,session_id FROM composer_parts WHERE kind='share'""")
    db.execute("DELETE FROM composer_parts WHERE kind='share'")
}
