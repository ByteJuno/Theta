# Eta-informed Theta refactoring

## Reference and boundaries

- Reference: https://github.com/ByteJuno/Eta at `c86d5cd` (main).
- Theta starting point: `07ea7a9` (main).
- Eta is a single Android module. Theta already separates `sdk`, `agent-core`,
  host/plugin execution and application UI. Preserve these stronger boundaries;
  do not replace Theta with Eta or migrate users' databases as a side effect.
- Eta uses PolyForm Noncommercial 1.0.0; Theta uses MIT. This work compares
  responsibilities, not source text transplantation. No Eta implementation is
  copied. Any future source reuse needs a separate license/notice review.

## Observations

Eta's `agent/runtime/AgentRuntimeSession.kt` gives one run explicit ownership of
its runtime state and guards terminal publication. Its
`agent/model/AgentContextSession.kt` separates replaceable model context from
append-only transcript and commits a context snapshot before swapping it.
These are useful architectural references, not drop-in implementations for
Theta's ledger, journal, checkpoint and uncertain-effect recovery protocols.

Theta's `ChatSessionOwner.kt` started at 1,226 lines, combining UI projections,
stream buffers, run resources, history selection, approvals and finalization.
Its existing per-session execution maps and application-owned coroutine scope
must remain intact. Moving names alone is not a full runtime redesign.

## Batch 1: runtime/presentation boundary

Implemented:

- `ChatState`: immutable UI projection in its own file; no serialized format change.
- `ChatSessionRun`: run-owned history reference, job, timing, scheduled context
  and stream. The owner still serializes admission and resource hand-off.
- `ChatRunStream`: synchronized, bounded text preview/live tail, request changes,
  retired-request rejection and irreversible close. A new request clears the
  live tail even if its first event contains no text; previously the separate
  cached live-thought value could retain the preceding request's tail.
- Owner delegates stream updates and final cleanup; no changes to provider
  selection, SDK interfaces, tool permissions, history schemas or durable
  recovery. Late-event filtering applies to presentation buffers only; it does
  not claim to redesign entry-channel delivery or durable result publication.

Regression coverage: text/reasoning projection, whitespace, request transitions,
retired events, finish/failure, idempotent close, independent sessions, bounds,
and concurrent callbacks/close. Existing `ChatMultiSessionParallelTest`,
`ChatSessionOwnerTest`, scheduled-run and SDK tests remain integration coverage.

Validation: use Theta's existing GitHub Actions PR Check (compile, unit tests,
lint). No local Gradle or device installation is part of this batch. Test source
presence is not evidence of a passing run; consult the PR's check results.

## Next batches (not implemented here)

1. **Run finalization coordinator:** isolate final outcome, notification delivery,
   history hand-off and queue continuation; inject failures at each boundary.
   Do not let a notification/plugin exception strand active UI state.
2. **Context lifecycle:** isolate proactive compaction, mandatory request limits,
   durable checkpoint commit and retry decisions while preserving ledger/journal
   evidence. Never automatically replay an uncertain side effect.
3. **Timeline projection:** derive UI sections from stable message/call identity,
   keep streaming updates local, preserve tool approval and recovery actions.
4. **Presence routing:** use one foreground/background policy for in-app status,
   floating window and fluid cloud, retaining execution identity for actions.

Keep each batch independently reviewable. Existing model-per-session and chat
readability PRs are not folded into this branch; recheck integration on merge.
