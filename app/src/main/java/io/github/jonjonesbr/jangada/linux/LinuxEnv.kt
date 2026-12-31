package io.github.jonjonesbr.jangada.linux

import android.content.Context
import android.net.ConnectivityManager
import android.os.Build
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import io.github.jonjonesbr.jangada.AppSettings
import io.github.jonjonesbr.jangada.agents.AgentCatalog
import io.github.jonjonesbr.jangada.chat.AgyEconomy
import java.io.BufferedReader
import java.io.File
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import io.github.jonjonesbr.jangada.AppExecutors

/**
 * O Linux (Debian) guardado dentro do app: onde ficam as peças e como
 * montar o comando do proot para entrar nele.
 */
class LinuxEnv(context: Context) {

    private val app = context.applicationContext

    /** Contexto do app (para textos traduzidos de quem só recebe o LinuxEnv). */
    val context: Context get() = app
    private val files: File = app.filesDir

    private val bootstrapDir = File(files, "bootstrap")
    private val libDir = File(bootstrapDir, "lib")
    val linuxDir = File(files, "linux")
    val rootfs = File(linuxDir, "rootfs")
    private val sysdataDir = File(linuxDir, "sysdata")
    private val shmDir = File(linuxDir, "shm")
    private val prootTmp = File(linuxDir, "tmp")
    private val rootfsMarker = File(linuxDir, ".rootfs-ok")
    private val baseMarker = File(linuxDir, ".base-ok")

    val proot = File(bootstrapDir, "proot")

    /** Pasta (dentro do Debian: /var/lib/jangada/open) onde chegam os links a abrir. */
    val linkInbox = File(rootfs, "var/lib/jangada/open")

    /** O app pode ler e gravar na memória do celular (Downloads, Documentos...)? */
    val hasStorageAccess: Boolean
        get() = runCatching { File(SHARED_STORAGE).let { it.canRead() && it.canWrite() } }.getOrDefault(false)

    /**
     * Arquitetura do Linux: [assetArch] é a pasta do proot nos assets (nome do Termux), [image] a
     * arquitetura da imagem no Docker Hub e [machine] o que o `uname -m` mostra.
     */
    class Arch(val assetArch: String, val image: String, val machine: String) {
        companion object {
            val ARM64 = Arch("aarch64", "arm64", "aarch64")
            val X86_64 = Arch("x86_64", "amd64", "x86_64")
        }
    }

    /**
     * Arquitetura do Linux deste aparelho, pela ABI principal do Android (a primeira da lista: um
     * aparelho x86_64 que também traduz ARM não pega o proot errado). Null = sem Linux para ele.
     */
    private val arch: Arch? = archFor(Build.SUPPORTED_ABIS?.firstOrNull())

    /** Pasta do proot e das bibliotecas nos assets (ver scripts/fetch-proot.sh). */
    private val assetDir get() = "bootstrap/${arch?.assetArch ?: Arch.ARM64.assetArch}"

    /** Arquitetura da imagem do Debian no Docker Hub (arm64 ou amd64). */
    val imageArchitecture: String get() = arch?.image ?: ARCHITECTURE

    /** O ambiente Linux existe para celulares ARM de 64 bits e aparelhos x86_64 (Chromebooks, emuladores). */
    val isDeviceSupported: Boolean
        get() = arch != null && prootInAssets()

    /** Os assets não mudam com o app aberto: a lista é lida uma vez e guardada. */
    private fun prootInAssets(): Boolean {
        prootInAssetsCache?.let { return it }
        val found = app.assets.list(assetDir)?.contains("proot") == true
        prootInAssetsCache = found
        return found
    }

    val isRootfsReady: Boolean get() = rootfsMarker.exists()
    val isReady: Boolean get() = rootfsMarker.exists() && baseMarker.exists()

    fun markRootfsReady() = rootfsMarker.writeText(IMAGE + "\n")
    fun markBaseReady() = baseMarker.writeText(BASE_PACKAGES + "\n")
    /** Faz a tela de preparação reinstalar só as ferramentas básicas ("Reparar"). */
    fun clearBaseMarker() {
        baseMarker.delete()
    }

    fun clearMarkers() {
        rootfsMarker.delete()
        baseMarker.delete()
    }

    /**
     * Grava a configuração de MCP do Claude Code para uma execução dele e devolve o caminho no Debian (null = nada a
     * gravar). Fica em /run, fora da pasta pessoal, porque pode ter chaves e não deve ir para o backup; quem abriu o
     * agente a apaga com [dropMcpConfig] quando ele fecha.
     */
    fun writeMcpConfig(json: String?): String? {
        if (json == null) return null
        val file = File(rootfs, "$MCP_CONFIG-${java.util.UUID.randomUUID()}.json")
        file.parentFile?.mkdirs()
        if (!file.createNewFile()) throw IOException("mcp")
        Fs.setMode(file.toPath(), 0b110_000_000)
        file.writeText(json)
        return "/" + file.relativeTo(rootfs).path
    }

    fun dropMcpConfig(guestPath: String) {
        val file = File(rootfs, guestPath.removePrefix("/"))
        if (file.name.startsWith(File(MCP_CONFIG).name) && file.parentFile == File(rootfs, MCP_CONFIG).parentFile) file.delete()
    }

    /** Apaga as que sobraram de um processo do app que morreu com o agente aberto (e a única das versões até a 1.55.0). */
    fun clearMcpConfigs(olderThanMs: Long) {
        val prefix = File(MCP_CONFIG).name
        File(rootfs, MCP_CONFIG).parentFile
            ?.listFiles { file -> file.name.startsWith(prefix) && file.lastModified() < olderThanMs }
            ?.forEach { it.delete() }
    }

    /**
     * Apaga o Debian para reinstalar. Com [keepProjects], ~/projetos é guardado antes e a preparação o põe
     * de volta. Lança IOException, sem apagar nada, se não der para guardar.
     */
    @Throws(IOException::class)
    fun erase(keepProjects: Boolean) {
        val kept = KeptProjects(files)
        if (keepProjects) kept.stash(rootfs)
        clearMarkers()
        runCatching { Fs.deleteTree(linuxDir.toPath()) }
        if (!keepProjects) runCatching { kept.discard() }
    }

    /** Devolve os projetos guardados por [erase]; chamado pela preparação com o Debian novo já extraído. */
    @Throws(IOException::class)
    fun restoreKeptProjects() = KeptProjects(files).restore(rootfs)

    /**
     * Como [installBootstrap], mas só quando o app foi instalado ou atualizado
     * desde a última cópia. Abrir o terminal não copia tudo de novo.
     */
    fun installBootstrapIfChanged() {
        // Duas telas podem pedir a cópia ao mesmo tempo (ex.: reabrir o terminal durante a cópia):
        // uma espera a outra e, ao entrar, já encontra a marca desta versão.
        synchronized(bootstrapLock) {
            val installed = appInstalledAt()
            if (installed.isNotEmpty() && proot.exists() && runCatching { bootstrapStamp.readText() }.getOrNull() == installed) return
            installBootstrap()
        }
    }

    /** Quando esta versão do app foi instalada (muda a cada atualização, até nos builds de teste). */
    private fun appInstalledAt(): String = runCatching {
        app.packageManager.getPackageInfo(app.packageName, 0).lastUpdateTime.toString()
    }.getOrDefault("")

    private val bootstrapStamp get() = File(bootstrapDir, ".installed")

    /** Copia proot e bibliotecas dos assets para uma pasta de onde podem ser executados. */
    fun installBootstrap() {
        synchronized(bootstrapLock) {
            val names = app.assets.list(assetDir) ?: return
            libDir.mkdirs()
            for (name in names) {
                val target = if (name.startsWith("lib")) File(libDir, name) else File(bootstrapDir, name)
                val temp = File(target.parentFile, ".$name.tmp")
                app.assets.open("$assetDir/$name").use { input ->
                    temp.outputStream().use { input.copyTo(it) }
                }
                temp.setReadable(true, true)
                temp.setExecutable(true, true)
                // rename por cima funciona mesmo com o proot antigo em execução.
                if (!temp.renameTo(target)) throw java.io.IOException("não consegui instalar $name")
            }
            appInstalledAt().takeIf { it.isNotEmpty() }?.let { bootstrapStamp.writeText(it) }
        }
    }

    /** Variáveis de ambiente do lado Android, para o próprio proot. */
    fun hostEnv(): Array<String> = buildList {
        add("PATH=/system/bin:/system/xbin")
        add("ANDROID_DATA=/data")
        add("ANDROID_ROOT=/system")
        add("LD_LIBRARY_PATH=${libDir.absolutePath}")
        add("PROOT_LOADER=${File(bootstrapDir, "loader").absolutePath}")
        File(bootstrapDir, "loader32").takeIf { it.exists() }?.let { add("PROOT_LOADER_32=${it.absolutePath}") }
        add("PROOT_TMP_DIR=${prootTmp.absolutePath}")
        add("PROOT_L2S_DIR=${File(rootfs, ".l2s").absolutePath}")
    }.toTypedArray()

    /** Comando completo (argv) para rodar [inner] dentro do Debian. */
    fun prootArgv(inner: List<String>): Array<String> {
        listOf(sysdataDir, shmDir, prootTmp, File(rootfs, ".l2s"), File(rootfs, "tmp"), File(rootfs, "root"))
            .forEach { it.mkdirs() }

        val args = mutableListOf(proot.absolutePath)
        args += "--kill-on-exit"
        args += "--link2symlink"
        args += "--sysvipc"
        args += "--kernel-release=\\Linux\\localhost\\${FakeSysData.KERNEL_RELEASE}" +
            "\\${FakeSysData.KERNEL_VERSION}\\${arch?.machine ?: Arch.ARM64.machine}\\localdomain\\-1\\"
        args += "-L"
        args += "--change-id=0:0"
        args += "--rootfs=${rootfs.absolutePath}"
        args += "--cwd=/root"
        args += listOf("--bind=/dev", "--bind=/proc", "--bind=/sys")
        args += "--bind=/dev/urandom:/dev/random"
        if (!File("/dev/fd").exists()) args += "--bind=/proc/self/fd:/dev/fd"
        listOf("stdin", "stdout", "stderr").forEachIndexed { fd, name ->
            if (!File("/dev/$name").exists()) args += "--bind=/proc/self/fd/$fd:/dev/$name"
        }
        args += FakeSysData.bindings(sysdataDir)
        args += "--bind=${shmDir.absolutePath}:/dev/shm"
        // Memória do celular: /sdcard dentro do Debian (e ~/celular aponta para lá).
        if (hasStorageAccess) {
            args += "--bind=/storage"
            args += "--bind=$SHARED_STORAGE:/sdcard"
        }
        args += inner
        return args.toTypedArray()
    }

    /** Shell interativo do Debian, com ambiente limpo (e as chaves de API, para os agentes). */
    fun loginCommand(): List<String> = guestEnv(secrets = true) + listOf("/bin/bash", "--login")

    /**
     * Roda [script] num bash interativo (lê ~/.bashrc, onde instaladores
     * costumam pôr o PATH) e, ao terminar, continua com um shell normal.
     * [secrets] deve ser false para scripts de instalação/desinstalação de terceiros.
     */
    fun sessionScriptCommand(script: String, secrets: Boolean = true, agentId: String? = null): List<String> =
        guestEnv(secrets = secrets, agentId = agentId) + listOf("/bin/bash", "--login", "-i", "-c", script + "\nexec /bin/bash --login")

    /**
     * Igual ao anterior, mas sem terminal: para consultas rápidas do app.
     * Sem as chaves de API por padrão: quem roda aqui são scripts de instalação de terceiros.
     */
    fun bashCommand(script: String, secrets: Boolean = false, agentEnv: Boolean = false, agentId: String? = null): List<String> =
        guestEnv(secrets, agentEnv, agentId) + listOf("/bin/bash", "--login", "-i", "-c", script)

    /** Script não interativo (usado na instalação). Sem as chaves de API. */
    fun scriptCommand(script: String): List<String> =
        guestEnv(secrets = false) + listOf("DEBIAN_FRONTEND=noninteractive", "/bin/sh", "-c", script)

    /**
     * Ambiente limpo do Debian. As chaves de API (SecretStore) só entram se [secrets] for true.
     * [agentEnv] acrescenta as guardas de [AgentEnv] (só para os processos dos agentes: no
     * terminal interativo o usuário precisa do prompt de credencial do git/gh). Com [agentId], só as chaves
     * que esse agente pode receber.
     */
    private fun guestEnv(secrets: Boolean, agentEnv: Boolean = false, agentId: String? = null): List<String> = listOf(
        "/usr/bin/env", "-i",
        "HOME=/root", "USER=root", "LOGNAME=root",
        "LANG=C.UTF-8", "TERM=xterm-256color", "COLORTERM=truecolor", "TMPDIR=/tmp",
        "PATH=/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin",
        "BROWSER=/usr/local/bin/jangada-open",
    ) + (if (agentEnv) AgentEnv.GUARDS else emptyList()) + if (secrets) {
        runCatching { io.github.jonjonesbr.jangada.SecretStore(app).environment(agentId) }.getOrDefault(emptyList())
    } else {
        emptyList()
    }

    /**
     * Roda um script dentro do Debian e entrega a saída linha a linha.
     * [onStart] roda logo depois de o processo iniciar (para guardá-lo e cancelá-lo).
     */
    fun run(script: String, onStart: ((Process) -> Unit)? = null, onLine: (String) -> Unit): Int =
        runArgv(scriptCommand(script), onStart, onLine)

    /** Como [run], mas num bash interativo (enxerga o PATH dos instaladores). */
    fun runBash(
        script: String,
        onStart: ((Process) -> Unit)? = null,
        secrets: Boolean = false,
        agentEnv: Boolean = false,
        agentId: String? = null,
        onLine: (String) -> Unit,
    ): Int = runArgv(bashCommand(script, secrets, agentEnv, agentId), onStart, onLine)

    /**
     * Inicia [script] num bash de login dentro do Debian e devolve o processo
     * (para conversar com ele por stdin/stdout, como faz o chat).
     * [secrets]: se o processo recebe as chaves de API (o chat precisa; o backup não).
     * [agentEnv]: guardas de [AgentEnv]; só o chat dos agentes liga (o terminal do usuário, não).
     */
    fun startProcess(
        script: String,
        interactive: Boolean = false,
        login: Boolean = true,
        secrets: Boolean = true,
        agentEnv: Boolean = false,
        agentId: String? = null,
    ): Process {
        // interactive: lê o ~/.bashrc inteiro, onde alguns instaladores põem o PATH.
        // login = false: shell "limpo", para quando a saída precisa ser só a do comando (backup).
        val bash = when {
            !login -> listOf("/bin/sh", "-c", script)
            interactive -> listOf("/bin/bash", "--login", "-i", "-c", script)
            else -> listOf("/bin/bash", "--login", "-c", script)
        }
        val builder = ProcessBuilder(*prootArgv(guestEnv(secrets, agentEnv, agentId) + bash))
            .directory(files)
        builder.environment().apply {
            clear()
            for (entry in hostEnv()) {
                val (key, value) = entry.split("=", limit = 2)
                put(key, value)
            }
        }
        return builder.start()
    }

    private fun runArgv(inner: List<String>, onStart: ((Process) -> Unit)?, onLine: (String) -> Unit): Int =
        readArgv(inner, onStart) { it.lineSequence().forEach(onLine) }

    internal fun runReader(
        script: String,
        onStart: ((Process) -> Unit)? = null,
        readOutput: (BufferedReader) -> Unit,
    ): Int = readArgv(scriptCommand(script), onStart, readOutput)

    private fun readArgv(inner: List<String>, onStart: ((Process) -> Unit)?, readOutput: (BufferedReader) -> Unit): Int {
        val builder = ProcessBuilder(*prootArgv(inner))
            .directory(files)
            .redirectErrorStream(true)
        builder.environment().apply {
            clear()
            for (entry in hostEnv()) {
                val (key, value) = entry.split("=", limit = 2)
                put(key, value)
            }
        }
        val process = builder.start()
        return try {
            onStart?.invoke(process)
            process.outputStream.close()
            process.inputStream.bufferedReader().use(readOutput)
            process.waitFor()
        } catch (e: IOException) {
            // Leitura cortada (processo morto ou fechado): sai com -1, como Git.run, sem derrubar quem chama.
            -1
        } catch (e: InterruptedException) {
            // Quem chamou foi interrompido: devolve a interrupção à thread e sai com -1.
            Thread.currentThread().interrupt()
            -1
        } finally {
            // Em todos os caminhos (inclusive erro dentro de onLine): não deixa o processo para trás.
            ProcessEnd.later(process)
        }
    }

    /** Ajustes no Debian recém-extraído para ele funcionar dentro do Android. */
    fun applyFixups() {
        val etc = File(rootfs, "etc")
        if (ensureRealDir(etc)) {
            writeReplacing(File(etc, "resolv.conf"), "nameserver 8.8.8.8\nnameserver 8.8.4.4\n")
            writeReplacing(
                File(etc, "hosts"),
                "127.0.0.1   localhost.localdomain localhost\n" +
                    "::1         localhost.localdomain localhost ip6-localhost ip6-loopback\n",
            )
            writeReplacing(File(etc, "hostname"), "localhost\n")
            // O apt tenta trocar para o usuário _apt, o que o proot não emula bem.
            val aptConf = File(etc, "apt/apt.conf.d")
            if (ensureRealDir(aptConf)) {
                writeReplacing(File(aptConf, "99jangada"), "APT::Sandbox::User \"root\";\n")
            }
        }
        refreshIntegration()
    }

    /**
     * Peças que ligam o Debian ao app. Reescritas a cada sessão, então
     * versões novas do app atualizam instalações antigas sem reinstalar.
     * [trustClaude] = false deixa de fora a confiança no Claude Code (que lê
     * o ~/.claude.json); quem chama deve então chamar [trustWorkspaceInClaude].
     * [trustFolder]: pasta do chat (além da raiz) a marcar como confiável.
     * A confiança roda fora do [LOCK], para que a leitura do JSON não segure
     * quem só precisa das peças rápidas (ex.: o terminal na thread principal).
     */
    fun refreshIntegration(trustClaude: Boolean = true, trustFolder: String? = null) {
        writeIntegration()
        applyAgentInstructions()
        if (trustClaude) trustWorkspaceInClaude(trustFolder)
    }

    /**
     * Grava ou tira o bloco de instruções dos agentes (ver AgentInstructions), conforme o ajuste.
     * Só refaz o trabalho quando o ajuste mudou ou quando passou [INSTRUCTIONS_INTERVAL_MS].
     */
    private fun applyAgentInstructions() {
        // O terminal abre sessões na thread principal: lá, a leitura e gravação dos arquivos
        // (e a espera pelo lock) vão para outra thread.
        if (Looper.myLooper() == Looper.getMainLooper()) {
            AppExecutors.io.execute { applyAgentInstructionsNow() }
        } else {
            applyAgentInstructionsNow()
        }
    }

    private fun applyAgentInstructionsNow() {
        runCatching { applyAgentInstructionsLocked() }.onFailure { Log.w(TAG, "instruções dos agentes", it) }
    }

    private fun applyAgentInstructionsLocked() {
        synchronized(INSTRUCTIONS_LOCK) {
            // Lido dentro do lock: com o ajuste trocado duas vezes seguidas, vale o último.
            val settings = AppSettings(app)
            val enabled = settings.agentMemoryTips
            val concision = settings.conciseness
            val calls = settings.agentCalls
            val now = SystemClock.elapsedRealtime()
            val last = instructionsApplied
            if (last != null && last.enabled == enabled && last.concision == concision &&
                last.calls == calls && now - last.at < INSTRUCTIONS_INTERVAL_MS
            ) {
                return
            }
            // AgentCatalog já guarda as receitas em cache: os assets não mudam com o app aberto.
            AgentInstructions.apply(this, AgentCatalog.load(app), enabled, concision, calls)
            instructionsApplied = Stamp(enabled, concision, calls, now)
        }
    }

    /** Parte rápida de [refreshIntegration]: só gravações pequenas, sob o [LOCK]. */
    private fun writeIntegration(): Unit = synchronized(LOCK) {
        val etc = File(rootfs, "etc")
        // Instaladores como o do Claude Code colocam o programa em ~/.local/bin;
        // BROWSER faz os agentes abrirem links pelo app.
        val profileD = File(etc, "profile.d")
        // O preset de economia do agy acrescenta os exports dele ao perfil (só o ajuste geral vale aqui).
        val profile = if (AppSettings(app).agyEconomy != AgyEconomy.OFF) {
            PROFILE_SCRIPT + AgyEconomy.profileExports()
        } else {
            PROFILE_SCRIPT
        }
        if (ensureRealDir(profileD)) writeReplacing(File(profileD, "jangada.sh"), profile)

        // jangada-open: entrega um link ao app. Também atende como xdg-open etc.
        val bin = File(rootfs, "usr/local/bin")
        if (ensureRealDir(bin)) {
            val opener = File(bin, "jangada-open")
            writeReplacing(opener, OPEN_SCRIPT, "755".toInt(8))
            for (alias in listOf("xdg-open", "sensible-browser", "x-www-browser", "www-browser")) {
                val link = File(bin, alias).toPath()
                // Já é o link certo: não mexe (cada sessão passa aqui).
                val upToDate = java.nio.file.Files.isSymbolicLink(link) &&
                    runCatching { java.nio.file.Files.readSymbolicLink(link).toString() == "jangada-open" }.getOrDefault(false)
                if (upToDate) continue
                Fs.deleteTree(link)
                try {
                    java.nio.file.Files.createSymbolicLink(link, java.nio.file.Paths.get("jangada-open"))
                } catch (e: java.nio.file.FileAlreadyExistsException) {
                    // Outra chamada criou o link ao mesmo tempo: já está certo.
                }
            }
            // jangada-agent: o wrapper que inicia os agentes (ver AgentRecipe.wrap). Lido dos assets uma vez.
            val wrapper = jobWrapperCache ?: linuxAsset("jangada-agent")?.also { jobWrapperCache = it }
            if (wrapper != null) {
                writeReplacing(File(bin, "jangada-agent"), wrapper, "755".toInt(8))
            }
            // jangada-call: um agente chama outro (a ponte roda no app, ver CallServer).
            val callScript = callScriptCache ?: linuxAsset("jangada-call")?.also { callScriptCache = it }
            if (callScript != null) {
                writeReplacing(File(bin, "jangada-call"), callScript, "755".toInt(8))
            }
        }
        // tool-env.sh: lido pelo bash não interativo dos agentes (BASH_ENV), dá prioridade aos comandos deles.
        val lib = File(rootfs, "usr/local/lib")
        val jangadaLib = File(lib, "jangada")
        if (ensureRealDir(lib) && ensureRealDir(jangadaLib)) {
            val toolEnv = toolEnvCache ?: linuxAsset("tool-env.sh")?.also { toolEnvCache = it }
            if (toolEnv != null) {
                writeReplacing(File(jangadaLib, "tool-env.sh"), toolEnv, "644".toInt(8))
            }
            val chopHook = agyChopHookCache ?: linuxAsset("agy-chop-hook.mjs")?.also { agyChopHookCache = it }
            if (chopHook != null) {
                writeReplacing(File(jangadaLib, "agy-chop-hook.mjs"), chopHook, "755".toInt(8))
            }
            val ensureChop = ensureChopCache ?: linuxAsset("ensure-chop.sh")?.also { ensureChopCache = it }
            if (ensureChop != null) {
                writeReplacing(File(jangadaLib, "ensure-chop.sh"), ensureChop, "755".toInt(8))
            }
            val agyPlugins = agyPluginsCache ?: linuxAsset("agy-plugins.sh")?.also { agyPluginsCache = it }
            if (agyPlugins != null) {
                writeReplacing(File(jangadaLib, "agy-plugins.sh"), agyPlugins, "755".toInt(8))
            }
            val points = pointsCache ?: linuxAsset("jangada-pontos")?.also { pointsCache = it }
            if (points != null) {
                writeReplacing(File(jangadaLib, "jangada-pontos"), points, "755".toInt(8))
            }
            // Instalador do Codex com download retomável (o pacote tem ~200 MB).
            val codexInstall = codexInstallCache ?: linuxAsset("codex-install.sh")?.also { codexInstallCache = it }
            if (codexInstall != null) {
                writeReplacing(File(jangadaLib, "codex-install.sh"), codexInstall, "755".toInt(8))
            }
        }
        ensureRealDir(linkInbox)
        runCatching { AgyHooks.ensure(rootfs.toPath()) }.onFailure { Log.w(TAG, "hooks do agy", it) }
        runCatching { ChopHooks.ensureAll(rootfs.toPath()) }.onFailure { Log.w(TAG, "hooks do chop", it) }
        runCatching { SearchIgnore.ensure(rootfs.toPath()) }.onFailure { Log.w(TAG, "ignore do rg", it) }
        val chopFilters = chopFiltersCache ?: linuxAsset("chop-filters.yml")?.also { chopFiltersCache = it }
        if (chopFilters != null) {
            runCatching { AgyHooks.ensureChopFilters(rootfs.toPath(), chopFilters) }
                .onFailure { Log.w(TAG, "filtros do chop", it) }
        }

        // Pasta de trabalho dos agentes. Fora da home de propósito: o Claude Code
        // não guarda a confiança na pasta home e perguntaria toda vez.
        ensureRealDir(File(rootfs, "root/$WORKSPACE"))
        if (hasStorageAccess && ensureRealDir(File(rootfs, "root"))) {
            linkPhoneDir(File(rootfs, "root/celular").toPath())
        }

        // DNS da rede ativa (Wi-Fi, dados ou VPN). Sem rede conhecida, fica o que já estava gravado.
        val servers = runCatching {
            app.getSystemService(ConnectivityManager::class.java)?.let { manager ->
                manager.activeNetwork?.let { manager.getLinkProperties(it)?.dnsServers }
            }
        }.getOrNull()
        servers?.let { updateDns(it) }

        // /tmp precisa do "sticky bit" (1777); sem ele o Claude Code desliga recursos.
        for (rel in listOf("tmp", "var/tmp")) {
            if (!prepareTmpDir(rootfs.toPath(), rel) { path, mode ->
                    android.system.Os.chmod(path.toAbsolutePath().toString(), mode)
                }
            ) {
                Log.w(TAG, "pasta $rel ou ancestral é link/inválido; não ajusto permissões")
            }
        }
    }

    /**
     * Regrava o DNS do Debian com os servidores [servers] da rede do celular
     * (ver [resolvConf]). Só escreve se o conteúdo mudou e se a cadeia de pastas é real.
     */
    fun updateDns(servers: List<java.net.InetAddress>): Unit = synchronized(LOCK) {
        if (!writeDnsConf(rootfs.toPath(), servers)) {
            Log.w(TAG, "etc ou ancestral é link/inválido; não gravo resolv.conf")
        }
    }

    /**
     * Apaga restos de versões antigas do app: o servidor de chat do Antigravity
     * (≈1 GB), que elas baixavam. Pode demorar; chame fora da thread principal.
     */
    fun cleanupLegacy() {
        File(rootfs, "root/.local/share/agy-acp").takeIf { it.exists() }?.let { Fs.deleteTree(it.toPath()) }
    }

    /**
     * Põe ~/celular apontando para /sdcard. Pasta vazia é trocada pelo link; pasta com
     * conteúdo ou arquivo comum é guardada ao lado (celular.antigo-...), nunca apagada.
     */
    private fun linkPhoneDir(phone: java.nio.file.Path) {
        val exists = Fs.exists(phone)
        val isLink = exists && java.nio.file.Files.isSymbolicLink(phone)
        val isDir = exists && !isLink && Fs.isDir(phone)
        val isEmpty = isDir && runCatching {
            java.nio.file.Files.list(phone).use { !it.findAny().isPresent }
        }.getOrDefault(false)
        val action = phoneDirAction(exists, isLink, isDir, isEmpty)
        if (action == PhoneDirAction.KEEP_LINK) return
        try {
            when (action) {
                PhoneDirAction.REPLACE_EMPTY -> Fs.deleteTree(phone)
                PhoneDirAction.MOVE_ASIDE -> {
                    val stamp = java.time.LocalDateTime.now().format(java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss"))
                    val moved = moveAsideEntry(phone, stamp)
                    Log.i(TAG, "~/celular tinha conteúdo; guardada em $moved")
                }
                else -> Unit
            }
            java.nio.file.Files.createSymbolicLink(phone, java.nio.file.Paths.get("/sdcard"))
        } catch (e: java.io.IOException) {
            Log.w(TAG, "não consegui preparar ~/celular; deixei como está", e)
        }
    }

    /** Texto do asset linux/[name]; null (com aviso no log) se a leitura falhar. */
    private fun linuxAsset(name: String): String? = runCatching {
        app.assets.open("linux/$name").bufferedReader(Charsets.UTF_8).use { it.readText() }
            .replace("\r\n", "\n").replace("\r", "\n")
    }.onFailure { Log.w(TAG, "não consegui ler o asset $name", it) }.getOrNull()

    /**
     * Garante que [dir] e toda a cadeia até ele dentro do rootfs são pastas reais (sem links
     * simbólicos). Se houver link ou entrada não-diretório, devolve false e registra aviso.
     */
    private fun ensureRealDir(dir: File): Boolean {
        val ok = ensureRealDir(rootfs.toPath(), dir.toPath())
        if (!ok) Log.w(TAG, "pasta ${dir.name} ou ancestral é link/inválido; não gravo nela")
        return ok
    }

    /**
     * Marca a raiz dos projetos (~/projetos) como pasta confiável no Claude Code
     * e, se [extra] for dada, essa pasta também. Sem isso, alternar entre chat e
     * terminal faz o Claude perguntar de novo a cada abertura. Só mexe no
     * arquivo se o Claude Code já tiver sido aberto alguma vez.
     * Lê e grava o JSON (que cresce com o uso): chame fora da thread principal.
     */
    fun trustWorkspaceInClaude(extra: String? = null) {
        synchronized(TRUST_LOCK) {
            val file = File(rootfs, "root/.claude.json")
            // Link não é lido nem alterado: só arquivo comum.
            if (!java.nio.file.Files.isRegularFile(file.toPath(), java.nio.file.LinkOption.NOFOLLOW_LINKS)) return
            val folders = listOfNotNull(Workspace.ROOT, extra?.takeIf { it.isNotBlank() }).distinct()
            // O arquivo pode ser grande: só lê de novo quando ele mudou ou quando falta alguma pasta.
            val signature = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
            // Pastas já marcadas neste mesmo arquivo (se ele mudou, nenhuma conta).
            val previous = if (signature == claudeJsonChecked) claudeTrustedFolders else emptySet()
            if (previous.containsAll(folders)) return
            val json = runCatching { org.json.JSONObject(file.readText()) }.getOrNull() ?: return
            val projects = json.optJSONObject("projects") ?: org.json.JSONObject().also { json.put("projects", it) }
            var changed = false
            for (key in folders) {
                val project = projects.optJSONObject(key) ?: org.json.JSONObject().also { projects.put(key, it) }
                if (!project.optBoolean("hasTrustDialogAccepted")) {
                    project.put("hasTrustDialogAccepted", true)
                    changed = true
                }
            }
            var moved = false
            if (changed) {
                // Nome único, para não colidir com outra gravação; apagado se não virar o arquivo.
                val temp = File.createTempFile(".claude.json.", ".jangada", file.parentFile)
                try {
                    temp.writeText(json.toString(2))
                    moved = temp.renameTo(file)
                } finally {
                    if (!moved) temp.delete()
                }
            }
            // Gravação que falhou não conta como confiada: a próxima chamada tenta de novo.
            if (changed && !moved) return
            claudeJsonChecked = "${file.absolutePath}:${file.length()}:${file.lastModified()}"
            claudeTrustedFolders = previous + folders
        }
    }

    /**
     * Copia para [to] a configuração de MCP e de confiança do Claude que [from] tem no
     * ~/.claude.json (regras em [inheritProject]). Usado quando um trabalho isolado nasce de outro.
     * Mesmas guardas de [trustWorkspaceInClaude]: só arquivo comum, JSON inválido não é mexido e a
     * gravação é atômica. Lê e grava o JSON: chame fora da thread principal.
     */
    fun inheritClaudeProject(from: String, to: String) {
        synchronized(TRUST_LOCK) {
            val file = File(rootfs, "root/.claude.json")
            if (!Files.isRegularFile(file.toPath(), LinkOption.NOFOLLOW_LINKS)) return
            val json = runCatching { org.json.JSONObject(file.readText()) }.getOrNull() ?: return
            if (!inheritProject(json, from, to)) return
            var moved = false
            // Nome único, apagado se não virar o arquivo (mesmo cuidado de trustWorkspaceInClaude).
            val temp = File.createTempFile(".claude.json.", ".jangada", file.parentFile)
            try {
                temp.writeText(json.toString(2))
                moved = temp.renameTo(file)
            } finally {
                if (!moved) temp.delete()
            }
        }
    }

    companion object {
        private const val TAG = "LinuxEnv"

        /** Garante uma cópia do bootstrap por vez no processo (ver [installBootstrapIfChanged]). */
        private val bootstrapLock = Any()

        /** Chaves de `projects[pasta]` que um trabalho novo herda da pasta de origem (ver [inheritProject]). */
        private val INHERITED_PROJECT_KEYS = listOf(
            "mcpServers",
            "enabledMcpjsonServers",
            "disabledMcpjsonServers",
            "enableAllProjectMcpServers",
            "hasTrustDialogAccepted",
        )

        /**
         * Copia de `projects[from]` para `projects[to]` as chaves de [INHERITED_PROJECT_KEYS] que a
         * origem tem e o destino não tem. Nunca sobrescreve o destino. Sem `projects[from]` não muda
         * nada; `projects[to]` só é criada se houver o que copiar. Devolve true se o JSON mudou.
         */
        internal fun inheritProject(json: org.json.JSONObject, from: String, to: String): Boolean {
            val projects = json.optJSONObject("projects") ?: return false
            val origin = projects.optJSONObject(from) ?: return false
            val keys = INHERITED_PROJECT_KEYS.filter { origin.has(it) }
            if (keys.isEmpty()) return false
            val target = projects.optJSONObject(to) ?: org.json.JSONObject()
            var changed = false
            for (key in keys) {
                if (target.has(key)) continue
                target.put(key, origin.get(key))
                changed = true
            }
            if (changed) projects.put(to, target)
            return changed
        }

        /**
         * Garante que [dir] (dentro de [root]) existe como pasta real e toda a cadeia de ancestrais
         * dentro de [root] é de pastas reais, sem seguir nem criar através de links simbólicos.
         */
        internal fun ensureRealDir(root: Path, dir: Path): Boolean {
            val normRoot = root.toAbsolutePath().normalize()
            val normDir = dir.toAbsolutePath().normalize()
            if (!Fs.isDir(normRoot)) return false
            if (normDir == normRoot) return true
            if (!normDir.startsWith(normRoot)) return false
            var current = normRoot
            for (part in normRoot.relativize(normDir)) {
                current = current.resolve(part)
                if (Files.isSymbolicLink(current)) return false
                if (!Fs.exists(current)) {
                    try {
                        Files.createDirectory(current)
                    } catch (_: FileAlreadyExistsException) {
                        // Outra thread criou no intervalo: a checagem de Fs.isDir abaixo decide.
                    } catch (_: IOException) {
                        return false
                    }
                }
                if (!Fs.isDir(current)) return false
            }
            return Fs.isDir(normDir)
        }

        /**
         * Grava [content] em [file]. Se ele já é um arquivo comum com exatamente
         * esse conteúdo, não mexe. Senão, grava num temporário e troca por rename:
         * o destino é substituído como entrada de diretório, sem escrever "através"
         * de um link que o agente tenha criado no meio do caminho.
         */
        internal fun writeReplacing(file: File, content: String, mode: Int? = null) {
            val path = file.toPath()
            val bytes = content.toByteArray()
            // Confere o tamanho antes de ler: um arquivo grande no lugar nunca é o esperado.
            if (Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) &&
                runCatching {
                    Files.size(path) == bytes.size.toLong() &&
                        Files.readAllBytes(path).contentEquals(bytes)
                }.getOrDefault(false)
            ) {
                if (mode != null) Fs.setMode(path, mode)
                return
            }
            val dir = path.parent
            if (dir == null) {
                Fs.deleteTree(path)
                file.writeText(content)
                if (mode != null) Fs.setMode(path, mode)
                return
            }
            val tmp = Files.createTempFile(dir, ".jangada-", ".tmp")
            try {
                Files.write(tmp, bytes)
                if (mode != null) {
                    Fs.setMode(tmp, mode)
                } else {
                    runCatching {
                        Files.setPosixFilePermissions(
                            tmp,
                            java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"),
                        )
                    }
                }
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) Fs.deleteTree(path)
                Files.move(
                    tmp,
                    path,
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                )
            } finally {
                Files.deleteIfExists(tmp)
            }
        }

        /** Atualiza `[root]/etc/resolv.conf` só quando toda a cadeia até `etc` é real. */
        internal fun writeDnsConf(root: Path, servers: List<java.net.InetAddress>): Boolean {
            val etc = root.resolve("etc")
            if (!ensureRealDir(root, etc)) return false
            writeReplacing(etc.resolve("resolv.conf").toFile(), resolvConf(servers))
            return true
        }

        /** Cria e aplica 1777 em `[root]/[relative]` só se toda a cadeia for de pastas reais. */
        internal fun prepareTmpDir(
            root: Path,
            relative: String,
            chmod: (Path, Int) -> Unit,
        ): Boolean {
            val dir = root.resolve(relative)
            if (!ensureRealDir(root, dir)) return false
            if (!Fs.isDir(dir)) return false
            runCatching { chmod(dir, "1777".toInt(8)) }
            return true
        }

        /** Serializa [refreshIntegration]: ele é chamado de várias threads ao mesmo tempo. */
        private val LOCK = Any()

        /** Serializa a leitura e gravação do ~/.claude.json (fora do [LOCK]). */
        private val TRUST_LOCK = Any()

        /** Serializa [applyAgentInstructions] (chamado de várias threads). */
        private val INSTRUCTIONS_LOCK = Any()

        /** Última combinação aplicada (memória ligada?, concisão) e o momento (elapsedRealtime), só com [INSTRUCTIONS_LOCK]. */
        @Volatile private var instructionsApplied: Stamp? = null
        /** Últimos ajustes que entraram no bloco das instruções (ver [INSTRUCTIONS_INTERVAL_MS]). */
        private class Stamp(val enabled: Boolean, val concision: String, val calls: Boolean, val at: Long)

        /** Intervalo mínimo para reaplicar as instruções com o mesmo ajuste. */
        private const val INSTRUCTIONS_INTERVAL_MS = 60_000L

        /** Tamanho e data do ~/.claude.json na última conferência da confiança (só com [TRUST_LOCK]). */
        @Volatile private var claudeJsonChecked: String? = null

        /** Pastas que já estavam marcadas como confiáveis nesse arquivo (só com [TRUST_LOCK]). */
        @Volatile private var claudeTrustedFolders: Set<String> = emptySet()

        /** A lista de assets tem o proot? Lida uma vez (os assets não mudam com o app aberto). */
        @Volatile private var prootInAssetsCache: Boolean? = null

        /** Texto do asset linux/jangada-agent, lido uma vez (nulo até a primeira leitura bem-sucedida). */
        @Volatile private var jobWrapperCache: String? = null
        @Volatile private var callScriptCache: String? = null

        /** Texto do asset linux/tool-env.sh, lido uma vez (nulo até a primeira leitura bem-sucedida). */
        @Volatile private var toolEnvCache: String? = null

        /** Texto do asset linux/agy-chop-hook.mjs, lido uma vez (nulo até a primeira leitura bem-sucedida). */
        @Volatile private var agyChopHookCache: String? = null

        /** Texto do asset linux/ensure-chop.sh, lido uma vez (nulo até a primeira leitura bem-sucedida). */
        @Volatile private var ensureChopCache: String? = null

        /** Texto do asset linux/agy-plugins.sh, lido uma vez (nulo até a primeira leitura bem-sucedida). */
        @Volatile private var agyPluginsCache: String? = null

        /** Texto do asset linux/jangada-pontos, lido uma vez (nulo até a primeira leitura bem-sucedida). */
        @Volatile private var pointsCache: String? = null

        /** Texto do asset linux/codex-install.sh, lido uma vez (nulo até a primeira leitura bem-sucedida). */
        @Volatile private var codexInstallCache: String? = null

        /** Texto do asset linux/chop-filters.yml, lido uma vez (nulo até a primeira leitura bem-sucedida). */
        @Volatile private var chopFiltersCache: String? = null

        /** DNS públicos usados quando a rede do celular não fornece servidores suficientes. */
        private val FALLBACK_DNS = listOf("8.8.8.8", "1.1.1.1")

        /** Limite de "nameserver" que a glibc lê em /etc/resolv.conf. */
        private const val MAX_NAMESERVERS = 3

        /**
         * Conteúdo do /etc/resolv.conf. Usa até 2 servidores da rede do celular
         * (sem loopback, link-local, any-local nem multicast, sem repetir) e
         * completa com 8.8.8.8 e 1.1.1.1 até 3 linhas. Função pura, sem Android.
         */
        fun resolvConf(servers: List<java.net.InetAddress>): String {
            val chosen = mutableListOf<String>()
            for (server in servers) {
                if (server.isLoopbackAddress || server.isLinkLocalAddress ||
                    server.isAnyLocalAddress || server.isMulticastAddress
                ) continue
                // IPv6 com escopo vem como "fe80::1%wlan0": o %escopo não vale no resolv.conf.
                val address = server.hostAddress?.substringBefore('%') ?: continue
                if (address !in chosen) chosen += address
                if (chosen.size == 2) break
            }
            for (fallback in FALLBACK_DNS) {
                if (chosen.size >= MAX_NAMESERVERS) break
                if (fallback !in chosen) chosen += fallback
            }
            return chosen.joinToString("") { "nameserver $it\n" } + "options timeout:2 attempts:2\n"
        }

        /** Arquitetura do Linux para a ABI [abi] do Android, ou null se o app não tem Linux para ela. */
        fun archFor(abi: String?): Arch? = when (abi) {
            "arm64-v8a" -> Arch.ARM64
            "x86_64" -> Arch.X86_64
            else -> null
        }

        const val IMAGE_REPOSITORY = "library/debian"
        const val IMAGE_TAG = "trixie-slim"
        const val IMAGE = "debian:$IMAGE_TAG"
        /**
         * Versão exata da imagem (o índice multiarquitetura de debian:trixie-slim).
         * A tag muda toda semana; o digest garante que toda instalação nova
         * recebe o mesmo Debian. Para atualizar, troque por um digest novo
         * da mesma tag, num commit só disso.
         */
        const val IMAGE_DIGEST = "sha256:f6b08b09a05725f9431502d3b5714f5c4576e82c1a84fa1debe0c24a7e0c3ec4"
        /** Arquitetura padrão da imagem (celulares ARM); a do aparelho é [imageArchitecture]. */
        const val ARCHITECTURE = "arm64"
        const val BASE_PACKAGES = "ca-certificates curl git less nano procps unzip xz-utils"
        /** Pasta (dentro da home do Debian) onde os agentes trabalham. */
        const val WORKSPACE = "projetos"
        private const val MCP_CONFIG = "run/jangada-mcp"
        private const val SHARED_STORAGE = "/storage/emulated/0"

        /**
         * Linha de shell que relê o jangada.sh. Usar depois das esperas da sessão: o bash de login
         * já leu esse arquivo antes da espera, e ele pode ter sido regravado nesse intervalo.
         */
        const val PROFILE_RELOAD = "[ -f /etc/profile.d/jangada.sh ] && . /etc/profile.d/jangada.sh\n"

        private const val PROFILE_SCRIPT =
            "# Gerado pelo Jangada a cada sessão.\n" +
                "# Pastas onde os instaladores dos agentes costumam colocar os programas.\n" +
                "for d in \"\$HOME/.npm-global/bin\" \"\$HOME/.cargo/bin\" \"\$HOME/.bun/bin\" " +
                "\"\$HOME/.opencode/bin\" \"\$HOME/.local/bin\"; do\n" +
                "  case \":\$PATH:\" in *\":\$d:\"*) ;; *) PATH=\"\$d:\$PATH\" ;; esac\n" +
                "done\n" +
                "unset d\n" +
                "export PATH\n" +
                "export BROWSER=/usr/local/bin/jangada-open\n" +
                "export CONTEXT_MODE_MAX_READ_BYTES=8192\n" +
                "export CONTEXT_MODE_MAX_LINE_RANGE=200\n" +
                "[ -n \"\${RIPGREP_CONFIG_PATH-}\" ] || export RIPGREP_CONFIG_PATH=${SearchIgnore.GUEST_RIPGREPRC}\n"

        private const val OPEN_SCRIPT =
            "#!/bin/sh\n" +
                "# Abre um link no Android, pelo app Jangada. Gerado pelo Jangada.\n" +
                "url=\"\$1\"\n" +
                "if [ -z \"\$url\" ]; then echo \"uso: jangada-open URL\" >&2; exit 1; fi\n" +
                "dir=/var/lib/jangada/open\n" +
                "mkdir -p \"\$dir\"\n" +
                "tmp=\$(mktemp \"\$dir/.link.XXXXXX\") || exit 1\n" +
                "printf '%s' \"\$url\" > \"\$tmp\"\n" +
                "mv \"\$tmp\" \"\$dir/link-\$\$-\$(date +%s%N)\"\n"
    }
}

/** O que fazer com a entrada ~/celular antes de criar o link para /sdcard. */
internal enum class PhoneDirAction { CREATE_LINK, KEEP_LINK, REPLACE_EMPTY, MOVE_ASIDE }

/** Decisão pura: não existe → cria; já é link → mantém; pasta vazia → troca; o resto (pasta com conteúdo, arquivo) → guarda ao lado. */
internal fun phoneDirAction(exists: Boolean, isLink: Boolean, isDir: Boolean, isEmpty: Boolean): PhoneDirAction = when {
    !exists -> PhoneDirAction.CREATE_LINK
    isLink -> PhoneDirAction.KEEP_LINK
    isDir && isEmpty -> PhoneDirAction.REPLACE_EMPTY
    else -> PhoneDirAction.MOVE_ASIDE
}

/**
 * Renomeia [entry] para "celular.antigo-[stamp]" na mesma pasta (com -2, -3... se o nome já existir)
 * e devolve o destino. Move o próprio link ou arquivo, sem seguir links. Falha se não der para renomear.
 */
internal fun moveAsideEntry(entry: java.nio.file.Path, stamp: String): java.nio.file.Path {
    val parent = entry.parent ?: throw java.io.IOException("sem pasta-pai: $entry")
    val base = "${entry.fileName}.antigo-$stamp"
    var target = parent.resolve(base)
    var n = 2
    while (Fs.exists(target)) {
        target = parent.resolve("$base-$n")
        n++
    }
    java.nio.file.Files.move(entry, target)
    return target
}
