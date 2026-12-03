package io.github.jonjonesbr.jangada.lan

import io.github.jonjonesbr.jangada.linux.ProjectFiles
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.nio.file.FileAlreadyExistsException

internal fun fileOperationError(code: String): JSONObject = JSONObject().put("ok", false).put("error", code)

internal fun runProjectFileOperation(
    files: ProjectFiles,
    request: JSONObject,
    mutate: (() -> JSONObject) -> JSONObject,
): JSONObject {
    val path = request.optJSONArray("path") ?: return fileOperationError("bad_request")
    val folder = (0 until path.length()).map { index ->
        val part = path.opt(index) as? String
        if (part == null || !ProjectFiles.validName(part)) return fileOperationError("bad_request")
        part
    }
    val action = request.opt("action") as? String ?: return fileOperationError("bad_request")
    val result = JSONObject().put("ok", true)
    return try {
        if (action == "list") {
            val page = request.opt("page") as? Int ?: return fileOperationError("bad_request")
            if (page !in 0..(Int.MAX_VALUE / PAGE_SIZE)) return fileOperationError("bad_request")
            val entries = files.list(folder)
            val lastPage = (entries.lastIndex.coerceAtLeast(0)) / PAGE_SIZE
            val currentPage = page.coerceAtMost(lastPage)
            val rows = JSONArray()
            for (entry in entries.drop(currentPage * PAGE_SIZE).take(PAGE_SIZE)) {
                rows.put(JSONObject().put("name", entry.name).put("directory", entry.directory))
            }
            return result.put("entries", rows).put("page", currentPage).put("hasNext", currentPage < lastPage)
        }
        val name = fileName(request, "name")
        when (action) {
            "read" -> files.read(folder, name)?.let { result.put("text", it) } ?: fileOperationError("text_only")
            "create" -> {
                val directory = request.opt("directory") as? Boolean ?: return fileOperationError("bad_request")
                mutate {
                    files.create(folder, name, directory)
                    result
                }
            }
            "rename" -> {
                val newName = fileName(request, "newName")
                mutate {
                    files.rename(folder, name, newName)
                    result
                }
            }
            "delete" -> mutate {
                files.delete(folder, name)
                result
            }
            "save" -> {
                val original = request.opt("original") as? String ?: return fileOperationError("bad_request")
                val text = request.opt("text") as? String ?: return fileOperationError("bad_request")
                if ('\u0000' in text) return fileOperationError("text_only")
                mutate {
                    files.save(folder, name, original, text)
                    result
                }
            }
            else -> fileOperationError("bad_request")
        }
    } catch (_: FileAlreadyExistsException) {
        fileOperationError("file_exists")
    } catch (_: ProjectFiles.FileChanged) {
        fileOperationError("file_changed")
    } catch (_: ProjectFiles.TextTooLarge) {
        fileOperationError("text_only")
    } catch (_: IllegalArgumentException) {
        fileOperationError("bad_request")
    } catch (_: IOException) {
        fileOperationError("files_failed")
    }
}

private fun fileName(request: JSONObject, key: String): String {
    val name = request.opt(key) as? String
    require(name != null && ProjectFiles.validName(name))
    return name
}

private const val PAGE_SIZE = 50
