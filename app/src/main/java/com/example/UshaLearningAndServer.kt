package com.example

import android.content.Context
import android.content.SharedPreferences
import com.example.ai.UshaRemoteServerClient
import com.example.background.JarvishTaskExecutor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.Locale

data class LearnedSkill(
    val trigger: String,
    val action: String,
)

sealed interface LearningResult {
    data class Learned(val skill: LearnedSkill, val reply: String) : LearningResult
    data class Forgotten(val trigger: String, val reply: String) : LearningResult
    data class Recalled(val skill: LearnedSkill, val reply: String) : LearningResult
    data class Invalid(val reply: String) : LearningResult
    data object NotMatched : LearningResult
}

/**
 * Self-learning command memory and async companion server helper for 1Usha.
 * Stores user-taught voice/text shortcuts (`"seekho <trigger> to <action>"` or
 * `"learn <trigger> to <action>"`) in `1usha_learned_skills` SharedPreferences,
 * and delegates background server tasks to the connection-pooled `UshaRemoteServerClient`
 * configured in Settings (no hardcoded server IPs or tokens).
 */
class UshaLearningAndServer(
    context: Context,
    private val settingsManager: UshaSettingsManager = UshaSettingsManager(context),
    private val remoteServerClient: UshaRemoteServerClient = UshaRemoteServerClient(),
) {
    fun interface TaskCallback {
        fun onReply(voiceReply: String)
    }

    private val memoryPrefs: SharedPreferences = context.applicationContext
        .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)

    private val ioScope = CoroutineScope(SupervisorJob() + JarvishTaskExecutor.dispatcher)

    fun getAllSkills(): List<LearnedSkill> {
        return memoryPrefs.all.entries
            .mapNotNull { (key, value) ->
                val action = value as? String ?: return@mapNotNull null
                if (key.isBlank() || action.isBlank()) null else LearnedSkill(key, action)
            }
            .sortedBy { it.trigger.lowercase(Locale.ROOT) }
    }

    fun saveSkill(rawTrigger: String, rawAction: String): LearnedSkill? {
        val trigger = normalizePhrase(rawTrigger)
        val action = rawAction.trim().replace(MULTI_SPACE_REGEX, " ")
        if (trigger.isEmpty() || action.isEmpty()) return null
        if (trigger.length > MAX_TRIGGER_LENGTH || action.length > MAX_ACTION_LENGTH) return null
        if (normalizePhrase(action) == trigger) return null

        memoryPrefs.edit().putString(trigger, action).apply()
        return LearnedSkill(trigger = trigger, action = action)
    }

    fun removeSkill(rawTrigger: String): Boolean {
        val trigger = normalizePhrase(rawTrigger)
        if (!memoryPrefs.contains(trigger)) return false
        memoryPrefs.edit().remove(trigger).apply()
        return true
    }

    fun clearAllSkills() {
        memoryPrefs.edit().clear().apply()
    }

    /**
     * Evaluates whether [speech] teaches a new skill, forgets an existing skill,
     * or matches a previously taught shortcut.
     */
    fun evaluate(speech: String, preferHindi: Boolean = false): LearningResult {
        val normalized = normalizePhrase(speech)
        if (normalized.isEmpty()) return LearningResult.NotMatched

        // 1. Teaching pattern: "seekho <trigger> to <action>" or "learn <trigger> to <action>"
        val teachSpec = parseTeachCommand(normalized)
        if (teachSpec != null) {
            val (rawTrigger, rawAction, isHindiCommand) = teachSpec
            if (normalizePhrase(rawTrigger) == normalizePhrase(rawAction)) {
                val msg = if (isHindiCommand || preferHindi) {
                    "Sir, trigger aur action alag-alag hone chahiye."
                } else {
                    "The trigger and action need to be different, Sir."
                }
                return LearningResult.Invalid(msg)
            }
            val saved = saveSkill(rawTrigger, rawAction)
                ?: return LearningResult.Invalid(
                    if (isHindiCommand || preferHindi) {
                        "Sir, sahi format bolein: 'seekho gaming mode to open bgmi'."
                    } else {
                        "Please use the format: 'learn gaming mode to open bgmi', Sir."
                    },
                )
            val reply = if (isHindiCommand || preferHindi) {
                "Ji Sir, maine seekh liya hai. Ab jab bhi aap '${saved.trigger}' bolenge, main '${saved.action}' karunga."
            } else {
                "Learned, Sir. Whenever you say '${saved.trigger}', I will run '${saved.action}'."
            }
            return LearningResult.Learned(saved, reply)
        }

        // 2. Forget pattern: "bhool jao <trigger>" or "forget <trigger>"
        val forgetTrigger = parseForgetCommand(normalized)
        if (forgetTrigger != null) {
            val removed = removeSkill(forgetTrigger)
            val reply = if (removed) {
                if (preferHindi || normalized.startsWith("bhool")) {
                    "Ji Sir, maine '$forgetTrigger' apni memory se hata diya hai."
                } else {
                    "Removed '$forgetTrigger' from my learned skills, Sir."
                }
            } else {
                if (preferHindi || normalized.startsWith("bhool")) {
                    "Sir, '$forgetTrigger' naam ki koi memory nahi mili."
                } else {
                    "I didn't find a learned skill named '$forgetTrigger', Sir."
                }
            }
            return LearningResult.Forgotten(forgetTrigger, reply)
        }

        // 3. Recall pattern: exact match on a saved trigger
        val learnedAction = memoryPrefs.getString(normalized, null)
        if (!learnedAction.isNullOrBlank()) {
            val skill = LearnedSkill(trigger = normalized, action = learnedAction)
            val reply = if (preferHindi) {
                "Apni memory se chala raha hoon Sir: $learnedAction"
            } else {
                "Running from memory, Sir: $learnedAction"
            }
            return LearningResult.Recalled(skill, reply)
        }

        return LearningResult.NotMatched
    }

    /**
     * Java-friendly signature matching `UshaLearningAndServer.tryLearnOrRecall(...)`.
     */
    fun tryLearnOrRecall(speech: String, callback: TaskCallback): Boolean {
        return when (val result = evaluate(speech)) {
            is LearningResult.Learned -> {
                callback.onReply(result.reply)
                true
            }
            is LearningResult.Forgotten -> {
                callback.onReply(result.reply)
                true
            }
            is LearningResult.Recalled -> {
                callback.onReply(result.reply)
                true
            }
            is LearningResult.Invalid -> {
                callback.onReply(result.reply)
                true
            }
            LearningResult.NotMatched -> false
        }
    }

    /**
     * Parallel server task execution using the user-configured Companion Server URL & token
     * from Settings, off the Main thread via `UshaRemoteServerClient`.
     */
    fun sendToServerAsync(taskType: String, payload: String, callback: TaskCallback) {
        ioScope.launch {
            val serverUrl = settingsManager.getServerUrl()
            val serverToken = settingsManager.getServerToken()
            if (serverUrl.isBlank()) {
                callback.onReply("Sir, pehle Settings mein Companion Server URL daalein.")
                return@launch
            }
            val result = remoteServerClient.sendTask(
                serverUrl = serverUrl,
                token = serverToken,
                taskType = taskType,
                payload = payload,
            )
            if (result.isError) {
                callback.onReply(result.reply.ifBlank { "Sir, server connect nahi ho paya. URL aur token check karein." })
            } else {
                callback.onReply(result.reply.ifBlank { "Server par kaam ho gaya Sir." })
            }
        }
    }

    private fun parseTeachCommand(normalized: String): Triple<String, String, Boolean>? {
        val (rest, isHindi) = when {
            normalized.startsWith("seekho ") && normalized.contains(" to ") ->
                normalized.removePrefix("seekho ") to true
            normalized.startsWith("sikho ") && normalized.contains(" to ") ->
                normalized.removePrefix("sikho ") to true
            normalized.startsWith("learn ") && normalized.contains(" to ") ->
                normalized.removePrefix("learn ") to false
            else -> return null
        }
        val cleanBody = rest
            .removePrefix("jab main bolu ")
            .removePrefix("when i say ")
            .trim()
        val parts = cleanBody.split(" to ", limit = 2)
        if (parts.size != 2) return null
        return Triple(parts[0].trim(), parts[1].trim(), isHindi)
    }

    private fun parseForgetCommand(normalized: String): String? {
        return when {
            normalized.startsWith("bhool jao ") -> normalized.removePrefix("bhool jao ").trim().takeIf { it.isNotEmpty() }
            normalized.startsWith("forget skill ") -> normalized.removePrefix("forget skill ").trim().takeIf { it.isNotEmpty() }
            normalized.startsWith("forget ") -> normalized.removePrefix("forget ").trim().takeIf { it.isNotEmpty() }
            else -> null
        }
    }

    private fun normalizePhrase(input: String): String =
        input.lowercase(Locale.ROOT)
            .trim()
            .replace(MULTI_SPACE_REGEX, " ")

    companion object {
        const val PREF_NAME = "1usha_learned_skills"
        private const val MAX_TRIGGER_LENGTH = 80
        private const val MAX_ACTION_LENGTH = 240
        private val MULTI_SPACE_REGEX = Regex("\\s+")
    }
}
