package io.github.jonjonesbr.jangada.chat

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import io.github.jonjonesbr.jangada.ChatActivity
import io.github.jonjonesbr.jangada.R
import io.github.jonjonesbr.jangada.linux.Fs
import io.github.jonjonesbr.jangada.linux.LinuxEnv
import io.github.jonjonesbr.jangada.ui.Sheet
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import io.github.jonjonesbr.jangada.AppExecutors

/**
 * Arquivos temporários de foto no cache (`cacheDir/camera/`), compartilhados com a câmera do
 * sistema via FileProvider e removidos assim que a foto é copiada para os anexos ou cancelada.
 */
internal object CameraPhotos {
    /** A mesma pasta de res/xml/file_paths.xml. */
    const val DIR = "camera"
    private const val STALE_MS = 24 * 60 * 60 * 1000L

    /** Pasta de fotos temporárias no cache; recusa link simbólico. */
    fun dir(cacheDir: File): File {
        val folder = File(cacheDir, DIR)
        if (Files.isSymbolicLink(folder.toPath())) throw IOException("${folder.name} é link simbólico")
        Files.createDirectories(folder.toPath())
        if (!Fs.isDir(folder.toPath())) throw IOException("${folder.name} não é uma pasta")
        return folder
    }

    /**
     * Cria um arquivo JPEG vazio e exclusivo em `cacheDir/camera/` e limpa sobras antigas
     * (mais de 24 h) de sessões encerradas antes do retorno da câmera.
     */
    fun createTemp(cacheDir: File, nowMs: Long = System.currentTimeMillis()): File {
        val folder = dir(cacheDir)
        cleanStale(folder, nowMs)
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date(nowMs))
        return Attachments.unique(folder, "foto-$stamp.jpg")
    }

    /**
     * Valida um caminho restaurado de `onSaveInstanceState`: só aceita um arquivo direto dentro
     * de `cacheDir/camera/` e sem link simbólico (na pasta ou no arquivo).
     */
    fun resolveTemp(cacheDir: File, savedPath: String?): File? {
        if (savedPath.isNullOrBlank()) return null
        val folder = File(cacheDir, DIR)
        if (Files.isSymbolicLink(folder.toPath())) return null
        val folderPath = folder.toPath().toAbsolutePath().normalize()
        val candidate = File(savedPath).toPath().toAbsolutePath().normalize()
        if (candidate.parent != folderPath) return null
        if (Files.isSymbolicLink(candidate)) return null
        return candidate.toFile()
    }

    /** Marcas de localização (GPS) que a câmera grava no EXIF da foto. */
    private val GPS_TAGS = listOf(
        ExifInterface.TAG_GPS_ALTITUDE, ExifInterface.TAG_GPS_ALTITUDE_REF, ExifInterface.TAG_GPS_AREA_INFORMATION,
        ExifInterface.TAG_GPS_DATESTAMP, ExifInterface.TAG_GPS_DEST_BEARING, ExifInterface.TAG_GPS_DEST_BEARING_REF,
        ExifInterface.TAG_GPS_DEST_DISTANCE, ExifInterface.TAG_GPS_DEST_DISTANCE_REF, ExifInterface.TAG_GPS_DEST_LATITUDE,
        ExifInterface.TAG_GPS_DEST_LATITUDE_REF, ExifInterface.TAG_GPS_DEST_LONGITUDE, ExifInterface.TAG_GPS_DEST_LONGITUDE_REF,
        ExifInterface.TAG_GPS_DIFFERENTIAL, ExifInterface.TAG_GPS_DOP, ExifInterface.TAG_GPS_IMG_DIRECTION,
        ExifInterface.TAG_GPS_IMG_DIRECTION_REF, ExifInterface.TAG_GPS_LATITUDE, ExifInterface.TAG_GPS_LATITUDE_REF,
        ExifInterface.TAG_GPS_LONGITUDE, ExifInterface.TAG_GPS_LONGITUDE_REF, ExifInterface.TAG_GPS_MAP_DATUM,
        ExifInterface.TAG_GPS_MEASURE_MODE, ExifInterface.TAG_GPS_PROCESSING_METHOD, ExifInterface.TAG_GPS_SATELLITES,
        ExifInterface.TAG_GPS_SPEED, ExifInterface.TAG_GPS_SPEED_REF, ExifInterface.TAG_GPS_STATUS,
        ExifInterface.TAG_GPS_TIMESTAMP, ExifInterface.TAG_GPS_TRACK, ExifInterface.TAG_GPS_TRACK_REF,
        ExifInterface.TAG_GPS_VERSION_ID,
    )

    /**
     * Tira a localização (GPS) do EXIF da foto antes de ela ir para ~/projetos/anexos, onde os
     * agentes leem e podem até levá-la a um commit. A orientação fica, para a foto sair em pé.
     */
    fun stripLocation(file: File) {
        val exif = ExifInterface(file.absolutePath)
        if (GPS_TAGS.none { exif.getAttribute(it) != null }) return
        for (tag in GPS_TAGS) exif.setAttribute(tag, null)
        exif.saveAttributes()
    }

    /** Remove um arquivo temporário do cache, sem falhar se já sumiu. */
    fun deleteTemp(file: File) {
        runCatching { Files.deleteIfExists(file.toPath()) }
    }

    /** Remove o arquivo temporário apontado por [savedPath], se estiver dentro de `cacheDir/camera/`. */
    fun deleteTemp(cacheDir: File, savedPath: String?) {
        resolveTemp(cacheDir, savedPath)?.let(::deleteTemp)
    }

    private fun cleanStale(folder: File, nowMs: Long) {
        val entries = folder.listFiles() ?: return
        for (entry in entries) {
            val path = entry.toPath()
            if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) continue
            if (nowMs - entry.lastModified() > STALE_MS) {
                runCatching { Files.deleteIfExists(path) }
            }
        }
    }
}

/**
 * Menu de anexo do chat ("Escolher arquivos" / "Tirar foto"): delega a captura à câmera do
 * sistema via FileProvider (sem permissão CAMERA) e guarda o caminho temporário no estado da tela
 * para sobreviver à morte do processo enquanto a câmera está aberta. Crie junto com a tela.
 */
internal class ChatAttachmentPickerFlow(
    private val activity: ChatActivity,
    private val linux: () -> LinuxEnv,
    private val onTracking: (Boolean) -> Unit,
    private val onFilesPicked: (List<Uri>) -> Unit,
    private val onAttachmentReady: (Attachment) -> Unit,
) {
    /** Caminho do arquivo temporário esperando a volta da câmera (salvo em onSaveInstanceState). */
    private var pendingPhotoPath: String? = null

    /** Seletor de arquivos do sistema (vários arquivos, qualquer tipo). */
    private val filePicker = activity.registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) onFilesPicked(uris)
    }

    /** Câmera do sistema gravando direto no arquivo temporário cedido via FileProvider. */
    private val cameraLauncher = activity.registerForActivityResult(object : ActivityResultContracts.TakePicture() {
        override fun createIntent(context: Context, input: Uri): Intent =
            super.createIntent(context, input).apply {
                addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                clipData = ClipData.newRawUri("", input)
            }
    }) { saved ->
        val savedPath = pendingPhotoPath
        pendingPhotoPath = null
        val photo = CameraPhotos.resolveTemp(activity.cacheDir, savedPath)
        if (!saved) {
            if (photo != null) CameraPhotos.deleteTemp(photo)
            return@registerForActivityResult
        }
        if (photo == null) {
            Toast.makeText(activity, R.string.chat_attach_failed, Toast.LENGTH_SHORT).show()
            return@registerForActivityResult
        }
        prepareCameraPhoto(photo)
    }

    fun saveState(outState: Bundle) {
        outState.putString(STATE_PENDING_CAMERA_PHOTO, pendingPhotoPath)
    }

    fun restoreState(savedInstanceState: Bundle?) {
        pendingPhotoPath = savedInstanceState?.getString(STATE_PENDING_CAMERA_PHOTO)
    }

    /** Abre o painel para escolher entre colar uma imagem, arquivos do aparelho ou tirar uma foto. */
    fun showMenu() {
        val pasted = clipboardImage()
        val rows = mutableListOf(
            Sheet.Row(title = activity.getString(R.string.chat_attach_choose_files), icon = "📎") { pickFiles() },
            Sheet.Row(title = activity.getString(R.string.chat_attach_take_photo), icon = "📷") { takePhoto() },
        )
        if (pasted != null) {
            rows.add(0, Sheet.Row(title = activity.getString(R.string.chat_attach_paste_image), icon = "🖼") {
                pasteImage(pasted)
            })
        }
        Sheet(activity)
            .title(activity.getString(R.string.chat_attach))
            .rows(rows)
            .show()
    }

    /** Primeira imagem content:// da área de transferência (print da tela, foto copiada); null se não há. */
    private fun clipboardImage(): Uri? = runCatching {
        val clip = activity.getSystemService(ClipboardManager::class.java)?.primaryClip ?: return@runCatching null
        (0 until clip.itemCount).firstNotNullOfOrNull { index ->
            val uri = clip.getItemAt(index).uri ?: return@firstNotNullOfOrNull null
            if (uri.scheme != ContentResolver.SCHEME_CONTENT) return@firstNotNullOfOrNull null
            val type = activity.contentResolver.getType(uri) ?: return@firstNotNullOfOrNull null
            uri.takeIf { type.startsWith("image/") }
        }
    }.getOrNull()

    /** Copia a imagem colada para ~/projetos/anexos e a põe na fila de anexos, como a foto da câmera. */
    private fun pasteImage(uri: Uri) {
        onTracking(true)
        AppExecutors.io.execute {
            val result = runCatching { Attachments.prepare(activity, linux(), uri) }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                onTracking(false)
                result.fold(
                    onSuccess = onAttachmentReady,
                    onFailure = { err ->
                        Log.w("ChatActivity", "Falha ao preparar imagem colada", err)
                        if (err is AttachmentTooLargeException) {
                            val mb = Attachments.MAX_ATTACHMENT_BYTES / (1024 * 1024)
                            Toast.makeText(activity, activity.getString(R.string.chat_attach_too_large, mb), Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(activity, R.string.chat_attach_failed, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        }
    }

    private fun pickFiles() {
        runCatching { filePicker.launch("*/*") }.onFailure { err ->
            Log.w("ChatActivity", "Falha ao abrir seletor de anexo", err)
            Toast.makeText(activity, R.string.chat_attach_failed, Toast.LENGTH_SHORT).show()
        }
    }

    private fun takePhoto() {
        // Limpa eventual resto de uma tentativa anterior cujo resultado nunca voltou.
        pendingPhotoPath?.let { CameraPhotos.deleteTemp(activity.cacheDir, it) }
        pendingPhotoPath = null

        val photo = try {
            CameraPhotos.createTemp(activity.cacheDir)
        } catch (err: Exception) {
            Log.w("ChatActivity", "Falha ao criar arquivo temporário da câmera", err)
            Toast.makeText(activity, R.string.chat_attach_failed, Toast.LENGTH_SHORT).show()
            return
        }
        val uri = try {
            FileProvider.getUriForFile(activity, "${activity.packageName}.fileprovider", photo)
        } catch (err: Exception) {
            CameraPhotos.deleteTemp(photo)
            Log.w("ChatActivity", "Falha ao gerar URI da foto", err)
            Toast.makeText(activity, R.string.chat_attach_failed, Toast.LENGTH_SHORT).show()
            return
        }
        pendingPhotoPath = photo.absolutePath
        try {
            cameraLauncher.launch(uri)
        } catch (_: ActivityNotFoundException) {
            pendingPhotoPath = null
            CameraPhotos.deleteTemp(photo)
            Toast.makeText(activity, R.string.chat_attach_no_camera, Toast.LENGTH_SHORT).show()
        } catch (err: Exception) {
            pendingPhotoPath = null
            CameraPhotos.deleteTemp(photo)
            Log.w("ChatActivity", "Falha ao abrir câmera", err)
            Toast.makeText(activity, R.string.chat_attach_failed, Toast.LENGTH_SHORT).show()
        }
    }

    /** Copia a foto para ~/projetos/anexos (sem a localização) e limpa o temporário do cache. */
    private fun prepareCameraPhoto(photo: File) {
        onTracking(true)
        AppExecutors.io.execute {
            val result = try {
                val path = photo.toPath()
                if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) <= 0L) {
                    Result.failure(IOException("empty camera photo"))
                } else {
                    runCatching { CameraPhotos.stripLocation(photo) }
                        .onFailure { Log.w("ChatActivity", "Falha ao tirar a localização da foto", it) }
                    Result.success(Attachments.prepareFile(linux(), photo, "image/jpeg"))
                }
            } catch (e: Exception) {
                Result.failure(e)
            } finally {
                CameraPhotos.deleteTemp(photo)
            }
            activity.runOnUiThread {
                if (activity.isDestroyed) return@runOnUiThread
                onTracking(false)
                result.fold(
                    onSuccess = onAttachmentReady,
                    onFailure = { err ->
                        Log.w("ChatActivity", "Falha ao preparar foto da câmera", err)
                        if (err is AttachmentTooLargeException) {
                            val mb = Attachments.MAX_ATTACHMENT_BYTES / (1024 * 1024)
                            Toast.makeText(activity, activity.getString(R.string.chat_attach_too_large, mb), Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(activity, R.string.chat_attach_failed, Toast.LENGTH_SHORT).show()
                        }
                    },
                )
            }
        }
    }

    companion object {
        private const val STATE_PENDING_CAMERA_PHOTO = "pending_camera_photo"
    }
}
