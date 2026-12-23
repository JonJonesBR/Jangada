package io.github.jonjonesbr.jangada.linux

/** De onde vêm as frases das chamadas entre agentes: do app, no idioma dele. Nos testes, de qualquer lugar. */
fun interface CallTexts {
    fun get(id: Int, args: Array<out Any>): String
}

internal fun CallTexts.of(id: Int, vararg args: Any): String = get(id, args)
