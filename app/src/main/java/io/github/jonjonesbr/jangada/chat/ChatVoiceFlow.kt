package io.github.jonjonesbr.jangada.chat

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognizerIntent
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.view.View
import android.widget.EditText
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R
import java.util.Locale

/**
 * Voz no chat, com os serviços que o celular já tem: ditar a mensagem (a tela de reconhecimento do
 * Android cuida do microfone, então o app não pede essa permissão) e ouvir uma resposta. O texto
 * ditado vai para a caixa, sem enviar. Crie junto com a tela.
 */
internal class ChatVoiceFlow(private val activity: ChatActivity, private val input: () -> EditText) {
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    /** Texto pedido antes de a voz ficar pronta. */
    private var waiting: String? = null
    /** A tela apagou no meio da leitura: a voz é solta quando ela terminar. */
    private var releaseWhenDone = false
    private var lastChunk: String? = null
    private var reading = 0

    /** Há uma leitura em voz alta em andamento (ou esperando a voz ficar pronta). */
    val speaking: Boolean get() = waiting != null || tts?.isSpeaking == true

    private val locale: Locale get() = activity.resources.configuration.locales[0]

    private val recognizer = activity.registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val text = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
        if (result.resultCode == Activity.RESULT_OK && !text.isNullOrBlank()) insert(text)
    }

    private fun recognizeIntent() = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
        .putExtra(RecognizerIntent.EXTRA_LANGUAGE, locale.toLanguageTag())
        .putExtra(RecognizerIntent.EXTRA_PROMPT, activity.getString(R.string.chat_voice_prompt))

    /** O botão só aparece se o celular tem reconhecimento de voz. */
    fun bind(button: View) {
        val available = recognizeIntent().resolveActivity(activity.packageManager) != null
        button.visibility = if (available) View.VISIBLE else View.GONE
        button.setOnClickListener {
            // Ouvir e ditar ao mesmo tempo faria o microfone gravar a própria leitura.
            stopSpeaking()
            try {
                recognizer.launch(recognizeIntent())
            } catch (_: ActivityNotFoundException) {
                toast(R.string.chat_voice_unavailable)
            }
        }
    }

    /** Põe o texto ditado no lugar do cursor, com espaço em volta quando falta. */
    private fun insert(text: String) {
        val field = input()
        val start = minOf(field.selectionStart, field.selectionEnd).coerceAtLeast(0)
        val end = maxOf(field.selectionStart, field.selectionEnd).coerceAtLeast(0)
        val before = field.text.getOrNull(start - 1)
        val after = field.text.getOrNull(end)
        val spoken = buildString {
            if (before != null && !before.isWhitespace()) append(' ')
            append(text.trim())
            if (after != null && !after.isWhitespace()) append(' ')
        }
        field.text.replace(start, end, spoken)
        field.setSelection((start + spoken.length).coerceAtMost(field.text.length))
        field.requestFocus()
    }

    fun speak(markdown: String) {
        val text = SpokenText.of(markdown, activity.getString(R.string.chat_voice_code))
        if (text.isEmpty()) {
            toast(R.string.chat_voice_nothing)
            return
        }
        if (ready) {
            say(text)
            return
        }
        waiting = text
        if (tts != null) return
        tts = TextToSpeech(activity.applicationContext) { status ->
            // Sempre depois: numa falha, o Android pode avisar antes de o construtor devolver.
            main.post { onReady(status) }
        }
    }

    private fun onReady(status: Int) {
        val engine = tts ?: return
        val text = waiting
        waiting = null
        val language = if (status == TextToSpeech.SUCCESS) engine.setLanguage(locale) else TextToSpeech.LANG_NOT_SUPPORTED
        if (language == TextToSpeech.LANG_MISSING_DATA || language == TextToSpeech.LANG_NOT_SUPPORTED) {
            release()
            toast(R.string.chat_voice_no_speech)
            return
        }
        ready = true
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) = Unit
            override fun onDone(utteranceId: String?) {
                main.post { if (utteranceId == lastChunk) finished() }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                activity.runOnUiThread {
                    toast(R.string.chat_voice_no_speech)
                    finished()
                }
            }
        })
        text?.let(::say)
    }

    private fun say(text: String) {
        val engine = tts ?: return
        val chunks = SpokenText.chunks(text, TextToSpeech.getMaxSpeechInputLength() - 1)
        // Um número por leitura: o fim atrasado de uma leitura interrompida não vale para a seguinte.
        reading++
        lastChunk = "jangada-$reading-${chunks.lastIndex}"
        chunks.forEachIndexed { index, chunk ->
            engine.speak(chunk, if (index == 0) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD, null, "jangada-$reading-$index")
        }
    }

    fun stopSpeaking() {
        waiting = null
        tts?.stop()
        finished()
    }

    /** O chat saiu da frente. Com a tela apagada, a leitura vai até o fim; indo para outra tela, ela para. */
    fun onStop() {
        val screenOn = activity.getSystemService(PowerManager::class.java)?.isInteractive != false
        if (!screenOn && speaking) releaseWhenDone = true else release()
    }

    fun onStart() {
        releaseWhenDone = false
    }

    private fun finished() {
        if (releaseWhenDone) release()
    }

    /** Solta o serviço de voz (ao sair da tela). */
    fun release() {
        waiting = null
        ready = false
        releaseWhenDone = false
        tts?.shutdown()
        tts = null
    }

    private fun toast(message: Int) = Toast.makeText(activity, message, Toast.LENGTH_LONG).show()
}
