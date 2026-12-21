package com.example.automation

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

data class ProjectEntry(
    val id: String,
    val name: String,
    val targetDevice: String = "WINDOWS_PC",
    val status: String = "Idle",
    val repoOrPath: String = "",
    val lastAction: String = "Registered",
    val updatedAt: Long = System.currentTimeMillis(),
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("name", name)
        .put("targetDevice", targetDevice)
        .put("status", status)
        .put("repoOrPath", repoOrPath)
        .put("lastAction", lastAction)
        .put("updatedAt", updatedAt)

    companion object {
        fun fromJson(obj: JSONObject): ProjectEntry? {
            val name = obj.optString("name").trim()
            if (name.isEmpty()) return null
            val id = obj.optString("id").ifBlank { normalizeId(name) }
            return ProjectEntry(
                id = id,
                name = name,
                targetDevice = obj.optString("targetDevice", "WINDOWS_PC"),
                status = obj.optString("status", "Idle"),
                repoOrPath = obj.optString("repoOrPath", ""),
                lastAction = obj.optString("lastAction", "Registered"),
                updatedAt = obj.optLong("updatedAt", System.currentTimeMillis()),
            )
        }

        fun normalizeId(raw: String): String =
            raw.trim().lowercase(Locale.ROOT)
                .replace(Regex("[^a-z0-9]+"), "_")
                .trim('_')
                .ifBlank { "project" }
    }
}

/**
 * Unified Multi-Project & Device Hub connecting JarvishMasterOrchestrator (8-thread parallel pool)
 * and JarvishPcLink (Windows PC Wi-Fi worker) so Jarvish can track ongoing projects, dispatch
 * remote APK builds, and queue offline work while voice chat remains active.
 */
class JarvishProjectAndDeviceHub(
    context: Context,
    private val orchestrator: JarvishMasterOrchestrator,
    private val pcLink: JarvishPcLink,
) {
    private val appContext: Context = context.applicationContext
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    private val lock = Any()

    fun addOrUpdateProject(
        name: String,
        targetDevice: String = "WINDOWS_PC",
        repoOrPath: String = "",
        status: String = "Ready",
        lastAction: String = "Updated",
    ): ProjectEntry? {
        val cleanedName = name.trim().take(MAX_NAME_LENGTH)
        if (cleanedName.isEmpty()) return null
        val id = ProjectEntry.normalizeId(cleanedName)
        val entry = ProjectEntry(
            id = id,
            name = cleanedName,
            targetDevice = targetDevice.uppercase(Locale.ROOT).ifBlank { "WINDOWS_PC" },
            status = status.ifBlank { "Ready" },
            repoOrPath = repoOrPath.trim().take(200),
            lastAction = lastAction.trim().take(120),
            updatedAt = System.currentTimeMillis(),
        )
        synchronized(lock) {
            val all = readAllUnsafe().toMutableList()
            val idx = all.indexOfFirst { it.id == id }
            if (idx >= 0) {
                all[idx] = entry.copy(
                    repoOrPath = entry.repoOrPath.ifBlank { all[idx].repoOrPath },
                )
            } else {
                all.add(0, entry)
            }
            writeAllUnsafe(all.take(MAX_PROJECTS))
        }
        return entry
    }

    fun listProjects(): List<ProjectEntry> = synchronized(lock) {
        readAllUnsafe().sortedByDescending { it.updatedAt }
    }

    fun findProject(query: String): ProjectEntry? {
        val norm = ProjectEntry.normalizeId(query)
        val lower = query.trim().lowercase(Locale.ROOT)
        return listProjects().firstOrNull { entry ->
            entry.id == norm ||
                entry.name.lowercase(Locale.ROOT) == lower ||
                entry.name.lowercase(Locale.ROOT).contains(lower)
        }
    }

    fun removeProject(nameOrId: String): Boolean {
        val norm = ProjectEntry.normalizeId(nameOrId)
        synchronized(lock) {
            val all = readAllUnsafe()
            val filtered = all.filterNot {
                it.id == norm || it.name.equals(nameOrId.trim(), ignoreCase = true)
            }
            if (filtered.size == all.size) return false
            writeAllUnsafe(filtered)
            return true
        }
    }

    fun formatProjectsSummary(isVoiceMode: Boolean): String {
        val projects = listProjects()
        val pendingCount = orchestrator.getQueuedOfflineJobs().size
        val pcStatus = if (pcLink.hasConfiguredPcUrl()) "PC configured" else "PC unset"

        if (projects.isEmpty()) {
            return if (isVoiceMode) {
                "Sir, abhi koi project registered nahi hai. Queue mein $pendingCount tasks hain."
            } else {
                "Abhi koi project registered nahi hai.\nAdd karne ke liye bolein: \"add project MyApp\"\nDevice status: $pcStatus · Offline queue: $pendingCount tasks."
            }
        }

        return if (isVoiceMode) {
            val top = projects.first()
            "Sir, ${projects.size} projects active hain. Latest ${top.name} (${top.status}). Offline queue mein $pendingCount tasks hain."
        } else {
            buildString {
                append("Active Projects (${projects.size}) · $pcStatus · Queue: $pendingCount\n")
                projects.take(10).forEachIndexed { i, p ->
                    append("${i + 1}. ${p.name} [${p.targetDevice}] — ${p.status} (${p.lastAction})\n")
                }
            }.trim()
        }
    }

    suspend fun triggerProjectBuild(nameOrId: String): Pair<Boolean, String> {
        val project = findProject(nameOrId) ?: addOrUpdateProject(
            name = nameOrId,
            targetDevice = "WINDOWS_PC",
            status = "Building",
            lastAction = "APK build requested",
        ) ?: return false to "Sir, project ka valid naam bataiye."

        val buildCommand = "build apk for ${project.name}"
        return if (pcLink.hasConfiguredPcUrl()) {
            com.example.services.JarvishScreenOffWorkerService.startForTasks(appContext, 1)
            val res = try {
                pcLink.sendToWindowsPcSuspend(buildCommand)
            } finally {
                if (orchestrator.getActiveTaskCount() <= 0 && orchestrator.getQueuedOfflineJobs().isEmpty()) {
                    com.example.services.JarvishScreenOffWorkerService.notifyTasksFinished(appContext)
                }
            }
            if (res.success) {
                addOrUpdateProject(
                    name = project.name,
                    targetDevice = "WINDOWS_PC",
                    repoOrPath = project.repoOrPath,
                    status = "Building on PC",
                    lastAction = res.reply.take(80),
                )
                true to res.reply
            } else {
                orchestrator.enqueueOfflineTask(
                    rawCommand = buildCommand,
                    targetDevice = "WINDOWS_PC",
                    channel = "DEV_BUILD",
                )
                addOrUpdateProject(
                    name = project.name,
                    targetDevice = "WINDOWS_PC",
                    repoOrPath = project.repoOrPath,
                    status = "Queued (Offline)",
                    lastAction = "Saved for PC sync",
                )
                false to "Sir, Windows PC offline tha isliye '${project.name}' build ko offline queue mein save kar liya hai."
            }
        } else {
            orchestrator.enqueueOfflineTask(
                rawCommand = buildCommand,
                targetDevice = "WINDOWS_PC",
                channel = "DEV_BUILD",
            )
            addOrUpdateProject(
                name = project.name,
                targetDevice = "WINDOWS_PC",
                repoOrPath = project.repoOrPath,
                status = "Queued (PC unset)",
                lastAction = "Waiting for Windows PC IP",
            )
            false to "Sir, Windows PC IP unset hai. '${project.name}' build offline queue mein save kar diya hai."
        }
    }

    fun isProjectCommand(lowerCmd: String): Boolean =
        lowerCmd == "list projects" ||
            lowerCmd == "my projects" ||
            lowerCmd == "show projects" ||
            lowerCmd == "project status" ||
            lowerCmd == "projects dikhao" ||
            lowerCmd == "projects status" ||
            lowerCmd.startsWith("add project ") ||
            lowerCmd.startsWith("new project ") ||
            lowerCmd.startsWith("register project ") ||
            lowerCmd.startsWith("project add karo ") ||
            lowerCmd.startsWith("remove project ") ||
            lowerCmd.startsWith("delete project ") ||
            lowerCmd.startsWith("build project ") ||
            lowerCmd.startsWith("project build karo ")

    suspend fun handleCommand(rawCommand: String, isVoiceMode: Boolean): Pair<Boolean, String> {
        val trimmed = rawCommand.trim()
        val lower = trimmed.lowercase(Locale.ROOT)
        return when {
            lower == "list projects" || lower == "my projects" ||
                lower == "show projects" || lower == "project status" ||
                lower == "projects dikhao" || lower == "projects status" -> {
                true to formatProjectsSummary(isVoiceMode)
            }
            lower.startsWith("add project ") || lower.startsWith("new project ") ||
                lower.startsWith("register project ") || lower.startsWith("project add karo ") -> {
                val name = extractAfterPrefix(
                    trimmed,
                    listOf("project add karo ", "register project ", "add project ", "new project "),
                )
                val saved = addOrUpdateProject(
                    name = name,
                    targetDevice = if (lower.contains("phone")) "PHONE_LOCAL" else "WINDOWS_PC",
                    status = "Ready",
                    lastAction = "Added via Jarvish",
                )
                if (saved != null) {
                    true to "Ji Sir, project '${saved.name}' hub mein register ho gaya (${saved.targetDevice})."
                } else {
                    false to "Sir, project ka naam clear nahi tha."
                }
            }
            lower.startsWith("remove project ") || lower.startsWith("delete project ") -> {
                val name = extractAfterPrefix(trimmed, listOf("remove project ", "delete project "))
                val ok = removeProject(name)
                if (ok) {
                    true to "Ji Sir, project '$name' remove kar diya."
                } else {
                    false to "Sir, '$name' naam ka koi project nahi mila."
                }
            }
            lower.startsWith("build project ") || lower.startsWith("project build karo ") -> {
                val name = extractAfterPrefix(trimmed, listOf("project build karo ", "build project "))
                triggerProjectBuild(name)
            }
            else -> false to formatProjectsSummary(isVoiceMode)
        }
    }

    private fun extractAfterPrefix(raw: String, prefixes: List<String>): String {
        val lower = raw.lowercase(Locale.ROOT)
        for (p in prefixes) {
            if (lower.startsWith(p)) {
                return raw.substring(p.length).trim()
            }
        }
        return raw.trim()
    }

    private fun readAllUnsafe(): List<ProjectEntry> = runCatching {
        val arr = JSONArray(prefs.getString(KEY_PROJECTS_JSON, "[]") ?: "[]")
        buildList {
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let(ProjectEntry::fromJson)?.let(::add)
            }
        }
    }.getOrDefault(emptyList())

    private fun writeAllUnsafe(entries: List<ProjectEntry>) {
        val arr = JSONArray()
        entries.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(KEY_PROJECTS_JSON, arr.toString()).apply()
    }

    companion object {
        private const val PREF_NAME = "jarvish_project_hub"
        private const val KEY_PROJECTS_JSON = "projects_json"
        private const val MAX_PROJECTS = 25
        private const val MAX_NAME_LENGTH = 64
    }
}
