package io.github.jonjonesbr.jangada.linux

import java.io.File
import java.io.IOException
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path
import java.nio.file.Paths
import java.nio.file.SimpleFileVisitor
import java.nio.file.attribute.BasicFileAttributes

/*
 * Quanto cada parte do Linux ocupa, para a tela inicial mostrar "o que ocupa espaço".
 * Os caminhos são relativos ao rootfs (o Debian guardado no app). Para ajustar,
 * mexa só nas listas abaixo.
 */

/** Pastas dos projetos do usuário (~/projetos). */
private val PROJECT_DIRS = listOf("root/projetos")

/**
 * Conversas que os agentes guardam (cada um numa pasta própria; arquivo exato também vale).
 * Hermes (NousResearch/hermes-agent, HERMES_HOME padrão ~/.hermes): sessions/ e o banco state.db
 * (com os arquivos -wal e -shm do SQLite). oh-my-pi (can1357/oh-my-pi, agentDir padrão
 * ~/.omp/agent): sessions/. agy (Antigravity): conversations/ e brain/ em ~/.gemini/antigravity-cli.
 * OpenCode atual: o banco opencode.db (com -wal e -shm).
 */
private val CONVERSATION_DIRS = listOf(
    "root/.claude/projects",
    "root/.codex/sessions",
    "root/.codex/archived_sessions",
    "root/.local/share/opencode/storage",
    "root/.local/share/opencode/opencode.db",
    "root/.local/share/opencode/opencode.db-wal",
    "root/.local/share/opencode/opencode.db-shm",
    "root/.gemini/antigravity-cli/conversations",
    "root/.gemini/antigravity-cli/brain",
    "root/.qwen/tmp",
    "root/.pi/agent/sessions",
    "root/.hermes/sessions",
    "root/.hermes/state.db",
    "root/.hermes/state.db-wal",
    "root/.hermes/state.db-shm",
    "root/.omp/agent/sessions",
)

/**
 * Caches que a limpeza apaga com rm -rf: arquivos baixados que os programas baixam de novo
 * quando precisam, e o log do Claude Code. Os .deb do apt ficam em [APT_CACHE_DIR] (apt-get clean).
 */
private val CACHE_DIRS = listOf(
    "root/.npm/_cacache",
    "root/.cache/pip",
    "root/.cache/uv",
    "root/.bun/install/cache",
    "root/.cache/claude-cli-nodejs",
    "root/.gemini/antigravity-cli/cache",
    "root/.gemini/antigravity-cli/updater",
    "root/.gemini/antigravity-cli/crashes",
    "root/.hermes/cache",
    "root/.hermes/audio_cache",
    "root/.codex/cache",
    "root/.gradle/daemon",
    "root/.gradle/caches",
    "root/.gradle/wrapper/dists",
)

/** Pastas de runtime deixadas pelo Hermes quando o agente já foi desinstalado (mantém config/login/sessões). */
private val ORPHANED_HERMES_DIRS: Set<Path> = setOf(
    Paths.get("root/.hermes/tools"),
    Paths.get("root/.hermes/installs"),
)

/** Binários que indicam que o Hermes ainda está instalado no rootfs (sem seguir links). */
private val HERMES_BIN_MARKERS: List<Path> = listOf(
    Paths.get("root/.hermes/hermes-agent/.hermes/bin/hermes"),
    Paths.get("root/.local/bin/hermes"),
    Paths.get("usr/local/bin/hermes"),
)

/**
 * Pastas de runtime do Hermes que podem ser apagadas porque o binário do Hermes não está instalado.
 * Nunca toca em configurações, credenciais nem conversas do Hermes.
 */
internal fun orphanedHermesDirs(root: Path): Set<Path> {
    if (HERMES_BIN_MARKERS.any { Files.exists(root.resolve(it), LinkOption.NOFOLLOW_LINKS) }) return emptySet()
    return ORPHANED_HERMES_DIRS.filterTo(LinkedHashSet()) {
        Files.exists(root.resolve(it), LinkOption.NOFOLLOW_LINKS)
    }
}

private const val APT_CACHE_DIR = "var/cache/apt/archives"

/** Pastas temporárias de navegador (chromium-headless/scoped_dir*), deixadas para trás pelos testes. */
private val CHROMIUM_TEMP_DIR: Path = Paths.get("root/.cache/chromium-headless")

/**
 * Pastas de agente em /tmp (nome → quantos níveis abaixo da pasta formam uma unidade de limpeza).
 * claude-0/<projeto>/<sessão> = 2; opencode/<x> = 1. As outras entradas de /tmp são a própria entrada.
 * A limpeza usa esta mesma tabela (o script é gerado daqui; ver [tmpUnitKey]).
 */
private val TMP_AGENT_DEPTHS: Map<String, Int> = linkedMapOf("claude-0" to 2, "commandcode-0" to 2, "opencode" to 1)

/**
 * Ferramenta que instala cada versão numa pasta ([dir]) e tem um link ([link]) para a que usa.
 * [target]: início absoluto do alvo do link, dentro do Debian; o nome da versão vem logo depois.
 * agy e OpenCode não entram: o binário deles é único (não guardam versões antigas).
 */
private class VersionedTool(val dir: Path, val link: Path, val target: String)

private val VERSIONED_TOOLS = listOf(
    VersionedTool(
        Paths.get("root/.local/share/claude/versions"),
        Paths.get("root/.local/bin/claude"),
        "/root/.local/share/claude/versions/",
    ),
    VersionedTool(
        Paths.get("root/.codex/packages/standalone/releases"),
        Paths.get("root/.codex/packages/standalone/current"),
        "/root/.codex/packages/standalone/releases/",
    ),
)

/** Prefixo da linha que [CACHE_CLEAN_SCRIPT] imprime no fim, com os kB liberados. */
const val CACHE_FREED_PREFIX = "JANGADA_FREED_KB="

/**
 * Limpeza segura, rodada DENTRO do Debian (com bash, para enxergar o PATH). Apaga só o que os
 * programas baixam de novo sozinhos se precisarem: pacotes .deb, caches de download, log do
 * Claude Code, pastas temporárias de navegador sem nada mexido há 60 minutos, versões antigas do
 * Claude Code e do Codex (mantém a que o link aponta, a mais nova e as que algum processo está usando),
 * e itens parados de /tmp (ver [tmpUnitKey]): a unidade só sai se o item mais novo dela tem mais de
 * 7 dias (um find que falha mantém o item). Nas pastas de agente ([TMP_AGENT_DEPTHS]) a unidade é a
 * profundidade da tabela; no resto de /tmp, a própria entrada. Arquivos .so ocultos soltos em /tmp
 * (extraídos pelo Bun) saem se tiverem mais de 60 minutos e nenhum processo mapear o arquivo (o script
 * procura o sufixo "/tmp/<nome>" em /proc/<pid>/maps; processos sem mapas legíveis não contam).
 * Nunca apaga /tmp, as pastas de agente em si, entradas .X11* ou .ICE*, nem segue links.
 * Nunca apaga ~/.npm/_npx, ~/.cache/ms-playwright, ~/.cache/puppeteer, o resto do ~/.cache,
 * agentes, conversas, logins, configurações nem projetos.
 *
 * Não varre o Linux (a tela não espera por isso). Quanto liberou é a soma do `du` de cada item
 * antes de apagar (função `rmk`, espaço alocado, aproximado; o apt conta /var/cache/apt/archives).
 * No fim o script imprime `JANGADA_FREED_KB=<kB>`, lido por TerminalService.cleanCaches.
 */
/** Bloco comum: helpers + limpezas seguras mesmo com chat ou terminal aberto. */
private val SAFE_CLEAN_BODY: String = """
freed=0
# Apaga os alvos (sem seguir links) somando antes quanto ocupavam, em kB. Só a 1ª linha do du e só
# algarismos: nome com quebra de linha não pode quebrar a conta (e abortar o laço antes do rm).
rmk() { for t in "${'$'}@"; do [ -e "${'$'}t" ] || [ -L "${'$'}t" ] || continue; k=${'$'}(du -sk -- "${'$'}t" 2>/dev/null | head -n 1 | cut -f1); k=${'$'}{k%%[!0-9]*}; freed=${'$'}((freed + ${'$'}{k:-0})); rm -rf "${'$'}t"; done; }
# Versões antigas de uma ferramenta: ${'$'}1 = pasta das versões, ${'$'}2 = link para a em uso, ${'$'}3 = início do alvo do link.
poda_versoes() {
  t=${'$'}(readlink "${'$'}2" 2>/dev/null) || return 0
  case "${'$'}t" in "${'$'}3"*) ;; *) return 0 ;; esac
  cur=${'$'}{t#"${'$'}3"}; cur=${'$'}{cur%%/*}
  [ -n "${'$'}cur" ] || return 0
  newest=${'$'}(for n in "${'$'}1"/[0-9]*; do [ -e "${'$'}n" ] && printf '%s\n' "${'$'}{n##*/}"; done | sort -V | tail -n 1)
  for old in "${'$'}1"/[0-9]*; do
    [ -e "${'$'}old" ] || continue
    name=${'$'}{old##*/}
    [ "${'$'}name" = "${'$'}newest" ] && continue
    [ "${'$'}name" = "${'$'}cur" ] && continue
    in_use=0
    for p in /proc/[0-9]*/exe; do
      e=${'$'}(readlink "${'$'}p" 2>/dev/null) || continue
      # Um agente de outra instância do proot pode aparecer com o caminho do Android na frente.
      case "${'$'}e" in "${'$'}old"|"${'$'}old"/*|*"${'$'}old"|*"${'$'}old"/*) in_use=1; break ;; esac
    done
    [ "${'$'}in_use" = 1 ] && continue
    rmk "${'$'}old"
  done
}
for f in /etc/profile ~/.profile ~/.bashrc; do [ -f "${'$'}f" ] && . "${'$'}f"; done 2>/dev/null
for d in /root/.cache/chromium-headless/scoped_dir*; do
  [ -e "${'$'}d" ] || continue
  out=${'$'}(find "${'$'}d" -mmin -60 -print -quit 2>/dev/null) || continue
  [ -z "${'$'}out" ] && rmk "${'$'}d"
done
for spec in ${TMP_AGENT_DEPTHS.entries.joinToString(" ") { "${it.key}:${it.value}" }}; do
  d=/tmp/${'$'}{spec%%:*}; depth=${'$'}{spec##*:}
  [ -d "${'$'}d" ] && [ ! -L "${'$'}d" ] || continue
  while IFS= read -r -d '' u; do
    [ -e "${'$'}u" ] || [ -L "${'$'}u" ] || continue
    out=${'$'}(find "${'$'}u" -mmin -1440 -print -quit 2>/dev/null) || continue
    [ -z "${'$'}out" ] && rmk "${'$'}u"
  done < <(find "${'$'}d" -mindepth "${'$'}depth" -maxdepth "${'$'}depth" -print0 2>/dev/null)
done
maps=${'$'}(cat /proc/[0-9]*/maps 2>/dev/null)
if [ -n "${'$'}maps" ]; then
  for so in /tmp/.*.so /tmp/.*.node; do
    [ -f "${'$'}so" ] && [ ! -L "${'$'}so" ] || continue
    out=${'$'}(find "${'$'}so" -mmin +60 -print 2>/dev/null) || continue
    [ -z "${'$'}out" ] && continue
    case "${'$'}maps" in *"/tmp/${'$'}{so##*/}"*) continue ;; esac
    rmk "${'$'}so"
  done
fi
for u in /tmp/* /tmp/.[!.]*; do
  [ -e "${'$'}u" ] || [ -L "${'$'}u" ] || continue
  case "${'$'}{u##*/}" in ${TMP_AGENT_DEPTHS.keys.joinToString("|")}|.X11*|.ICE*|.*.so|.*.node) continue ;; esac
  out=${'$'}(find "${'$'}u" -mmin -1440 -print -quit 2>/dev/null) || continue
  [ -z "${'$'}out" ] && rmk "${'$'}u"
done
${VERSIONED_TOOLS.joinToString("\n") { "poda_versoes \"/${it.dir}\" \"/${it.link}\" \"${it.target}\"" }}
ctx_db=/root/.context-mode/context.db
if [ -f "${'$'}ctx_db" ] && [ ! -L "${'$'}ctx_db" ] && command -v sqlite3 >/dev/null 2>&1; then
  db_before=${'$'}(du -sk "${'$'}ctx_db" 2>/dev/null | cut -f1)
  sqlite3 "${'$'}ctx_db" ".timeout 2000" \
    "DELETE FROM sources WHERE created_ts < (strftime('%s','now') - 604800) * 1000;" \
    "DELETE FROM chunks WHERE path NOT IN (SELECT path FROM sources);" \
    "DELETE FROM events WHERE created_at < datetime('now', '-7 days');" \
    "DELETE FROM meta WHERE key LIKE 'informed_config:session:%';" >/dev/null 2>&1 || true
  sqlite3 "${'$'}ctx_db" ".timeout 2000" \
    "DELETE FROM chunks_tri WHERE path NOT IN (SELECT path FROM sources);" >/dev/null 2>&1 || true
  sqlite3 "${'$'}ctx_db" ".timeout 2000" "VACUUM;" >/dev/null 2>&1 || true
  db_after=${'$'}(du -sk "${'$'}ctx_db" 2>/dev/null | cut -f1)
  if [ "${'$'}{db_before:-0}" -gt "${'$'}{db_after:-0}" ] 2>/dev/null; then
    freed=${'$'}((freed + db_before - db_after))
  fi
fi
for lg in /root/.gemini/antigravity-cli/log/*.log; do
  [ -f "${'$'}lg" ] && [ ! -L "${'$'}lg" ] || continue
  out=${'$'}(find "${'$'}lg" -mtime +3 -print -quit 2>/dev/null) || continue
  [ -n "${'$'}out" ] && rmk "${'$'}lg"
done
codex_db=/root/.codex/logs_2.sqlite
if [ -f "${'$'}codex_db" ] && [ ! -L "${'$'}codex_db" ] && command -v sqlite3 >/dev/null 2>&1; then
  db_before=${'$'}(du -sk "${'$'}codex_db" 2>/dev/null | cut -f1)
  sqlite3 "${'$'}codex_db" ".timeout 2000" \
    "DELETE FROM logs WHERE ts < strftime('%s','now') - 604800;" >/dev/null 2>&1 || true
  sqlite3 "${'$'}codex_db" ".timeout 2000" "VACUUM;" >/dev/null 2>&1 || true
  db_after=${'$'}(du -sk "${'$'}codex_db" 2>/dev/null | cut -f1)
  if [ "${'$'}{db_before:-0}" -gt "${'$'}{db_after:-0}" ] 2>/dev/null; then
    freed=${'$'}((freed + db_before - db_after))
  fi
fi
"""

/**
 * Limpeza segura para rodar automaticamente mesmo com chat ou terminal aberto: não mexe nos
 * caches de download (apt, npm, pip, uv, bun, gradle) que um comando pode estar usando agora.
 */
val SAFE_CACHE_CLEAN_SCRIPT: String = SAFE_CLEAN_BODY + """
echo "$CACHE_FREED_PREFIX${'$'}freed"
true
"""

val CACHE_CLEAN_SCRIPT: String = SAFE_CLEAN_BODY + """
k=${'$'}(du -sk /var/cache/apt/archives 2>/dev/null | cut -f1)
freed=${'$'}((freed + ${'$'}{k:-0}))
apt-get clean >/dev/null 2>&1
rmk ${CACHE_DIRS.joinToString(" ") { "/$it" }} 2>/dev/null
if ! command -v hermes >/dev/null 2>&1 && [ ! -e /root/.hermes/hermes-agent/.hermes/bin/hermes ]; then
  rmk /root/.hermes/tools /root/.hermes/installs 2>/dev/null
  for hb in /root/.local/bin/hermes-agent /root/.local/bin/hermes-acp; do
    [ -f "${'$'}hb" ] && [ ! -L "${'$'}hb" ] && grep -q '/root/.hermes/hermes-agent/.hermes/bin/hermes' "${'$'}hb" 2>/dev/null && rmk "${'$'}hb"
  done
fi
echo "$CACHE_FREED_PREFIX${'$'}freed"
true
"""

/**
 * Pastas de primeiro nível do rootfs que não entram na conta: pseudo-arquivos
 * (proc, sys, dev) e os pontos de montagem do celular (sdcard, storage), que o
 * proot liga por fora. ~/celular é um link para /sdcard e nunca é seguido.
 */
private val SKIPPED_TOP_DIRS = setOf("proc", "sys", "dev", "sdcard", "storage")

private val PROJECT_PATHS: List<Path> = PROJECT_DIRS.map { Paths.get(it) }
private val CONVERSATION_PATHS: List<Path> = CONVERSATION_DIRS.map { Paths.get(it) }
private val CACHE_PATHS: List<Path> = (CACHE_DIRS + APT_CACHE_DIR).map { Paths.get(it) }

/**
 * Ordem de versão: partes numéricas comparadas como números (2.1.9 < 2.1.10) e textos comparados
 * como texto, partes que faltam contam como menores. Funciona com sufixo ("0.172.0-aarch64-...").
 */
private val VERSION_ORDER = Comparator<String> { a, b ->
    val x = versionTokens(a)
    val y = versionTokens(b)
    for (i in 0 until maxOf(x.size, y.size)) {
        val p = x.getOrNull(i) ?: return@Comparator (-1)
        val q = y.getOrNull(i) ?: return@Comparator (1)
        val c = if (p[0].isDigit() && q[0].isDigit()) compareNumbers(p, q) else p.compareTo(q)
        if (c != 0) return@Comparator c
    }
    0
}

/** Partes de um nome de versão: sequências de algarismos e sequências do resto. */
private fun versionTokens(s: String): List<String> = Regex("\\d+|\\D+").findAll(s).map { it.value }.toList()

/** Compara dois números escritos com algarismos, sem limite de tamanho. */
private fun compareNumbers(p: String, q: String): Int {
    val a = p.trimStart('0')
    val b = q.trimStart('0')
    return if (a.length != b.length) a.length.compareTo(b.length) else a.compareTo(b)
}

/**
 * Versões antigas de uma ferramenta: todas menos [current] (a que o link aponta) e a mais nova pela
 * ordem de versão. Sem [current] conhecido, não apaga nenhuma (lista vazia).
 */
fun oldVersions(names: List<String>, current: String?): List<String> {
    if (current == null) return emptyList()
    val newest = names.maxWithOrNull(VERSION_ORDER)
    return names.filter { it != current && it != newest }.sortedWith(VERSION_ORDER)
}

/** Versões antigas do Claude Code (ver [oldVersions]). */
fun oldClaudeVersions(names: List<String>, current: String?): List<String> = oldVersions(names, current)

/** Versões antigas do Codex (ver [oldVersions]): o nome é o da pasta em releases/. */
fun oldCodexVersions(names: List<String>, current: String?): List<String> = oldVersions(names, current)

/** Nome da versão que o link da ferramenta aponta, ou null se o link não aponta para dentro da pasta dela. */
private fun currentVersion(root: Path, tool: VersionedTool): String? {
    val link = root.resolve(tool.link)
    if (!Files.isSymbolicLink(link)) return null
    val target = runCatching { Files.readSymbolicLink(link).toString() }.getOrNull() ?: return null
    if (!target.startsWith(tool.target)) return null
    return target.removePrefix(tool.target).substringBefore('/').ifEmpty { null }
}

/** Nomes das entradas da pasta de versões da ferramenta (sem seguir links). */
private fun installedVersions(root: Path, tool: VersionedTool): List<String> {
    val dir = root.resolve(tool.dir)
    if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) return emptyList()
    // DirectoryStream (e não Files.list().toList(): Stream.toList só existe no Android 14+).
    // Só nomes que começam com algarismo, como o glob "$1"/[0-9]* do script.
    return runCatching {
        Files.newDirectoryStream(dir).use { s -> s.map { it.fileName.toString() }.filter { it.firstOrNull()?.isDigit() == true } }
    }.getOrDefault(emptyList())
}

/** Categoria que conta os arquivos de uma pasta do Linux. */
enum class Category { PROJECTS, CONVERSATIONS, CACHES }

/**
 * Bytes por parte. [linuxBytes] é tudo o que está no rootfs (arquivos comuns);
 * o que sobra das três categorias é o "Linux e agentes".
 */
data class Breakdown(
    val linuxBytes: Long,
    val projectsBytes: Long,
    val conversationsBytes: Long,
    val cachesBytes: Long,
    /** Maiores pastas do "Linux e agentes" (caminho com "/" na frente, bytes), da maior para a menor. */
    val topDirs: List<Pair<String, Long>> = emptyList(),
) {
    val systemBytes: Long
        get() = (linuxBytes - projectsBytes - conversationsBytes - cachesBytes).coerceAtLeast(0)
}

/** Partes da barra de espaço, na ordem em que aparecem na legenda. */
enum class SpaceSegment { SYSTEM, CONVERSATIONS, PROJECTS, CACHES }

/**
 * Fração (0 a 1) de cada parte na barra. As frações somam 1 (ou a lista é vazia, se não há bytes
 * nenhum); parte com 0 bytes não entra. Pura: a tela só põe cada fração como peso.
 */
fun barShares(b: Breakdown): List<Pair<SpaceSegment, Float>> {
    val parts = listOf(
        SpaceSegment.SYSTEM to b.systemBytes.coerceAtLeast(0L),
        SpaceSegment.CONVERSATIONS to b.conversationsBytes.coerceAtLeast(0L),
        SpaceSegment.PROJECTS to b.projectsBytes.coerceAtLeast(0L),
        SpaceSegment.CACHES to b.cachesBytes.coerceAtLeast(0L),
    )
    val total = parts.sumOf { it.second }
    if (total <= 0L) return emptyList()
    return parts.filter { it.second > 0L }.map { (segment, bytes) -> segment to bytes.toFloat() / total }
}

/** Quantas pastas do "Linux e agentes" a tela mostra. */
private const val TOP_DIRS_COUNT = 6

/**
 * Pasta de 2º nível de um caminho relativo ao rootfs: "root/.cache/x/y" vira "/root/.cache";
 * arquivo direto no 1º nível ("bin") vira "/bin".
 */
fun topLevelKey(relative: Path): String {
    val n = minOf(2, relative.nameCount)
    return "/" + (0 until n).joinToString("/") { relative.getName(it).toString() }
}

/** Idade a partir da qual um item de /tmp parado pode ser apagado: nenhum arquivo dentro dele mudou nesse prazo. */
const val STALE_TMP_MILLIS = 24L * 3600 * 1000

/** Idade a partir da qual um .so/.node oculto solto em /tmp (extraído pelo Bun) pode ser apagado, se nenhum processo o mapear. */
const val STALE_LIB_MILLIS = 60L * 60 * 1000

/** Nome de .so/.node oculto do Bun: ponto na frente e ".so" ou ".node" no fim (o mesmo padrão do script). */
private fun isTmpLibName(name: String): Boolean =
    name.startsWith(".") && ((name.length >= 4 && name.endsWith(".so")) || (name.length >= 6 && name.endsWith(".node")))

/**
 * Arquivo .so oculto solto na raiz de /tmp (/tmp/.<nome>.so) parado há mais de [STALE_LIB_MILLIS].
 * O script ainda confere se algum processo mapeia o arquivo; a tela não confere, então conta como estimativa.
 */
fun isStaleTmpLib(relative: Path, mtimeMillis: Long, nowMillis: Long): Boolean =
    relative.nameCount == 2 && relative.getName(0).toString() == "tmp" &&
        isTmpLibName(relative.getName(1).toString()) && nowMillis - mtimeMillis > STALE_LIB_MILLIS

/**
 * Unidade de limpeza de /tmp para um caminho relativo ao rootfs, ou null se o caminho não é de uma
 * unidade. Regra (a mesma do script [CACHE_CLEAN_SCRIPT]):
 * - pasta de agente da tabela [TMP_AGENT_DEPTHS]: o caminho até a profundidade dela
 *   (claude-0/projeto/sessão = "tmp/claude-0/proj/sess"; opencode/<x> = "tmp/opencode/x").
 *   A pasta do agente e as pastas acima da profundidade (ex.: tmp/claude-0/proj) não são unidade.
 * - qualquer outro item de /tmp: a entrada de 1º nível ("tmp/a" para tmp/a/b, ou o próprio arquivo tmp/a).
 * - entradas .X11*, .ICE* e .so ocultos de /tmp: null (nunca apagar como unidade; .so tem regra própria).
 */
fun tmpUnitKey(relative: Path): String? {
    if (relative.nameCount < 2 || relative.getName(0).toString() != "tmp") return null
    val first = relative.getName(1).toString()
    if (first.startsWith(".X11") || first.startsWith(".ICE") || isTmpLibName(first)) return null
    val depth = TMP_AGENT_DEPTHS[first] ?: 0
    if (relative.nameCount < 2 + depth) return null
    return (0 until 2 + depth).joinToString("/") { relative.getName(it).toString() }
}

/**
 * Unidade parada: o item mais novo dela (arquivo, socket ou pasta) ([newestMillis]) é mais velho que [STALE_TMP_MILLIS] em
 * relação a [nowMillis]. Unidade sem arquivo regular (newestMillis = Long.MIN_VALUE) é parada.
 */
fun isStaleTmpUnit(newestMillis: Long, nowMillis: Long): Boolean =
    newestMillis < nowMillis - STALE_TMP_MILLIS

/** Bytes e mtime mais novo de uma unidade de /tmp (ver [tmpUnitKey]). */
private class TmpUnit(var bytes: Long = 0L, var newestMillis: Long = Long.MIN_VALUE)

/**
 * As [n] maiores entradas do mapa, da maior para a menor. Empate de tamanho: ordem pelo nome
 * (para o resultado não mudar de uma medição para outra).
 */
fun topDirs(map: Map<String, Long>, n: Int): List<Pair<String, Long>> =
    map.entries
        .map { it.key to it.value }
        .sortedWith(compareByDescending<Pair<String, Long>> { it.second }.thenBy { it.first })
        .take(n)

/**
 * Categoria de um caminho relativo ao rootfs (ex.: "root/projetos/app/a.txt"), ou null.
 * [oldVersionDirs]: pastas relativas de versões antigas (ex.: "root/.local/share/claude/versions/2.1.8"),
 * como as que a limpeza apaga (ver [oldVersions]).
 */
fun categoryOf(relative: String, oldVersionDirs: Set<String> = emptySet()): Category? =
    categoryOfPath(Paths.get(relative), oldVersionDirs.map { Paths.get(it) }.toSet())

private fun categoryOfPath(relative: Path, oldVersionDirs: Set<Path>): Category? = when {
    PROJECT_PATHS.any { relative.startsWith(it) } -> Category.PROJECTS
    CONVERSATION_PATHS.any { relative.startsWith(it) } -> Category.CONVERSATIONS
    CACHE_PATHS.any { relative.startsWith(it) } -> Category.CACHES
    isChromiumTempEntry(relative) -> Category.CACHES
    isInOldVersion(relative, oldVersionDirs) -> Category.CACHES
    else -> null
}

/** Qualquer coisa dentro de chromium-headless/scoped_dir* (a idade só importa na hora de apagar). */
private fun isChromiumTempEntry(relative: Path): Boolean {
    if (!relative.startsWith(CHROMIUM_TEMP_DIR) || relative.nameCount <= CHROMIUM_TEMP_DIR.nameCount) return false
    return relative.getName(CHROMIUM_TEMP_DIR.nameCount).toString().startsWith("scoped_dir")
}

/** A versão antiga em si (o Claude guarda cada versão num arquivo só) ou qualquer coisa dentro dela (pasta do Codex). */
private fun isInOldVersion(relative: Path, oldVersionDirs: Set<Path>): Boolean =
    oldVersionDirs.any { relative.startsWith(it) }

/**
 * Mede o rootfs numa passada só, pelo tamanho dos arquivos (uma leitura por arquivo: a varredura é
 * lenta num rootfs grande). Não segue links (walkFileTree sem FOLLOW_LINKS): link e arquivo
 * especial não contam. Devolve null se [cancelled] virar true,
 * se o rootfs não existir ou se algo der errado.
 */
fun measure(rootfs: File, cancelled: () -> Boolean): Breakdown? {
    return try {
        measureTree(rootfs.toPath(), cancelled)
    } catch (e: Exception) {
        null
    }
}

private fun measureTree(root: Path, cancelled: () -> Boolean): Breakdown? {
    if (!Files.isDirectory(root, LinkOption.NOFOLLOW_LINKS)) return null
    // Antes do walk: versões antigas e runtime órfão do Hermes que a limpeza apagaria (estimativa).
    val oldVersionDirs: Set<Path> = VERSIONED_TOOLS.flatMap { tool ->
        oldVersions(installedVersions(root, tool), currentVersion(root, tool)).map { tool.dir.resolve(it) }
    }.toSet() + orphanedHermesDirs(root)
    val now = System.currentTimeMillis()
    var linux = 0L
    var projects = 0L
    var conversations = 0L
    var caches = 0L
    // Bytes dos arquivos sem categoria (o "Linux e agentes"), por pasta de 2º nível.
    val otherByTop = HashMap<String, Long>()
    // Arquivos de /tmp sem categoria, por unidade de limpeza (ver tmpUnitKey): paradas viram caches.
    val tmpUnits = HashMap<String, TmpUnit>()
    var stopped = false
    Files.walkFileTree(root, object : SimpleFileVisitor<Path>() {
        override fun preVisitDirectory(dir: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (cancelled()) {
                stopped = true
                return FileVisitResult.TERMINATE
            }
            if (dir.parent == root && dir.fileName.toString() in SKIPPED_TOP_DIRS) return FileVisitResult.SKIP_SUBTREE
            // Pasta recente também mantém a unidade de /tmp viva (como o find do script, que olha qualquer tipo).
            tmpUnitKey(root.relativize(dir))?.let { key ->
                val info = tmpUnits.getOrPut(key) { TmpUnit() }
                info.newestMillis = maxOf(info.newestMillis, attrs.lastModifiedTime().toMillis())
            }
            return FileVisitResult.CONTINUE
        }

        override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
            if (cancelled()) {
                stopped = true
                return FileVisitResult.TERMINATE
            }
            if (attrs.isRegularFile) {
                val size = attrs.size()
                linux += size
                val relative = root.relativize(file)
                when (categoryOfPath(relative, oldVersionDirs)) {
                    Category.PROJECTS -> projects += size
                    Category.CONVERSATIONS -> conversations += size
                    Category.CACHES -> caches += size
                    null -> {
                        val mtime = attrs.lastModifiedTime().toMillis()
                        if (isStaleTmpLib(relative, mtime, now)) {
                            // .so do Bun parado em /tmp: a limpeza apaga (se nenhum processo o mapear; estimativa).
                            caches += size
                        } else {
                            val unit = tmpUnitKey(relative)
                            if (unit != null) {
                                val info = tmpUnits.getOrPut(unit) { TmpUnit() }
                                info.bytes += size
                                info.newestMillis = maxOf(info.newestMillis, mtime)
                            } else {
                                val key = topLevelKey(relative)
                                otherByTop[key] = (otherByTop[key] ?: 0L) + size
                            }
                        }
                    }
                }
            }
            return FileVisitResult.CONTINUE
        }

        // Arquivo ou pasta que não dá para ler: pula e segue a conta.
        override fun visitFileFailed(file: Path, exc: IOException): FileVisitResult = FileVisitResult.CONTINUE

        override fun postVisitDirectory(dir: Path, exc: IOException?): FileVisitResult = FileVisitResult.CONTINUE
    })
    // Unidades de /tmp: paradas vão para caches (a limpeza apaga); as outras seguem em "Linux e agentes".
    for ((unit, info) in tmpUnits) {
        if (isStaleTmpUnit(info.newestMillis, now)) {
            caches += info.bytes
        } else {
            val key = topLevelKey(Paths.get(unit))
            otherByTop[key] = (otherByTop[key] ?: 0L) + info.bytes
        }
    }
    return if (stopped || cancelled()) null
    else Breakdown(linux, projects, conversations, caches, topDirs(otherByTop, TOP_DIRS_COUNT))
}
