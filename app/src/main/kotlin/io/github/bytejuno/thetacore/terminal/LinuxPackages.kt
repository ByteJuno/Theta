package io.github.bytejuno.thetacore.terminal

internal enum class LinuxPackage(val tools: List<String>, val alpine: String, val ubuntu: String) {
    PYTHON(listOf("python3", "uv"), "python3 py3-pip py3-virtualenv", "python3 python3-venv"),
    NODE(listOf("node", "npm"), "nodejs npm", "nodejs npm"),
    SSH(listOf("ssh", "ssh-keygen"), "openssh-client", "openssh-client"),
    SSH_SERVER(listOf("sshd", "ssh-keygen"), "openssh-server openssh-sftp-server", "openssh-server");

    fun missing(found: Set<String>) = tools.filterNot(found::contains)

    // The preview and the executor share this exact string. No user text is interpolated.
    fun command(found: Set<String>): String? {
        val install = when {
            "apk" in found && "apt-get" !in found -> "apk add --no-cache $alpine" +
                if (this == SSH_SERVER) " && ssh-keygen -A" else ""
            "apt-get" in found && "apk" !in found -> if (this == SSH_SERVER) aptInstallSshServer(ubuntu) else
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

// Debian package scripts can otherwise start sshd during installation. Install with a temporary
// policy that denies service actions. The no-clobber link leaves an existing site policy intact.
private fun aptInstallSshServer(packages: String): String = """
    apt-get update && (
        set -e
        gate=$(mktemp /usr/sbin/theta-policy-rc.d.XXXXXX)
        policy=/usr/sbin/policy-rc.d
        cleanup() {
            if [ ! -L "${'$'}policy" ] && [ "${'$'}gate" -ef "${'$'}policy" ]; then rm -f -- "${'$'}policy"; fi
            rm -f -- "${'$'}gate"
        }
        trap cleanup 0
        trap 'exit 1' HUP INT TERM
        printf '#!/bin/sh\nexit 101\n' > "${'$'}gate"
        chmod 755 "${'$'}gate"
        ln -T -- "${'$'}gate" "${'$'}policy"
        SYSTEMD_OFFLINE=1 DEBIAN_FRONTEND=noninteractive apt-get install -y $packages
        ssh-keygen -A
    )
""".trimIndent()
