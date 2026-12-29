package io.github.bytejuno.thetacore.terminal

internal enum class LinuxPackage(val tools: List<String>, val alpine: String, val ubuntu: String) {
    PYTHON(listOf("python3", "uv"), "python3 py3-pip py3-virtualenv", "python3 python3-venv"),
    NODE(listOf("node", "npm"), "nodejs npm", "nodejs npm"),
    SSH(listOf("ssh", "ssh-keygen"), "openssh-client", "openssh-client");

    fun missing(found: Set<String>) = tools.filterNot(found::contains)

    // The preview and the executor share this exact string. No user text is interpolated.
    fun command(found: Set<String>): String? {
        val install = when {
            "apk" in found && "apt-get" !in found -> "apk add --no-cache $alpine"
            "apt-get" in found && "apk" !in found ->
                "apt-get update && DEBIAN_FRONTEND=noninteractive apt-get install -y $ubuntu"
            else -> return null
        }
        val uv = if (this == PYTHON && "uv" !in found)
            (if ("apk" in found) " && virtualenv /opt/theta-uv" else " && python3 -m venv /opt/theta-uv") +
                " && /opt/theta-uv/bin/pip install uv" +
                " && mkdir -p /usr/local/bin && ln -s /opt/theta-uv/bin/uv /usr/local/bin/uv"
        else ""
        return "cd / && $install$uv && " + tools.joinToString(" && ") { "command -v $it" }
    }
}
