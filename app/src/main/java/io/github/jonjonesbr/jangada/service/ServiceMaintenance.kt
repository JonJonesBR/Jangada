package io.github.jonjonesbr.jangada.service

import android.content.Context
import android.os.Handler
import android.os.StatFs
import android.util.Log
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.HomeJobsState
import io.github.jonjonesbr.jangada.TerminalService
import io.github.jonjonesbr.jangada.chat.AcpChat
import io.github.jonjonesbr.jangada.chat.ChatDrafts
import io.github.jonjonesbr.jangada.chat.LocalMessageEdits
import io.github.jonjonesbr.jangada.linux.CACHE_CLEAN_SCRIPT
import io.github.jonjonesbr.jangada.linux.CACHE_FREED_PREFIX
import io.github.jonjonesbr.jangada.linux.DataRetention
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.linux.OpenCodeRetention
import io.github.jonjonesbr.jangada.linux.SAFE_CACHE_CLEAN_SCRIPT
import io.github.jonjonesbr.jangada.linux.Setup
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Coordena limpeza manual/automática de caches, remoção seletiva de anexos e expiração por validade.
 * O estado da thread de limpeza de caches vive no `companion object` para sobreviver à recriação
 * do serviço dentro do mesmo processo.
 */
internal class ServiceMaintenance(
    private val context: Context,
    private val main: Handler,
    private val isAgentTaskBusy: () -> Boolean,
    private val isIdleForFullClean: () -> Boolean,
    private val canCleanStoredData: (allowLan: Boolean) -> Boolean,
    private val hasActiveCall: () -> Boolean,
    private val onGoForeground: () -> Unit,
    private val onRunNextQueued: () -> Unit,
    private val onUpdateNotification: () -> Unit,
    private val onLeaveForegroundIfIdle: () -> Unit,
    private val postDelayed: (Runnable, Long) -> Unit = { runnable, delayMs -> main.postDelayed(runnable, delayMs) },
    private val removeCallbacks: (Runnable) -> Unit = { runnable -> main.removeCallbacks(runnable) },
) {
    /** Checagem da limpeza automática (ver [maybeAutoClean]). Só a thread principal mexe. */
    private val autoCleanCheck = object : Runnable {
        override fun run() {
            maybeAutoClean()
            postDelayed(this, AUTO_CLEAN_DELAY_MS)
        }
    }

    // A preferência pode mudar com o serviço já aberto. Tenta novamente quando um trabalho fecha.
    private val retentionCheck = object : Runnable {
        override fun run() {
            maybeExpireData()
            postDelayed(this, AUTO_CLEAN_DELAY_MS)
        }
    }

    private var retentionCancellation: AtomicBoolean? = null
    private var lastRetentionAttemptAt = 0L

    val hasActiveRetention: Boolean get() = retentionCancellation != null

    fun isCleaningCaches(): Boolean = cacheCleanerRunning

    fun cancelRetention() {
        retentionCancellation?.set(true)
    }

    fun scheduleAutoClean() {
        removeCallbacks(autoCleanCheck)
        postDelayed(autoCleanCheck, AUTO_CLEAN_DELAY_MS)
    }

    fun scheduleRetention() {
        postDelayed(retentionCheck, AUTO_CLEAN_DELAY_MS)
    }

    fun stopCallbacks() {
        cancelRetention()
        removeCallbacks(autoCleanCheck)
        removeCallbacks(retentionCheck)
    }

    /**
     * Serviço recriado com o processo vivo: se a instância anterior deixou uma limpeza rodando,
     * entra em primeiro plano e acompanha até o fim.
     */
    fun reattachRunningCleanupIfNeeded() {
        val leftover = cacheCleaner
        if (isCleaningCaches() && leftover != null) {
            onGoForeground()
            thread(name = "jangada-limpeza-espera") {
                runCatching { leftover.join() }
                main.post {
                    onRunNextQueued()
                    onUpdateNotification()
                    onLeaveForegroundIfIdle()
                }
            }
        }
    }

    fun joinCacheCleaner(timeoutMs: Long = 60_000L) {
        cacheCleaner?.let { runCatching { it.join(timeoutMs) } }
    }

    fun cleanCaches(done: (freedKb: Long) -> Unit): Boolean =
        cleanCachesScript(CACHE_CLEAN_SCRIPT, done)

    private fun cleanSafeCaches(done: (freedKb: Long) -> Unit): Boolean =
        cleanCachesScript(SAFE_CACHE_CLEAN_SCRIPT, done)

    private fun cleanCachesScript(script: String, done: (freedKb: Long) -> Unit): Boolean = runCleanup(
        work = { linux ->
            var freedKb = 0L
            // Refaz o PATH sem mexer no ~/.claude.json de um chat que pode estar aberto.
            linux.refreshIntegration(trustClaude = false)
            linux.runBash(script) { line ->
                if (line.startsWith(CACHE_FREED_PREFIX)) {
                    freedKb = line.removePrefix(CACHE_FREED_PREFIX).trim().toLongOrNull() ?: 0L
                }
            }
            freedKb
        },
        done = done,
    )

    /** As duas limpezas compartilham a fila, a notificação e a espera antes de restaurar o Linux. */
    private fun runCleanup(work: (LinuxEnv) -> Long, done: (Long) -> Unit): Boolean {
        if (isCleaningCaches() || isAgentTaskBusy()) return false
        cacheCleanerRunning = true
        // Pedido em segundo plano (limpeza automática), o Android pode recusar o primeiro plano: sem a marca presa.
        try {
            onGoForeground()
        } catch (e: RuntimeException) {
            cacheCleanerRunning = false
            return false
        }
        val worker = thread(start = false, name = "jangada-limpeza") {
            val freed = runCatching { work(LinuxEnv(context)) }.getOrElse {
                Log.w(TAG, "limpeza", it)
                0L
            }
            // A marca cai antes do post: a fila da thread principal já pode andar.
            cacheCleanerRunning = false
            main.post {
                onRunNextQueued()
                done(freed)
                onUpdateNotification()
                onLeaveForegroundIfIdle()
            }
        }
        cacheCleaner = worker
        worker.start()
        return true
    }

    private fun maybeAutoClean() {
        val settings = AppSettings(context)
        if (!settings.autoClean) return
        val linux = LinuxEnv(context)
        if (!runCatching { linux.isReady }.getOrDefault(false)) return
        if (Setup.state is Setup.State.Running || isCleaningCaches() || isAgentTaskBusy()) return
        val lowSpace = runCatching {
            HomeJobsState.isLowSpace(StatFs(linux.rootfs.path).availableBytes)
        }.getOrDefault(false)
        val interval = if (lowSpace) LOW_SPACE_CLEAN_INTERVAL_MS else AUTO_CLEAN_INTERVAL_MS
        val now = System.currentTimeMillis()
        val last = settings.lastAutoCleanAt
        // Relógio que voltou (last no futuro) também conta como vencido, em vez de travar a limpeza.
        if (last in 1..now && now - last < interval) return
        // Grava antes de começar: se a limpeza falhar, não tenta de novo em loop.
        settings.lastAutoCleanAt = now
        if (isIdleForFullClean()) cleanCaches { } else cleanSafeCaches { }
    }

    /** Remove só os anexos selecionados e preserva os que estiverem em rascunhos. */
    fun deleteAttachments(
        files: List<DataRetention.AttachmentFile>,
        fromLan: Boolean = false,
        done: (Long) -> Unit,
    ): Boolean {
        if (!canCleanStoredData(fromLan)) return false
        val cancelled = AtomicBoolean(false)
        val started = runCleanup(
            work = { linux ->
                val protected = ChatDrafts(context).pendingAttachmentPaths()
                DataRetention.deleteAttachments(linux.rootfs, files, protected) {
                    cancelled.get() || hasActiveCall()
                }
            },
            done = { deleted ->
                retentionCancellation = null
                done(deleted)
            },
        )
        if (started) retentionCancellation = cancelled
        return started
    }

    /** Pede para aplicar a validade agora (ex.: logo após o usuário encurtar o prazo nas configurações). */
    fun triggerDataExpiration() {
        lastRetentionAttemptAt = 0L
        maybeExpireData()
    }

    /** Validade de dados, independente da limpeza de caches. Nunca começa com um trabalho aberto. */
    fun maybeExpireData() {
        val settings = AppSettings(context)
        val attachmentDays = settings.attachmentRetentionDays
        val claudeDays = settings.claudeRetentionDays
        if (attachmentDays == 0 && claudeDays == 0) return
        val now = System.currentTimeMillis()
        val last = settings.lastAutoRetentionAt
        if (last in 1..now && now - last < AUTO_CLEAN_INTERVAL_MS) return
        if (lastRetentionAttemptAt in 1..now && now - lastRetentionAttemptAt < RETENTION_RETRY_COOLDOWN_MS) return
        if (!canCleanStoredData(false)) return
        if (!runCatching { LinuxEnv(context).isReady }.getOrDefault(false)) return

        lastRetentionAttemptAt = now
        val cancelled = AtomicBoolean(false)
        val canExpire = {
            !cancelled.get() && !hasActiveCall() &&
                attachmentDays == settings.attachmentRetentionDays &&
                claudeDays == settings.claudeRetentionDays
        }
        val started = runCleanup(
            work = { linux ->
                val protected = if (attachmentDays > 0) ChatDrafts(context).pendingAttachmentPaths() else emptySet()
                val edits = LocalMessageEdits(context)
                DataRetention.clean(
                    linux.rootfs, now, attachmentDays, claudeDays, protected,
                    onClaudeDeleted = { edits.removeConversations(TerminalService.CLAUDE, listOf(it)) },
                ) { !canExpire() }
                if (claudeDays > 0) {
                    val cutoff = now - TimeUnit.DAYS.toMillis(claudeDays.toLong())
                    edits.removeConversations(AcpChat.OPENCODE_ID, expireOpenCode(linux, cutoff) { !canExpire() })
                }
                0L
            },
            done = {
                retentionCancellation = null
                if (canExpire()) settings.lastAutoRetentionAt = now
            },
        )
        if (started) retentionCancellation = cancelled
    }

    /** Conversas do OpenCode atual, que ficam no banco dele. Devolve os ids das apagadas. */
    private fun expireOpenCode(linux: LinuxEnv, cutoff: Long, cancelled: () -> Boolean): List<String> {
        // Sem o banco, não há o que apagar: nem abre o OpenCode.
        if (!File(linux.rootfs, "root/.local/share/opencode/opencode.db").isFile) return emptyList()
        return OpenCodeRetention.clean(cutoff, cancelled) { command ->
            val output = StringBuilder()
            linux.runBash(command) { output.append(it).append('\n') } to output.toString()
        }
    }

    companion object {
        private const val TAG = "Jangada"
        /** Limpeza automática: no máximo uma por dia, conferida a cada 2 min com o serviço vivo. */
        private const val AUTO_CLEAN_INTERVAL_MS = 24L * 60 * 60 * 1000
        private const val LOW_SPACE_CLEAN_INTERVAL_MS = 60L * 60 * 1000
        private const val AUTO_CLEAN_DELAY_MS = 2L * 60 * 1000
        private const val RETENTION_RETRY_COOLDOWN_MS = 30L * 1000

        /**
         * Limpeza dos caches (cleanCaches). Fica no companion para a instância nova (serviço recriado
         * com o processo vivo) saber que a antiga ainda limpa.
         */
        @Volatile
        private var cacheCleaner: Thread? = null

        /** true da largada da limpeza até a thread cair; a marca cai antes do post para a thread principal. */
        @Volatile
        private var cacheCleanerRunning = false
    }
}
