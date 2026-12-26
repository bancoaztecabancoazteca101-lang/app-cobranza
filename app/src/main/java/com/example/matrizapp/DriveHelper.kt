package com.example.matrizapp

import android.content.Context
import android.net.Uri
import com.google.api.client.http.ByteArrayContent
import com.google.api.client.http.InputStreamContent
import com.google.api.services.drive.Drive
import com.google.api.services.drive.model.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class DriveHelper(private val driveService: Drive, private val context: Context) {
    private val folderIdCache = ConcurrentHashMap<String, String>()

    suspend fun uploadLocalFile(localFile: java.io.File, folderName: String, mimeType: String): String = withContext(Dispatchers.IO) {
        try {
            val folderKey = folderName.trimEnd('/')
            val folderId = folderIdCache[folderKey] ?: findOrCreateFolderId(folderKey).also { folderIdCache[folderKey] = it }
            val fileMetadata = File().apply { name = localFile.name; parents = listOf(folderId) }
            val googleFile = java.io.FileInputStream(localFile).use { input ->
                driveService.files().create(fileMetadata, InputStreamContent(mimeType, input))
                    .setFields("id, webViewLink").execute()
            }
            googleFile.webViewLink ?: "https://drive.google.com/file/d/" + googleFile.id + "/view"
        } catch (e: Exception) {
            throw IOException("Error en DriveHelper: " + e.message)
        }
    }

    suspend fun uploadFile(uri: Uri, folderName: String, mimeType: String): String = withContext(Dispatchers.IO) {
        try {
            val folderKey = folderName.trimEnd('/')
            val folderId = folderIdCache[folderKey] ?: findFolderIdByName(folderKey)?.also { folderIdCache[folderKey] = it }
                ?: throw IOException("No se encontró la carpeta remota: $folderName")
            val fileMetadata = File().apply {
                name = uri.lastPathSegment ?: "UPLOAD_${System.currentTimeMillis()}"
                parents = listOf(folderId)
            }
            val googleFile = context.contentResolver.openInputStream(uri)?.use { inputStream ->
                driveService.files().create(fileMetadata, InputStreamContent(mimeType, inputStream))
                    .setFields("id, webViewLink").execute()
            } ?: throw IOException("No se pudo abrir el archivo local")
            googleFile.webViewLink ?: "https://drive.google.com/file/d/${googleFile.id}/view"
        } catch (e: Exception) {
            throw IOException("Error en DriveHelper: ${e.message}")
        }
    }

    /** Borra de Drive los respaldos más viejos de [folderName]: deja solo los [keep] más recientes. Solo toca
     *  archivos `matriz_*.zip` dentro de esa carpeta. */
    suspend fun pruneBackups(folderName: String, keep: Int): Int = withContext(Dispatchers.IO) {
        val folderId = findFolderIdByName(folderName.trimEnd('/')) ?: return@withContext 0
        val query = "'$folderId' in parents and trashed = false and name contains 'matriz_' and mimeType != 'application/vnd.google-apps.folder'"
        val lista = driveService.files().list().setQ(query).setSpaces("drive").setOrderBy("createdTime desc")
            .setFields("files(id,name)").setPageSize(200).execute().files.orEmpty()
            .filter { it.name.startsWith("matriz_") && it.name.endsWith(".zip") }
        var borrados = 0
        lista.drop(keep).forEach { f -> runCatching { driveService.files().delete(f.id).execute(); borrados++ } }
        borrados
    }

    /** Respaldos `matriz_*.zip` de la carpeta [folderName] en Drive, del más nuevo al más viejo. */
    suspend fun listBackups(folderName: String): List<DriveBackupFile> = withContext(Dispatchers.IO) {
        val folderId = findFolderIdByName(folderName.trimEnd('/')) ?: return@withContext emptyList()
        val query = "'$folderId' in parents and trashed = false and name contains 'matriz_' and mimeType != 'application/vnd.google-apps.folder'"
        driveService.files().list().setQ(query).setSpaces("drive").setOrderBy("createdTime desc")
            .setFields("files(id,name,createdTime,size)").setPageSize(50).execute().files.orEmpty()
            .filter { it.name.startsWith("matriz_") && it.name.endsWith(".zip") }
            .map { DriveBackupFile(it.id, it.name, it.createdTime?.value ?: 0L, it.getSize() ?: 0L) }
    }

    private fun findOrCreateFolderId(name: String): String {
        findFolderIdByName(name)?.let { return it }
        val metadata = File().apply {
            this.name = name
            mimeType = "application/vnd.google-apps.folder"
        }
        return driveService.files().create(metadata).setFields("id").execute().id
            ?: throw IOException("No se pudo crear la carpeta $name en Drive")
    }

    private fun findFolderIdByName(name: String): String? {
        val query = "name = '${name.replace("'", "\\'")}' and mimeType = 'application/vnd.google-apps.folder' and trashed = false"
        val result = driveService.files().list().setQ(query).setSpaces("drive").setFields("files(id)").execute()
        return result.files?.firstOrNull()?.id
    }

    suspend fun findImageUrl(rawPath: String?): String? = withContext(Dispatchers.IO) {
        if (rawPath.isNullOrBlank()) return@withContext null
        if (rawPath.startsWith("http://") || rawPath.startsWith("https://")) return@withContext rawPath
        if (!rawPath.contains("/")) return@withContext null
        try {
            val partes = rawPath.trim('/').split("/")
            if (partes.isEmpty()) return@withContext null
            val fileName = partes.last()
            val escapedFileName = fileName.replace("'", "\\'")
            val folderName = partes.dropLast(1).joinToString("/")
            val folderId = folderIdCache[folderName] ?: findFolderIdByName(folderName)?.also { folderIdCache[folderName] = it }
            val file = if (folderId != null) {
                val q = "name = '$escapedFileName' and '$folderId' in parents and trashed = false"
                driveService.files().list().setQ(q).setSpaces("drive").setFields("files(id,webViewLink,name)").execute().files?.firstOrNull()
            } else null
            val resolved = file ?: run {
                val q = "name = '$escapedFileName' and trashed = false"
                driveService.files().list().setQ(q).setSpaces("drive").setFields("files(id,webViewLink,name)").execute().files?.firstOrNull()
            } ?: return@withContext null
            resolved.webViewLink ?: "https://drive.google.com/file/d/${resolved.id}/view"
        } catch (_: Exception) {
            null
        }
    }

    suspend fun downloadFile(urlOrId: String, destFile: java.io.File): Boolean = withContext(Dispatchers.IO) {
        try {
            val fileId = extractFileId(urlOrId) ?: return@withContext false
            java.io.FileOutputStream(destFile).use { out -> driveService.files().get(fileId).executeMediaAndDownloadTo(out) }
            destFile.exists() && destFile.length() > 0L
        } catch (_: Exception) { false }
    }

    suspend fun downloadByRelativePath(relativePath: String, destFile: java.io.File): Boolean = withContext(Dispatchers.IO) {
        try {
            val partes = relativePath.trim('/').split("/")
            if (partes.size < 2) return@withContext false
            val folderName = partes.dropLast(1).joinToString("/")
            val fileName = partes.last()
            val escapedFileName = fileName.replace("'", "\\'")
            val folderId = folderIdCache[folderName] ?: findFolderIdByName(folderName)?.also { folderIdCache[folderName] = it }
            val fileId = if (folderId != null) {
                val query = "name = '$escapedFileName' and '$folderId' in parents and trashed = false"
                driveService.files().list().setQ(query).setSpaces("drive").setFields("files(id)").execute().files?.firstOrNull()?.id
            } else null
            val resolvedFileId = fileId ?: run {
                val query = "name = '$escapedFileName' and trashed = false"
                driveService.files().list().setQ(query).setSpaces("drive").setFields("files(id)").execute().files?.firstOrNull()?.id
            } ?: return@withContext false
            java.io.FileOutputStream(destFile).use { out -> driveService.files().get(resolvedFileId).executeMediaAndDownloadTo(out) }
            destFile.exists() && destFile.length() > 0L
        } catch (_: Exception) { false }
    }

    /** Lista todos los archivos .json dentro de [folderName] en una sola llamada a Drive. */
    suspend fun listSyncFiles(folderName: String): Map<String, DriveSyncFileMeta> = withContext(Dispatchers.IO) {
        val folderKey = folderName.trimEnd('/')
        val folderId = folderIdCache[folderKey] ?: findOrCreateFolderId(folderKey).also { folderIdCache[folderKey] = it }
        val query = "'$folderId' in parents and trashed = false and mimeType != 'application/vnd.google-apps.folder'"
        val files = driveService.files().list()
            .setQ(query)
            .setSpaces("drive")
            .setOrderBy("modifiedTime desc")
            .setFields("files(id,name,modifiedTime,md5Checksum)")
            .setPageSize(200)
            .execute()
            .files
            .orEmpty()
        val mapa = LinkedHashMap<String, DriveSyncFileMeta>()
        for (f in files) {
            val nombre = f.name ?: continue
            // Si existieran duplicados por una condición de carrera inicial, conserva el más reciente.
            if (!mapa.containsKey(nombre)) {
                mapa[nombre] = DriveSyncFileMeta(
                    id = f.id,
                    name = nombre,
                    modifiedMillis = f.modifiedTime?.value ?: 0L,
                    md5 = f.md5Checksum
                )
            }
        }
        mapa
    }

    /** Descarga un archivo de texto UTF-8 (JSON de sincronización) desde Drive por su fileId. */
    suspend fun downloadTextFile(fileId: String): String? = withContext(Dispatchers.IO) {
        try {
            val out = ByteArrayOutputStream()
            driveService.files().get(fileId).executeMediaAndDownloadTo(out)
            out.toString(Charsets.UTF_8.name())
        } catch (_: Exception) {
            null
        }
    }

    /** Actualiza un JSON existente en sitio (sin crear duplicados) o lo crea en [folderName] si aún no existe. */
    suspend fun upsertTextFile(folderName: String, fileName: String, existingFileId: String?, content: String): DriveSyncFileMeta = withContext(Dispatchers.IO) {
        val folderKey = folderName.trimEnd('/')
        val folderId = folderIdCache[folderKey] ?: findOrCreateFolderId(folderKey).also { folderIdCache[folderKey] = it }
        val bytes = content.toByteArray(Charsets.UTF_8)
        val media = ByteArrayContent("application/json", bytes)
        val targetId = existingFileId ?: run {
            val escaped = fileName.replace("'", "\\'")
            val q = "name = '$escaped' and '$folderId' in parents and trashed = false"
            driveService.files().list().setQ(q).setSpaces("drive").setOrderBy("modifiedTime desc")
                .setFields("files(id)").setPageSize(1).execute().files?.firstOrNull()?.id
        }
        val saved = if (targetId != null) {
            driveService.files().update(targetId, null, media)
                .setFields("id,name,modifiedTime,md5Checksum").execute()
        } else {
            val meta = File().apply {
                name = fileName
                parents = listOf(folderId)
                mimeType = "application/json"
            }
            driveService.files().create(meta, media)
                .setFields("id,name,modifiedTime,md5Checksum").execute()
        }
        DriveSyncFileMeta(
            id = saved.id,
            name = saved.name ?: fileName,
            modifiedMillis = saved.modifiedTime?.value ?: System.currentTimeMillis(),
            md5 = saved.md5Checksum
        )
    }

    private fun extractFileId(urlOrId: String): String? = Regex("[-\\w]{25,}").find(urlOrId)?.value
}
/** Un respaldo que está en Drive (todavía no descargado). */
data class DriveBackupFile(val id: String, val name: String, val createdMillis: Long, val sizeBytes: Long)
/** Metadatos de un archivo JSON de sincronización en Drive (carpeta MATRIZ_SYNC). */
data class DriveSyncFileMeta(val id: String, val name: String, val modifiedMillis: Long, val md5: String?)
