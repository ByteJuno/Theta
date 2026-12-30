package io.github.bytejuno.thetacore.plugin

/** Process-local run bindings. Cold-recovered calls without a binding fail closed. */
internal class RunSkillReader(private val read: suspend (SelectedPluginData, String, String) -> String) {
    private data class Snapshot(val skills: Map<String, DataSkill>, val selections: Map<String, SelectedPluginData>)
    private val runs = mutableMapOf<String, Snapshot>()

    @Synchronized fun bind(runId: String, data: PluginPromptData) {
        val snapshot = Snapshot(data.skills.associateBy { it.id }, data.selections.toMap())
        val previous = runs[runId]
        check(previous == null || previous == snapshot) { "Run skill snapshot changed" }
        runs[runId] = snapshot
    }

    @Synchronized fun release(runId: String) { runs.remove(runId) }

    // Never import metadata from an installation or upgrade that happened after the run began.
    fun index(runId: String, active: Set<SelectedPluginData>): List<DataSkill> {
        val snapshot = synchronized(this) { checkNotNull(runs[runId]) { "Run skill snapshot unavailable" } }
        val eligible = snapshot.selections.filterValues { it in active && it.active(skipPlugins = false) }
        return snapshot.skills.values.filter { skill ->
            val owner = skill.id.substringBefore('/')
            eligible[owner]?.manifest?.id == owner
        }
    }

    suspend fun read(runId: String, id: String, path: String): String {
        val pluginId = skillLocation(id, path).first
        val selection = synchronized(this) {
            val snapshot = runs[runId]
            check(snapshot != null && id in snapshot.skills) { "Run skill snapshot unavailable" }
            checkNotNull(snapshot.selections[pluginId]) { "Run skill package unavailable" }
        }
        return read(selection, id, path)
    }
}
