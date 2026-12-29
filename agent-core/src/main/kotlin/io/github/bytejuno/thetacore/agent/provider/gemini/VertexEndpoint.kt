package io.github.bytejuno.thetacore.agent.provider.gemini

import io.github.bytejuno.thetacore.agent.transport.ModelAuthentication
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/** Only canonical Google endpoints may opt into project-scoped bearer authentication. */
data class VertexEndpoint(val project: String = "", val location: String = "global") {
    init {
        require(project.isEmpty() && location == "global" ||
            (project.matches(Regex("[a-z][a-z0-9-]{4,28}[a-z0-9]|[0-9]{1,20}")) &&
                location.matches(Regex("global|us|eu|[a-z]{2,16}-[a-z]{2,24}[0-9]{1,2}"))))
    }
    val express get() = project.isEmpty()
    val baseUrl: String get() {
        val host = when (location) {
            "global" -> "aiplatform.googleapis.com"
            "us", "eu" -> "aiplatform.$location.rep.googleapis.com"
            else -> "$location-aiplatform.googleapis.com"
        }
        val scope = if (express) "" else "/projects/$project/locations/$location"
        return "https://$host/v1$scope/publishers/google"
    }

    companion object {
        fun parse(raw: String): VertexEndpoint? {
            val clean = raw.trim().removeSuffix("/")
            val url = clean.toHttpUrlOrNull() ?: return null
            val path = url.pathSegments
            val endpoint = when {
                path == listOf("v1", "publishers", "google") -> VertexEndpoint()
                path.size == 7 && path[1] == "projects" && path[3] == "locations" ->
                    runCatching { VertexEndpoint(path[2], path[4]) }.getOrNull() ?: return null
                else -> return null
            }
            return endpoint.takeIf { clean == it.baseUrl }
        }

        fun authentication(base: String): ModelAuthentication =
            if (parse(base)?.express == false) ModelAuthentication.BEARER else ModelAuthentication.GEMINI
    }
}
