package io.github.jonjonesbr.jangada.chat

import java.util.Locale

/**
 * Marca palavras-chave, textos, números e comentários de um trecho de código, para colorir no chat,
 * no diff e no editor. É uma leitura simples, numa passada só: não entende a linguagem, só o
 * bastante para ajudar a ler. Pura, sem Android; as cores ficam em CodeSpans.
 */
internal object CodeHighlight {
    enum class Kind { KEYWORD, STRING, NUMBER, COMMENT }

    data class Token(val start: Int, val end: Int, val kind: Kind)

    /** Trecho maior que isto fica sem cor: a tela não pode travar para enfeitar. */
    const val MAX_CHARS = 60_000

    class Syntax internal constructor(
        internal val keywords: Set<String>,
        internal val lineComments: List<String> = listOf("//"),
        internal val blockComment: Pair<String, String>? = "/*" to "*/",
        internal val quotes: String = "\"'",
        /** Aspas que podem passar de uma linha para outra. */
        internal val multiline: String = "",
        internal val tripleQuotes: Boolean = false,
        internal val ignoreCase: Boolean = false,
        internal val markup: Boolean = false,
        /** Aspas só no começo de um valor (YAML: "don't" no meio de um texto não abre aspas). */
        internal val quotesOnlyAtValue: Boolean = false,
    )

    private fun words(text: String) = text.trim().split(Regex("\\s+")).toSet()

    private val kotlin = Syntax(
        words(
            """abstract actual annotation as break by catch class companion const constructor continue crossinline data do
            else enum expect external false final finally for fun get if import in infix init inline inner interface internal
            is lateinit noinline null object open operator out override package private protected public reified return
            sealed set super suspend tailrec this throw true try typealias val var vararg when where while""",
        ),
        tripleQuotes = true,
    )
    private val java = Syntax(
        words(
            """abstract assert boolean break byte case catch char class const continue default do double else enum extends
            false final finally float for if implements import instanceof int interface long native new null package private
            protected public record return sealed short static super switch synchronized this throw throws transient true
            try var void volatile while yield""",
        ),
        tripleQuotes = true,
    )
    private val javascript = Syntax(
        words(
            """abstract any as async await boolean break case catch class const continue debugger declare default delete do
            else enum export extends false finally for from function get if implements import in instanceof interface keyof
            let namespace never new null number of private protected public readonly return set static string super switch
            this throw true try type typeof undefined unknown var void while with yield""",
        ),
        quotes = "\"'`",
        multiline = "`",
    )
    private val python = Syntax(
        words(
            """False None True and as assert async await break case class continue def del elif else except finally for from
            global if import in is lambda match nonlocal not or pass raise return self try while with yield""",
        ),
        lineComments = listOf("#"),
        blockComment = null,
        tripleQuotes = true,
    )
    private val shell = Syntax(
        words(
            """case do done elif else esac exit export fi for function if in local readonly return set shift source then trap
            unset until while""",
        ),
        lineComments = listOf("#"),
        blockComment = null,
        multiline = "\"'",
    )
    private val c = Syntax(
        words(
            """alignas auto bool break case catch char class const constexpr continue default define delete do double else
            endif enum explicit extern false float for friend goto if ifdef ifndef include inline int long mutable namespace
            new noexcept nullptr operator override private protected public register return short signed sizeof static
            struct switch template this throw true try typedef typename union unsigned using virtual void volatile while""",
        ),
    )
    private val csharp = Syntax(
        words(
            """abstract as async await base bool break byte case catch char class const continue decimal default delegate do
            double else enum event explicit extern false finally fixed float for foreach get goto if implicit in int
            interface internal is lock long namespace new null object operator out override params private protected public
            readonly record ref return sbyte sealed set short sizeof static string struct switch this throw true try typeof
            uint ulong unsafe ushort using var virtual void volatile where while yield""",
        ),
    )
    private val go = Syntax(
        words(
            """any bool break byte case chan const continue default defer else error fallthrough false float64 for func go goto
            if import int int64 interface iota map nil package range return rune select string struct switch true type var""",
        ),
        quotes = "\"'`",
        multiline = "`",
    )
    // Sem aspas simples: em Rust elas também marcam lifetimes ('a), que não fecham.
    private val rust = Syntax(
        words(
            """as async await bool box break const continue crate dyn else enum extern false fn for i32 i64 if impl in let loop
            match mod move mut pub ref return self Self static str struct super trait true type u8 u32 u64 unsafe use usize
            where while""",
        ),
        quotes = "\"",
        multiline = "\"",
    )
    private val swift = Syntax(
        words(
            """as associatedtype async await break case catch class continue default defer deinit do else enum extension
            fallthrough false fileprivate final for func get guard if import in init inout internal is lazy let mutating nil
            open operator override private protocol public repeat required return self Self set static struct subscript super
            switch throw throws true try typealias unowned var weak where while""",
        ),
        quotes = "\"",
        tripleQuotes = true,
    )
    private val dart = Syntax(
        words(
            """abstract as async await bool break case catch class const continue covariant default do double dynamic else enum
            export extends extension external factory false final finally for get if implements import in int interface is
            late library mixin new null num on operator part required rethrow return sealed set static super switch this
            throw true try typedef var void when while with yield String""",
        ),
        tripleQuotes = true,
    )
    private val php = Syntax(
        words(
            """abstract and array as break case catch class clone const continue declare default do echo else elseif empty
            enum extends false final finally fn for foreach function global if implements include instanceof interface isset
            match namespace new null or print private protected public readonly require return static switch this throw trait
            true try unset use var while yield""",
        ),
        lineComments = listOf("//", "#"),
        multiline = "\"'",
    )
    private val ruby = Syntax(
        words(
            """BEGIN END alias and begin break case class def defined do else elsif end ensure false for if in module next nil
            not or private protected public redo rescue retry return self super then true undef unless until when while
            yield require attr_accessor attr_reader""",
        ),
        lineComments = listOf("#"),
        blockComment = null,
    )
    private val sql = Syntax(
        words(
            """add all alter and as asc begin between by case check column commit constraint create cross database default
            delete desc distinct drop else end exists foreign from full group having if in index inner insert into is join key
            left like limit not null on or order outer primary references returning right rollback select set table then
            transaction trigger union unique update values view when where with""",
        ),
        lineComments = listOf("--"),
        multiline = "'",
        ignoreCase = true,
    )
    private val json = Syntax(words("true false null"), quotes = "\"")
    private val yaml = Syntax(
        words("true false null yes no on off"),
        lineComments = listOf("#"),
        blockComment = null,
        quotesOnlyAtValue = true,
    )
    private val toml = Syntax(
        words("true false"),
        lineComments = listOf("#", ";"),
        blockComment = null,
        tripleQuotes = true,
        quotesOnlyAtValue = true,
    )
    private val css = Syntax(
        words("important inherit initial unset none auto media import keyframes supports font-face root"),
        lineComments = emptyList(),
    )
    private val markup = Syntax(emptySet(), lineComments = emptyList(), blockComment = "<!--" to "-->", markup = true)

    private val byName: Map<String, Syntax> = buildMap {
        fun add(syntax: Syntax, names: String) = words(names).forEach { put(it, syntax) }
        add(kotlin, "kotlin kt kts")
        add(java, "java groovy gradle scala")
        add(javascript, "javascript js mjs cjs jsx typescript ts mts cts tsx vue svelte")
        add(python, "python py python3 pyi")
        add(shell, "bash sh shell zsh console shellsession dockerfile makefile mk env")
        add(c, "c h cpp c++ cc cxx hpp hh objc m arduino ino")
        add(csharp, "csharp cs c#")
        add(go, "go golang")
        add(rust, "rust rs")
        add(swift, "swift")
        add(dart, "dart")
        add(php, "php")
        add(ruby, "ruby rb rake gemspec gemfile")
        add(sql, "sql sqlite postgresql mysql")
        add(json, "json jsonc json5 jsonl")
        add(yaml, "yaml yml")
        add(toml, "toml ini properties conf cfg")
        add(css, "css scss less")
        add(markup, "html htm xml svg xhtml plist")
    }

    /** A sintaxe do nome dado depois das crases (```kotlin). Null: sem cor. */
    fun forLanguage(name: String): Syntax? = byName[name.trim().substringBefore(' ').lowercase(Locale.ROOT)]

    /** A sintaxe pela extensão do arquivo, ou pelo nome inteiro (Dockerfile, Makefile). */
    fun forFile(path: String): Syntax? {
        val name = path.substringAfterLast('/').lowercase(Locale.ROOT)
        return byName[name.substringAfterLast('.', "")] ?: byName[name]
    }

    /** As marcas em ordem e sem sobreposição; no máximo [maxTokens]. */
    fun tokens(code: CharSequence, syntax: Syntax?, maxTokens: Int = Int.MAX_VALUE): List<Token> {
        if (syntax == null || code.length > MAX_CHARS) return emptyList()
        return Scanner(code, syntax, maxTokens).scan()
    }

    private class Scanner(private val code: CharSequence, private val syntax: Syntax, private val maxTokens: Int) {
        private val out = ArrayList<Token>()
        private var i = 0
        private var insideTag = false

        fun scan(): List<Token> {
            while (i < code.length && out.size < maxTokens) {
                val from = i
                when {
                    comment() || (syntax.markup && tag()) || quoted() || number() || word() -> Unit
                    else -> i++
                }
                check(i > from)
            }
            return out
        }

        private fun mark(start: Int, kind: Kind) {
            out += Token(start, i, kind)
        }

        private fun comment(): Boolean {
            val start = i
            val block = syntax.blockComment
            if (block != null && code.startsWith(block.first, i)) {
                val close = code.indexOf(block.second, i + block.first.length)
                i = if (close < 0) code.length else close + block.second.length
                mark(start, Kind.COMMENT)
                return true
            }
            if (syntax.lineComments.none { code.startsWith(it, i) }) return false
            // "#" e ";" só abrem comentário no começo de uma palavra: $#, cor#1 e a;b não são comentário.
            if (code[i] == '#' || code[i] == ';') {
                if (i > 0 && !code[i - 1].isWhitespace()) return false
            }
            i = endOfLine(i)
            mark(start, Kind.COMMENT)
            return true
        }

        /** Em HTML e XML, o nome da tag é a palavra-chave e só dentro dela há textos entre aspas. */
        private fun tag(): Boolean {
            if (insideTag) {
                if (code[i] == '>') {
                    insideTag = false
                    i++
                    return true
                }
                return false
            }
            if (code[i] != '<') {
                val next = code.indexOf('<', i)
                i = if (next < 0) code.length else next
                return true
            }
            i++
            while (i < code.length && code[i] in "/!?") i++
            val start = i
            while (i < code.length && (code[i].isLetterOrDigit() || code[i] in "-_:.")) i++
            if (i > start) {
                mark(start, Kind.KEYWORD)
                insideTag = true
            }
            return true
        }

        private fun quoted(): Boolean {
            val quote = code[i]
            if (quote !in syntax.quotes) return false
            if (syntax.quotesOnlyAtValue && !atValue()) return false
            val start = i
            val triple = quote.toString().repeat(3)
            if (syntax.tripleQuotes && code.startsWith(triple, i)) {
                val close = code.indexOf(triple, i + 3)
                i = if (close < 0) code.length else close + 3
                mark(start, Kind.STRING)
                return true
            }
            i++
            while (i < code.length) {
                val char = code[i]
                if (char == '\n' && quote !in syntax.multiline && !syntax.markup) break
                i++
                if (char == quote) break
                if (char == '\\' && !syntax.markup && i < code.length && code[i] != '\n') i++
            }
            mark(start, Kind.STRING)
            return true
        }

        private fun atValue(): Boolean {
            var before = i - 1
            while (before >= 0 && code[before] == ' ') before--
            return before < 0 || code[before] in "\n:-[{,=("
        }

        private fun number(): Boolean {
            if (syntax.markup || !code[i].isDigit() || (i > 0 && isWordPart(code[i - 1]))) return false
            val start = i
            while (i < code.length && (isWordPart(code[i]) || (code[i] == '.' && i + 1 < code.length && code[i + 1].isDigit()))) i++
            mark(start, Kind.NUMBER)
            return true
        }

        private fun word(): Boolean {
            if (!isWordPart(code[i])) return false
            val start = i
            while (i < code.length && isWordPart(code[i])) i++
            if (syntax.markup) return true
            val word = code.substring(start, i)
            // Um membro com nome de palavra-chave (lista.in, obj.type) não é a palavra-chave.
            val member = start > 0 && code[start - 1] == '.'
            if (!member && (if (syntax.ignoreCase) word.lowercase(Locale.ROOT) else word) in syntax.keywords) mark(start, Kind.KEYWORD)
            return true
        }

        private fun isWordPart(char: Char) = char.isLetterOrDigit() || char == '_'

        private fun endOfLine(from: Int): Int = code.indexOf('\n', from).let { if (it < 0) code.length else it }
    }
}
