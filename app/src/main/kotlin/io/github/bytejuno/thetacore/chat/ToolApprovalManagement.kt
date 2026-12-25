package io.github.bytejuno.thetacore.chat

import io.github.bytejuno.thetacore.agent.ledger.*
import io.github.bytejuno.thetacore.plugin.HostToolExecutionService

internal data class ToolApprovalSnapshot(
    val tools: List<FrozenDefinition>,
    val grants: List<PermanentToolGrant>,
    val hasRevocableGrants: Boolean,
)

/** Takes only detached host metadata. No plugin callback or audit mutation. */
internal fun toolApprovalSnapshot(service: HostToolExecutionService, settings: ChatApprovalSettings): ToolApprovalSnapshot =
    service.catalog.gate.withGate {
        val registered = service.catalog.registeredDefinitions(includeScheduled = true)
            .filterNot { io.github.bytejuno.thetacore.agent.execution.CatalogProjection.isCatalogMetaKey(it.toolKey) }
            .associateBy { it.toolKey }
        val tools = (service.ledger.approvalTools()
            .filterNot { io.github.bytejuno.thetacore.agent.execution.CatalogProjection.isCatalogMetaKey(it.toolKey) }
            .associateBy { it.toolKey } + registered).values.sortedBy { it.toolKey }
        val revocable = service.ledger.permanentGrants().filter { it.receiptId !in settings.revokedReceipts }
        val grants = revocable.filter { grant ->
            val current = registered[grant.definition.toolKey]
            !settings.rulesUnavailable &&
                grant.definition.toolKey !in settings.deniedTools &&
                current != null &&
                (maxOf(current.initialRisk, settings.riskOverrides[current.toolKey] ?: Risk.READ) != Risk.ROOT ||
                    settings.allowRootLongTerm) &&
                grant.risk >= maxOf(current.initialRisk,
                    settings.riskOverrides[grant.definition.toolKey] ?: Risk.READ)
        }
        ToolApprovalSnapshot(tools, grants, revocable.isNotEmpty())
    }
