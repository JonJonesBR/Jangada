package io.github.jonjonesbr.jangada.linux

import io.github.jonjonesbr.jangada.agents.AgentRecipe
import java.net.URI
import org.json.JSONObject

/** Abre PR/MR no repositório vinculado ao origin, usando os CLIs de [Hosting]. */
internal object ReviewRequests {
    data class Repository(val host: Hosting.Host, val hostname: String, val path: String) {
        val endpoint: String
            get() = when (host) {
                Hosting.Host.GITHUB -> "repos/$path"
                Hosting.Host.GITLAB -> "projects/${path.replace("/", "%2F")}"
            }
    }

    data class Draft(val repository: Repository, val branch: String, val base: String, val title: String)
    data class Preparation(val draft: Draft? = null, val error: String = "")
    data class Outcome(val url: String? = null, val error: String = "", val pushed: Boolean = false, val created: Boolean = false)

    private val scpUrl = Regex("""git@([\w.]+):(.+)""")
    private val pathPart = Regex("[A-Za-z0-9_.-]+")

    fun repository(url: String): Repository? {
        val uri = url.trim().let { input ->
            val scp = scpUrl.matchEntire(input)
            val address = if (scp == null) input else "ssh://git@${scp.groupValues[1]}/${scp.groupValues[2]}"
            runCatching { URI(address) }.getOrNull()
        } ?: return null
        if (uri.scheme?.lowercase() !in listOf("https", "ssh") || uri.port != -1 ||
            uri.rawQuery != null || uri.rawFragment != null
        ) return null
        val hostname = uri.host?.lowercase() ?: return null
        val host = when (hostname) {
            "github.com" -> Hosting.Host.GITHUB
            "gitlab.com" -> Hosting.Host.GITLAB
            else -> return null
        }
        val path = uri.rawPath.removePrefix("/").removeSuffix("/").removeSuffix(".git")
        val parts = path.split('/')
        if (parts.size < 2 || (host == Hosting.Host.GITHUB && parts.size != 2) ||
            parts.any { it == "." || it == ".." || !pathPart.matches(it) }
        ) return null
        return Repository(host, hostname, path)
    }

    fun prepare(
        linux: LinuxEnv,
        cwd: String,
        repo: Repository,
        preferredBase: String?,
        cancellation: Cancellation,
    ): Preparation {
        val branch = currentBranch(linux, cwd) ?: return Preparation()
        val subject = Git.run(linux, cwd, "show", "-s", "--format=%s", "HEAD")
        if (subject.code != 0) return Preparation(error = subject.shown)
        val info = Hosting.runCommand(linux, apiScript(repo, repo.endpoint), cancellation::track)
        if (info.code != 0) return Preparation(error = info.shown)
        val defaultBase = jsonField(info, "default_branch") ?: return Preparation()
        return Preparation(Draft(repo, branch, preferredBase ?: defaultBase, subject.output.trim().ifBlank { branch }))
    }

    /**
     * Envia a branch e abre o PR/MR. O [cancellation] encerra o passo em curso e impede os seguintes;
     * se o pedido já tinha chegado ao site, [Outcome.created] diz isso mesmo depois de cancelar.
     */
    fun create(
        linux: LinuxEnv,
        cwd: String,
        draft: Draft,
        base: String,
        title: String,
        body: String,
        cancellation: Cancellation,
    ): Outcome {
        val repo = draft.repository
        val branch = draft.branch
        if (base == branch || title.isBlank() || currentBranch(linux, cwd) != branch ||
            origin(linux, cwd) != repo || origin(linux, cwd, push = true) != repo
        ) return Outcome()

        val validBase = Git.run(linux, cwd, "check-ref-format", "refs/heads/$base")
        if (validBase.code != 0) return Outcome()
        val ref = "refs/heads/$branch"
        if (cancellation.cancelled) return Outcome()
        val push = Git.runCancellable(
            linux, cwd, cancellation::track, *Projects.SAFE_NETWORK, "push", "--no-follow-tags", "--recurse-submodules=no",
            "-u", "origin", "$ref:$ref",
        )
        if (push.code != 0) return Outcome(error = push.shown)
        if (cancellation.cancelled) return Outcome(pushed = true)

        val result = Hosting.runCommand(linux, createScript(repo, branch, base, title, body), cancellation::track)
        if (result.code != 0) return Outcome(error = result.shown, pushed = true)
        val key = if (repo.host == Hosting.Host.GITHUB) "html_url" else "web_url"
        val url = jsonField(result, key)?.takeIf { address ->
            val uri = runCatching { URI(address) }.getOrNull()
            uri?.scheme == "https" && uri.host == repo.hostname && uri.rawUserInfo == null
        }
        return Outcome(url = url, pushed = true, created = true)
    }

    internal fun createScript(repo: Repository, branch: String, base: String, title: String, body: String): String {
        val (route, fields) = when (repo.host) {
            Hosting.Host.GITHUB -> "pulls" to listOf("head=$branch", "base=$base", "body=$body")
            Hosting.Host.GITLAB -> "merge_requests" to listOf("source_branch=$branch", "target_branch=$base", "description=$body")
        }
        return apiScript(repo, "${repo.endpoint}/$route", fields + "title=$title")
    }

    private fun apiScript(repo: Repository, endpoint: String, fields: List<String> = emptyList()): String {
        val args = listOf(repo.host.tool, "api", "--hostname", repo.hostname, endpoint) +
            fields.flatMap { listOf("-f", it) }
        return "GH_PROMPT_DISABLED=1 GITLAB_PROMPT_DISABLED=1 timeout -k 5 60 " +
            args.joinToString(" ", transform = AgentRecipe::q) + " </dev/null"
    }

    private fun jsonField(result: Git.Result, key: String): String? {
        // O bash interativo pode imprimir avisos antes da resposta do CLI.
        val start = result.output.indexOf('{')
        if (start < 0 || result.cut) return null
        return runCatching { JSONObject(result.output.substring(start)).getString(key) }
            .getOrNull()?.takeIf { it.isNotBlank() && it != "null" }
    }

    private fun origin(linux: LinuxEnv, cwd: String, push: Boolean = false): Repository? {
        val flags = if (push) arrayOf("--push", "--all") else emptyArray()
        val result = Git.run(linux, cwd, "remote", "get-url", *flags, "origin")
        return result.takeIf { it.code == 0 && !it.cut }?.output?.let(::repository)
    }

    private fun currentBranch(linux: LinuxEnv, cwd: String): String? {
        val result = Git.run(linux, cwd, "symbolic-ref", "--quiet", "HEAD")
        if (result.code != 0 || result.cut) return null
        val ref = result.output.trim()
        return ref.takeIf { it.startsWith("refs/heads/") }?.removePrefix("refs/heads/")?.let(Git::branchName)
    }
}
