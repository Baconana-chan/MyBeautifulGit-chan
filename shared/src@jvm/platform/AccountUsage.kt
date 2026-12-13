package org.baconana.mybeautifulgit_chan.platform

import java.io.File

/** One known repository whose adapter settings reference a provider account. */
data class AccountRepositoryUsage(
    val name: String,
    val path: String,
    val bindingCount: Int,
    val activeBindings: Int,
)

/**
 * Finds where a global account is referenced by repository bindings.
 *
 * Only repositories the app already knows are scanned: open tabs, the recent
 * list and the current repository. A repository is counted once even with
 * several bindings, and inactive bindings still count because removing the
 * account would affect them.
 */
object AccountUsage {
    fun known(excludeRoot: String? = null): Map<String, List<AccountRepositoryUsage>> {
        val roots = buildList {
            addAll(runCatching { RepositorySessionStore().load().repositories }.getOrDefault(emptyList()))
            addAll(runCatching { RecentRepos().load() }.getOrDefault(emptyList()))
        }
        return scan(roots, excludeRoot)
    }

    fun scan(
        roots: List<String>,
        excludeRoot: String? = null,
    ): Map<String, List<AccountRepositoryUsage>> {
        val excluded = excludeRoot?.let(::canonical)
        val seen = mutableSetOf<String>()
        val found = linkedMapOf<String, MutableList<AccountRepositoryUsage>>()
        roots.forEach { raw ->
            val root = runCatching { File(raw.trim()).canonicalFile }.getOrNull() ?: return@forEach
            if (!root.isDirectory || !seen.add(canonical(root.path))) return@forEach
            if (excluded != null && canonical(root.path) == excluded) return@forEach
            val common = commonDir(root) ?: return@forEach
            val bindings = runCatching {
                AdapterStore.forRepository(common.path).load().bindings
            }.getOrDefault(emptyList())
            bindings.filter { !it.connectionId.isNullOrBlank() }
                .groupBy { it.connectionId!! }
                .forEach { (connectionId, matches) ->
                    found.getOrPut(connectionId) { mutableListOf() } += AccountRepositoryUsage(
                        name = root.name.ifBlank { root.path },
                        path = root.path,
                        bindingCount = matches.size,
                        activeBindings = matches.count { it.active },
                    )
                }
        }
        return found.mapValues { (_, repositories) ->
            repositories.sortedWith(compareBy({ it.name.lowercase() }, { it.path.lowercase() }))
        }
    }

    private fun commonDir(root: File): File? {
        val dotGit = File(root, ".git")
        if (dotGit.isDirectory) return dotGit
        if (!dotGit.isFile) {
            // A bare repository keeps HEAD and objects directly in its root.
            return root.takeIf { File(it, "HEAD").isFile && File(it, "objects").isDirectory }
        }
        val line = runCatching { dotGit.bufferedReader().use { it.readLine() } }
            .getOrNull()?.trim().orEmpty()
        if (!line.startsWith("gitdir:")) return null
        val raw = line.removePrefix("gitdir:").trim()
        if (raw.isEmpty()) return null
        val gitDir = runCatching {
            File(raw).let { if (it.isAbsolute) it else File(root, raw) }.canonicalFile
        }.getOrNull() ?: return null
        if (!gitDir.isDirectory) return null
        val common = runCatching {
            val value = File(gitDir, "commondir").takeIf { it.isFile }
                ?.bufferedReader()?.use { it.readLine() }?.trim().orEmpty()
            if (value.isEmpty()) null else File(gitDir, value).canonicalFile
        }.getOrNull()
        return common?.takeIf { it.isDirectory } ?: gitDir
    }

    private fun canonical(path: String): String =
        runCatching { File(path).canonicalPath }.getOrDefault(File(path).absolutePath)
}
