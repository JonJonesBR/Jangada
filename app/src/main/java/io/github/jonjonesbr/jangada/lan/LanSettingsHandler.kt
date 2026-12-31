package io.github.jonjonesbr.jangada.lan

import android.app.ActivityManager
import android.os.StatFs
import android.os.SystemClock
import io.github.jonjonesbr.jangada.AgentLimit
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.MemoryReport
import io.github.jonjonesbr.jangada.SecretStore
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.chat.AcpChat
import io.github.jonjonesbr.jangada.chat.AgentEcosystem
import io.github.jonjonesbr.jangada.chat.AgentRoles
import io.github.jonjonesbr.jangada.chat.AgyEconomy
import io.github.jonjonesbr.jangada.chat.AutoCompact
import io.github.jonjonesbr.jangada.chat.CallStats
import io.github.jonjonesbr.jangada.chat.CallStatsStore
import io.github.jonjonesbr.jangada.chat.CodeMode
import io.github.jonjonesbr.jangada.chat.CodexEconomy
import io.github.jonjonesbr.jangada.chat.CommandCodeEconomy
import io.github.jonjonesbr.jangada.chat.ClaudeEconomy
import io.github.jonjonesbr.jangada.chat.ClaudeModels
import io.github.jonjonesbr.jangada.chat.Conciseness
import io.github.jonjonesbr.jangada.chat.OpenCodeEconomy
import io.github.jonjonesbr.jangada.linux.HeadlessAgent
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.measure
import io.github.jonjonesbr.jangada.terminal.TerminalThemes
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import io.github.jonjonesbr.jangada.AppExecutors

/** Ajustes, chaves, informações de sistema e armazenamento expostos pelo painel LAN. */
internal class LanSettingsHandler(
    private val service: TerminalService,
    private val mainDispatcher: MainThreadDispatcher,
    private val settings: AppSettings,
    private val secretStore: SecretStore,
    private val agentNames: () -> Map<String, String>,
    private val listProjects: () -> JSONArray,
    private val onRefreshIntegration: () -> Unit = { LinuxEnv(service).refreshIntegration() },
) {

    @Volatile private var storageCache: Pair<Long, JSONObject>? = null

    private fun totalMemBytes(): Long = runCatching {
        val info = ActivityManager.MemoryInfo()
        service.getSystemService(ActivityManager::class.java).getMemoryInfo(info)
        info.totalMem
    }.getOrDefault(0L)

    fun getSettings(): JSONObject {
        val names = agentNames()
        val acpArr = JSONArray()
        for ((agent, list) in settings.acpDefaults()) {
            acpArr.put(
                JSONObject()
                    .put("agentId", agent)
                    .put("agentName", names[agent] ?: agent)
                    .put("summary", list.joinToString(" · ") { it.third }),
            )
        }
        // Opções de "Dormir após inatividade" vêm do app para a web não divergir da lista do Android.
        val sleepArr = JSONArray()
        for (minutes in AppSettings.SLEEP_AFTER_MINUTES) sleepArr.put(minutes)
        // Papéis fixos e ajustes do ecossistema dos agentes chamados, na ordem de HeadlessAgent.AGENTS.
        val callRolesArr = JSONArray()
        val callAgentsArr = JSONArray()
        for (id in HeadlessAgent.AGENTS) {
            if (id !in names) continue
            callRolesArr.put(
                JSONObject()
                    .put("agentId", id)
                    .put("agentName", names[id] ?: id)
                    .put("role", settings.callRole(id)),
            )
            val freeModels = when (id) {
                AcpChat.OPENCODE_ID -> settings.openCodeFreeModels
                AcpChat.COMMAND_CODE_ID -> settings.commandCodeFreeModels
                else -> emptySet()
            }
            callAgentsArr.put(
                JSONObject()
                    .put("agentId", id)
                    .put("agentName", names[id] ?: id)
                    .put("enabled", settings.callAgentEnabled(id))
                    .put("quotaCap", settings.callQuotaCap(id))
                    .put("lightModel", settings.callModel(id, AgentRoles.TIER_LIGHT))
                    .put("criticalModel", settings.callModel(id, AgentRoles.TIER_CRITICAL))
                    .put("suggestedModels", JSONArray(AgentEcosystem.suggestedModels(id, freeModels))),
            )
        }
        val callRoleAgentsObj = JSONObject()
        for (roleId in AgentRoles.IDS) {
            callRoleAgentsObj.put(roleId, settings.callRoleAgent(roleId))
        }
        val callStatsToday = CallStats.formatSummary(CallStatsStore(service).snapshot(), names)
        return JSONObject()
            .put("simpleMode", settings.simpleMode)
            .put("enterSends", settings.enterSends)
            .put("askPermissions", settings.askPermissions)
            .put("rememberApproveAll", settings.rememberApproveAll)
            .put("chatModel", settings.chatModel)
            .put("chatModelOptions", JSONArray(ClaudeModels.CHOICES))
            .put("chatEffort", settings.chatEffort)
            .put("chatEffortOptions", JSONArray(AppSettings.CHAT_DEFAULT_EFFORTS))
            .put("chatView", settings.chatView)
            .put("autoCompact", settings.autoCompact)
            .put("autoCompactOptions", JSONArray(AutoCompact.GENERAL))
            .put("codeMode", settings.codeMode)
            .put("maxAgents", settings.maxAgents)
            .put("autoAgents", AgentLimit.auto(totalMemBytes()))
            .put("maxAgentsLimit", AgentLimit.MAX)
            .put("sleepAfterMinutes", settings.sleepAfterMinutes)
            .put("sleepAfterOptions", sleepArr)
            .put("chatStallSeconds", settings.chatStallSeconds)
            .put("chatTextScale", settings.chatTextScale.toDouble())
            .put("conciseness", settings.conciseness)
            .put("claudeEconomy", settings.claudeEconomy)
            .put("openCodeEconomy", settings.openCodeEconomy)
            .put("agyEconomy", settings.agyEconomy)
            .put("codexEconomy", settings.codexEconomy)
            .put("commandCodeEconomy", settings.commandCodeEconomy)
            .put("agentCalls", settings.agentCalls)
            .put("callProfile", settings.callProfile)
            .put("callRoleAgents", callRoleAgentsObj)
            .put("callAgents", callAgentsArr)
            .put("callStatsToday", callStatsToday)
            .put("callRoles", callRolesArr)
            .put("keepCpuAwake", settings.keepCpuAwake)
            .put("keepScreenOn", settings.keepScreenOn)
            .put("showExtraKeys", settings.showExtraKeys)
            .put("hapticOnFinish", settings.hapticOnFinish)
            .put("agentMemoryTips", settings.agentMemoryTips)
            .put("autoClean", settings.autoClean)
            .put("retentionDaysOptions", JSONArray(AppSettings.RETENTION_DAYS))
            .put("attachmentRetentionDays", settings.attachmentRetentionDays)
            .put("claudeRetentionDays", settings.claudeRetentionDays)
            .put("appTheme", settings.appTheme)
            .put("terminalTheme", settings.terminalTheme)
            .put("acpDefaults", acpArr)
            .put("secretNames", JSONArray(secretStore.names()))
    }

    fun updateSettings(patch: JSONObject): JSONObject {
        if (patch.has("simpleMode")) settings.simpleMode = patch.optBoolean("simpleMode", settings.simpleMode)
        if (patch.has("enterSends")) settings.enterSends = patch.optBoolean("enterSends", settings.enterSends)
        if (patch.has("askPermissions")) settings.askPermissions = patch.optBoolean("askPermissions", settings.askPermissions)
        if (patch.has("rememberApproveAll")) settings.rememberApproveAll = patch.optBoolean("rememberApproveAll", settings.rememberApproveAll)
        if (patch.has("chatModel")) {
            val v = patch.optString("chatModel", "").trim()
            if (ClaudeModels.isAllowed(v)) settings.chatModel = v
        }
        if (patch.has("chatEffort")) {
            val v = patch.optString("chatEffort", "").trim().lowercase()
            if (v in AppSettings.CHAT_DEFAULT_EFFORTS) settings.chatEffort = v
        }
        if (patch.has("chatView")) {
            val v = patch.optString("chatView", settings.chatView)
            if (v in CHAT_VIEWS) settings.chatView = v
        }
        if (patch.has("autoCompact")) settings.autoCompact = AutoCompact.normalizeGeneral(patch.optString("autoCompact", AutoCompact.DEFAULT))
        if (patch.has("codeMode")) settings.codeMode = CodeMode.normalizeGeneral(patch.optString("codeMode", CodeMode.OFF))
        if (patch.has("maxAgents")) {
            val v = patch.optInt("maxAgents", 0)
            settings.maxAgents = if (v in 1..AgentLimit.MAX) v else 0
        }
        if (patch.has("sleepAfterMinutes")) {
            val v = patch.optInt("sleepAfterMinutes", 30)
            if (v in AppSettings.SLEEP_AFTER_MINUTES) settings.sleepAfterMinutes = v
        }
        if (patch.has("chatStallSeconds")) {
            settings.chatStallSeconds = patch.optInt("chatStallSeconds", 120).coerceIn(30, 900)
        }
        if (patch.has("chatTextScale")) {
            val v = patch.optDouble("chatTextScale", 1.0).toFloat()
            if (v in AppSettings.CHAT_TEXT_SCALES) settings.chatTextScale = v
        }
        var needsIntegrationRefresh = false
        if (patch.has("conciseness")) {
            settings.conciseness = Conciseness.normalizeGeneral(patch.optString("conciseness", Conciseness.NORMAL))
            needsIntegrationRefresh = true
        }
        if (patch.has("claudeEconomy")) {
            settings.claudeEconomy = ClaudeEconomy.normalizeGeneral(patch.optString("claudeEconomy", ClaudeEconomy.OFF))
        }
        if (patch.has("openCodeEconomy")) {
            settings.openCodeEconomy =
                OpenCodeEconomy.normalizeGeneral(patch.optString("openCodeEconomy", OpenCodeEconomy.OFF))
        }
        if (patch.has("agyEconomy")) {
            settings.agyEconomy = AgyEconomy.normalizeGeneral(patch.optString("agyEconomy", AgyEconomy.OFF))
            needsIntegrationRefresh = true
        }
        if (patch.has("codexEconomy")) {
            settings.codexEconomy = CodexEconomy.normalizeGeneral(patch.optString("codexEconomy", CodexEconomy.OFF))
        }
        if (patch.has("commandCodeEconomy")) {
            settings.commandCodeEconomy =
                CommandCodeEconomy.normalizeGeneral(patch.optString("commandCodeEconomy", CommandCodeEconomy.OFF))
        }
        if (patch.has("agentCalls")) {
            settings.agentCalls = patch.optBoolean("agentCalls", settings.agentCalls)
            needsIntegrationRefresh = true
        }
        if (patch.has("agentMemoryTips")) {
            settings.agentMemoryTips = patch.optBoolean("agentMemoryTips", settings.agentMemoryTips)
            needsIntegrationRefresh = true
        }
        if (needsIntegrationRefresh) refreshAgentIntegration()
        if (patch.has("callRoles")) {
            val roles = patch.optJSONObject("callRoles")
            if (roles != null) {
                for (agentId in roles.keys()) settings.setCallRole(agentId, roles.optString(agentId, ""))
            }
        }
        if (patch.has("callProfile")) {
            settings.callProfile = AgentEcosystem.normalizeProfile(patch.optString("callProfile", AgentEcosystem.PROFILE_BALANCED))
        }
        if (patch.has("callRoleAgents")) {
            val roleAgents = patch.optJSONObject("callRoleAgents")
            if (roleAgents != null) {
                for (roleId in roleAgents.keys()) {
                    if (AgentRoles.byId(roleId) != null) {
                        settings.setCallRoleAgent(roleId, roleAgents.optString(roleId, ""))
                    }
                }
            }
        }
        if (patch.has("callAgents")) {
            val agents = patch.optJSONObject("callAgents")
            if (agents != null) {
                for (agentId in agents.keys()) {
                    if (agentId !in HeadlessAgent.AGENTS) continue
                    val obj = agents.optJSONObject(agentId) ?: continue
                    if (obj.has("enabled")) settings.setCallAgentEnabled(agentId, obj.optBoolean("enabled", true))
                    if (obj.has("quotaCap")) settings.setCallQuotaCap(agentId, obj.optInt("quotaCap", AgentEcosystem.DEFAULT_QUOTA_CAP))
                    if (obj.has("lightModel")) settings.setCallModel(agentId, AgentRoles.TIER_LIGHT, obj.optString("lightModel", ""))
                    if (obj.has("criticalModel")) settings.setCallModel(agentId, AgentRoles.TIER_CRITICAL, obj.optString("criticalModel", ""))
                }
            }
        }
        if (patch.has("keepCpuAwake")) settings.keepCpuAwake = patch.optBoolean("keepCpuAwake", settings.keepCpuAwake)
        if (patch.has("keepScreenOn")) settings.keepScreenOn = patch.optBoolean("keepScreenOn", settings.keepScreenOn)
        if (patch.has("showExtraKeys")) settings.showExtraKeys = patch.optBoolean("showExtraKeys", settings.showExtraKeys)
        if (patch.has("hapticOnFinish")) settings.hapticOnFinish = patch.optBoolean("hapticOnFinish", settings.hapticOnFinish)
        if (patch.has("autoClean")) settings.autoClean = patch.optBoolean("autoClean", settings.autoClean)
        var retentionTightened = false
        val attachmentDays = patch.optInt("attachmentRetentionDays", -1)
        if (attachmentDays in AppSettings.RETENTION_DAYS) {
            if (attachmentDays > 0 && attachmentDays != settings.attachmentRetentionDays) retentionTightened = true
            settings.attachmentRetentionDays = attachmentDays
        }
        val claudeDays = patch.optInt("claudeRetentionDays", -1)
        if (claudeDays in AppSettings.RETENTION_DAYS) {
            if (claudeDays > 0 && claudeDays != settings.claudeRetentionDays) retentionTightened = true
            settings.claudeRetentionDays = claudeDays
        }
        if (retentionTightened) mainDispatcher.run { service.triggerDataExpiration() }
        if (patch.has("appTheme")) {
            val theme = patch.optString("appTheme", "")
            if (theme in APP_THEMES) settings.appTheme = theme
        }
        if (patch.has("terminalTheme")) {
            val theme = patch.optString("terminalTheme", "")
            if (TerminalThemes.names.containsKey(theme)) {
                settings.terminalTheme = theme
                mainDispatcher.run { TerminalThemes.apply(theme) }
            }
        }
        return getSettings().put("ok", true)
    }

    private val integrationLock = Any()
    private var integrationRunning = false
    private var integrationPending = false

    /**
     * Refaz a integração do Linux em segundo plano de forma serializada: a concisão, a economia
     * do agy e as chamadas entre agentes entram no bloco de instruções, como na SettingsActivity.
     */
    private fun refreshAgentIntegration() {
        synchronized(integrationLock) {
            if (integrationRunning) {
                integrationPending = true
                return
            }
            integrationRunning = true
        }
        AppExecutors.io.execute {
            while (true) {
                runCatching { onRefreshIntegration() }
                synchronized(integrationLock) {
                    if (!integrationPending) {
                        integrationRunning = false
                        return@execute
                    }
                    integrationPending = false
                }
            }
        }
    }

    fun clearAcpDefaults(agentId: String): Boolean {
        settings.clearAcpDefaults(agentId)
        return true
    }

    fun putSecret(name: String, value: String): JSONObject {
        val clean = name.trim().uppercase()
        if (!SecretStore.VALID_NAME.matches(clean) || SecretStore.isReserved(clean)) {
            return JSONObject().put("ok", false).put("error", "invalid_name")
        }
        return runCatching {
            secretStore.put(clean, value)
            JSONObject().put("ok", true).put("name", clean)
        }.getOrElse {
            JSONObject().put("ok", false).put("error", "keystore_error")
        }
    }

    fun deleteSecret(name: String): Boolean {
        secretStore.remove(name.trim())
        return true
    }

    fun systemInfo(): JSONObject {
        val linux = LinuxEnv(service)
        val memInfo = ActivityManager.MemoryInfo()
        runCatching { service.getSystemService(ActivityManager::class.java).getMemoryInfo(memInfo) }
        val overview = MemoryReport.Overview(memInfo.totalMem, memInfo.availMem, memInfo.threshold, 0L)
        val stat = runCatching { StatFs(linux.rootfs.path) }.getOrNull()
        val appVersion = runCatching {
            service.packageManager.getPackageInfo(service.packageName, 0).versionName
        }.getOrNull() ?: "?"

        return JSONObject()
            .put("linuxReady", linux.isReady)
            .put("hasStorageAccess", linux.hasStorageAccess)
            .put("appVersion", appVersion)
            .put("cleaningCaches", service.cleaningCaches())
            .put(
                "memory",
                JSONObject()
                    .put("totalBytes", overview.totalBytes)
                    .put("availBytes", overview.availBytes)
                    .put("thresholdBytes", overview.thresholdBytes)
                    .put("agentsBytes", overview.agentsBytes)
                    .put("otherBytes", overview.otherBytes)
                    .put("usableBytes", overview.usableBytes),
            )
            .put(
                "disk",
                stat?.let {
                    JSONObject()
                        .put("totalBytes", it.totalBytes)
                        .put("freeBytes", it.availableBytes)
                } ?: JSONObject.NULL,
            )
            .put("projects", listProjects())
    }

    @Synchronized
    fun systemStorage(): JSONObject {
        val linux = LinuxEnv(service)
        if (!linux.isReady) return JSONObject().put("ok", false).put("error", "linux_not_ready")
        // A varredura do rootfs é cara: chamadas seguidas (e simultâneas, pelo @Synchronized) reaproveitam o resultado.
        storageCache?.let { (at, json) ->
            if (SystemClock.elapsedRealtime() - at < STORAGE_CACHE_MS) return JSONObject(json.toString())
        }
        val b = measure(linux.rootfs) { false }
            ?: return JSONObject().put("ok", false).put("error", "measure_failed")
        val topArr = JSONArray()
        for ((dir, bytes) in b.topDirs) {
            topArr.put(JSONObject().put("path", dir).put("bytes", bytes))
        }
        return JSONObject()
            .put("ok", true)
            .put("linuxBytes", b.linuxBytes)
            .put("projectsBytes", b.projectsBytes)
            .put("conversationsBytes", b.conversationsBytes)
            .put("cachesBytes", b.cachesBytes)
            .put("systemBytes", b.systemBytes)
            .put("topDirs", topArr)
            .also { storageCache = SystemClock.elapsedRealtime() to JSONObject(it.toString()) }
    }

    fun cleanCaches(): JSONObject {
        val latch = CountDownLatch(1)
        var freedKb = 0L
        val started = mainDispatcher.run {
            service.cleanCaches { kb ->
                freedKb = kb
                latch.countDown()
            }
        }
        if (!started) return JSONObject().put("ok", false).put("error", "busy")
        if (!latch.await(90, TimeUnit.SECONDS)) {
            return JSONObject().put("ok", false).put("error", "timeout")
        }
        storageCache = null
        return JSONObject().put("ok", true).put("freedKb", freedKb)
    }

    companion object {
        private const val STORAGE_CACHE_MS = 30_000L
        private val CHAT_VIEWS = setOf(AppSettings.VIEW_DETAILED, AppSettings.VIEW_NORMAL, AppSettings.VIEW_SUMMARY)
        private val APP_THEMES = setOf(AppSettings.THEME_SYSTEM, AppSettings.THEME_LIGHT, AppSettings.THEME_DARK)
    }
}
