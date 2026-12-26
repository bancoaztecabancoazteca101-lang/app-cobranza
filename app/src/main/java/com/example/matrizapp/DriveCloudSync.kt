package com.example.matrizapp

import android.content.Context
import android.net.Uri
import android.util.Log
import com.google.android.gms.auth.api.signin.GoogleSignIn
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.Locale

data class ModuloSyncResumen(
    val nombre: String,
    val etiqueta: String,
    val totalLocal: Int = 0,
    val subidos: Int = 0,
    val descargados: Int = 0,
    val fusionados: Int = 0,
    val eliminados: Int = 0,
    val error: String? = null
)

data class DriveCloudSyncState(
    val enCurso: Boolean = false,
    val ultimoExitoMillis: Long = 0L,
    val ultimoResumen: String = "",
    val ultimoError: String? = null,
    val detalleModulos: List<ModuloSyncResumen> = emptyList()
)

/**
 * Sincronización en la nube sobre Google Drive (carpeta `MATRIZ_SYNC/`) con fusión de 3 vías por registro.
 *
 * Complementa a Google Sheets (que ya sincroniza Matriz A-S, Pase, Solicitud, Ruta IA y Catálogos)
 * llevando a una única fuente de verdad compartida entre todos los teléfonos todos los módulos y
 * campos que antes eran solo locales:
 *  - registro_contactos (TT2, Casa, nombres y relaciones de Ref1-Ref4)
 *  - matriz_extra (ref3, ref4, diaPago, domicilioLaboral, diasAtraso, diasApertura, montoCobrado)
 *  - sem6 (Semana 6 completa + fotos subidas a Drive)
 *  - visitas_mapa y cartuchos_dia (Mapa y Seguimiento Por Día)
 *  - tickets_pago (Tickets OCR de Filtro Fecha)
 *  - informacion (Notas de capacitación + adjuntos PDF/foto en Drive)
 *  - plantillas_sms (Plantillas editadas de SMS y WhatsApp)
 *  - reglas_semana (Frecuencia y catchup por semana 1-5)
 *  - contactos_extra (Referencias de vecinos confirmadas en Filtrar)
 *  - control_manual (Tabla de Velocidades, Comisión y Bolsa Gerencia)
 *
 * Mantiene 100% locales los ajustes propios de cada aparato (SIM de llamadas/SMS, Bloques de horario,
 * interruptores de automatización y Contactos Google) para que un teléfono nunca pise la configuración de otro.
 */
class DriveCloudSync(
    private val context: Context,
    private val database: AppDatabase,
    private val driveHelper: DriveHelper
) {
    companion object {
        private const val TAG = "DriveCloudSync"
        const val FOLDER_SYNC = "MATRIZ_SYNC"
        const val FOLDER_SYNC_FILES = "MATRIZ_SYNC_FILES"
        private const val PREFS_NAME = "drive_cloud_sync_prefs"
        private const val KEY_LAST_OK = "last_ok_millis"
        private const val KEY_LAST_SUMMARY = "last_summary"
        private const val RETENCION_VISITAS_MS = 120L * 24 * 60 * 60 * 1000L

        private val syncMutex = Mutex()
        private val quickScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @Volatile private var quickJob: Job? = null

        private val _estado = MutableStateFlow(DriveCloudSyncState())
        val estado: StateFlow<DriveCloudSyncState> = _estado.asStateFlow()

        fun cargarEstadoPersistido(context: Context) {
            val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val lastOk = prefs.getLong(KEY_LAST_OK, 0L)
            val summary = prefs.getString(KEY_LAST_SUMMARY, "").orEmpty()
            if (_estado.value.ultimoExitoMillis == 0L && (lastOk > 0L || summary.isNotBlank())) {
                _estado.value = _estado.value.copy(ultimoExitoMillis = lastOk, ultimoResumen = summary)
            }
        }

        /** Borra solo la línea base local (ej. tras restaurar un ZIP) para que el próximo sync fusione limpio sin borrar datos nuevos de Drive. */
        fun limpiarBaseLocal(context: Context) {
            runCatching {
                File(context.filesDir, "drive_sync_base").deleteRecursively()
            }
        }

        /** Dispara una sincronización en segundo plano tras 2 s (agrupa varios guardados seguidos sin bloquear la UI). */
        fun programarSyncRapida(context: Context) {
            val appCtx = context.applicationContext
            if (GoogleSignIn.getLastSignedInAccount(appCtx) == null) return
            quickJob?.cancel()
            quickJob = quickScope.launch {
                delay(2_000L)
                runCatching {
                    val container = (appCtx as MainApplication).container
                    container.driveCloudSync.sincronizarTodo(silencioso = true)
                }
            }
        }
    }

    private val baseDir: File = File(context.filesDir, "drive_sync_base").apply { mkdirs() }
    private val deviceId: String by lazy { DeviceInfo.androidId(context) }

    private data class BaseEntry(val hash: String, val updatedAt: Long, val deleted: Boolean)
    private data class LocalBase(
        val cloudFileId: String? = null,
        val cloudModifiedMillis: Long = 0L,
        val cloudMd5: String? = null,
        val entries: MutableMap<String, BaseEntry> = LinkedHashMap()
    )
    private data class CloudRecord(
        val hash: String,
        val updatedAt: Long,
        val deleted: Boolean,
        val deviceId: String,
        val data: JSONObject?
    )

    private interface SyncModuleAdapter {
        val nombre: String
        val etiqueta: String
        suspend fun readLocal(): Map<String, JSONObject>
        /** Devuelve true si el registro quedó aplicado en Room (false si aún depende de otra fila que no existe). */
        suspend fun upsertLocal(key: String, data: JSONObject): Boolean
        suspend fun deleteLocal(key: String)
        /** Fusión personalizada cuando ambos teléfonos tienen datos distintos sin línea base o en conflicto. */
        fun mergeConflict(key: String, local: JSONObject, cloud: JSONObject, localUpdatedAt: Long, cloudUpdatedAt: Long, isFirstSync: Boolean): JSONObject {
            return if (cloudUpdatedAt >= localUpdatedAt) cloud else local
        }
        /** Permite subir adjuntos/fotos locales antes de mandar un registro a Drive (opcional). */
        suspend fun prepareBeforePush(key: String, local: JSONObject): JSONObject = local
    }

    init {
        cargarEstadoPersistido(context)
    }

    suspend fun sincronizarTodo(silencioso: Boolean = false): DriveCloudSyncState = withContext(Dispatchers.IO) {
        if (GoogleSignIn.getLastSignedInAccount(context) == null) {
            return@withContext _estado.value
        }
        syncMutex.withLock {
            cargarEstadoPersistido(context)
            _estado.value = _estado.value.copy(enCurso = true, ultimoError = null)
            val resultados = mutableListOf<ModuloSyncResumen>()
            try {
                val archivosNube = driveHelper.listSyncFiles(FOLDER_SYNC)
                val adaptadores = construirAdaptadores()
                for (adapter in adaptadores) {
                    val res = try {
                        sincronizarModulo(adapter, archivosNube["${adapter.nombre}.json"])
                    } catch (e: Exception) {
                        Log.e(TAG, "Error en módulo ${adapter.nombre}", e)
                        ModuloSyncResumen(
                            nombre = adapter.nombre,
                            etiqueta = adapter.etiqueta,
                            error = e.message ?: e.javaClass.simpleName
                        )
                    }
                    resultados.add(res)
                }

                val subidos = resultados.sumOf { it.subidos }
                val descargados = resultados.sumOf { it.descargados }
                val fusionados = resultados.sumOf { it.fusionados }
                val eliminados = resultados.sumOf { it.eliminados }
                val errores = resultados.filter { it.error != null }

                val resumen = buildString {
                    if (subidos == 0 && descargados == 0 && fusionados == 0 && eliminados == 0) {
                        append("Todo al día")
                    } else {
                        val partes = mutableListOf<String>()
                        if (descargados > 0) partes.add("$descargados bajados")
                        if (subidos > 0) partes.add("$subidos subidos")
                        if (fusionados > 0) partes.add("$fusionados fusionados")
                        if (eliminados > 0) partes.add("$eliminados borrados")
                        append(partes.joinToString(" · "))
                    }
                    if (errores.isNotEmpty()) append(" (${errores.size} con error)")
                }

                val ahora = System.currentTimeMillis()
                val primerError = errores.firstOrNull()?.let { "${it.etiqueta}: ${it.error}" }
                if (errores.isEmpty()) {
                    context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
                        .putLong(KEY_LAST_OK, ahora)
                        .putString(KEY_LAST_SUMMARY, resumen)
                        .apply()
                }
                val nuevoEstado = DriveCloudSyncState(
                    enCurso = false,
                    ultimoExitoMillis = if (errores.isEmpty()) ahora else _estado.value.ultimoExitoMillis,
                    ultimoResumen = resumen,
                    ultimoError = primerError,
                    detalleModulos = resultados
                )
                _estado.value = nuevoEstado
                nuevoEstado
            } catch (e: Exception) {
                Log.e(TAG, "Error general en DriveCloudSync", e)
                val msg = if (esErrorSinRed(e)) "Sin conexión: sincronización en nube pendiente." else (e.message ?: "Error al sincronizar con Drive")
                val fallido = _estado.value.copy(
                    enCurso = false,
                    ultimoError = if (silencioso && esErrorSinRed(e)) _estado.value.ultimoError else msg,
                    detalleModulos = if (resultados.isNotEmpty()) resultados else _estado.value.detalleModulos
                )
                _estado.value = fallido
                fallido
            }
        }
    }

    private suspend fun sincronizarModulo(
        adapter: SyncModuleAdapter,
        remoteMeta: DriveSyncFileMeta?
    ): ModuloSyncResumen {
        val base = leerBaseLocal(adapter.nombre)
        val localRaw = adapter.readLocal()
        val localHashes = localRaw.mapValues { (_, obj) -> sha256(canonicalJson(obj)) }

        val localChanged = hayCambiosLocales(localHashes, base.entries)
        val cloudChanged = when {
            remoteMeta == null -> false
            base.cloudFileId == null -> true
            base.cloudFileId != remoteMeta.id -> true
            remoteMeta.md5 != null && base.cloudMd5 != null -> remoteMeta.md5 != base.cloudMd5
            else -> remoteMeta.modifiedMillis != base.cloudModifiedMillis
        }

        // Ruta rápida: sin cambios locales ni cambios en Drive -> 0 descargas y 0 subidas.
        if (!localChanged && !cloudChanged) {
            return ModuloSyncResumen(nombre = adapter.nombre, etiqueta = adapter.etiqueta, totalLocal = localRaw.size)
        }

        // Descargar estado actual en la nube (si existe).
        val cloudMap: MutableMap<String, CloudRecord> = if (remoteMeta != null) {
            val texto = driveHelper.downloadTextFile(remoteMeta.id)
                ?: throw IllegalStateException("No se pudo descargar ${adapter.nombre}.json desde Drive")
            parsearNube(texto)
        } else {
            LinkedHashMap()
        }

        val ahora = System.currentTimeMillis()
        val allKeys = LinkedHashSet<String>().apply {
            addAll(localRaw.keys)
            addAll(base.entries.keys)
            addAll(cloudMap.keys)
        }

        var subidos = 0
        var descargados = 0
        var fusionados = 0
        var eliminados = 0
        var cloudDirty = false
        val nuevaBaseEntries = LinkedHashMap<String, BaseEntry>()

        for (key in allKeys) {
            val localObj = localRaw[key]
            val localHash = localHashes[key]
            val baseEntry = base.entries[key]
            val cloudRec = cloudMap[key]

            val localExiste = localObj != null
            val cloudActivo = cloudRec != null && !cloudRec.deleted && cloudRec.data != null
            val cloudEliminado = cloudRec != null && cloudRec.deleted

            // Caso 1: primera sincronización para esta clave (no existe en base local)
            if (baseEntry == null) {
                when {
                    localExiste && !cloudActivo && !cloudEliminado -> {
                        val preparado = adapter.prepareBeforePush(key, localObj!!)
                        val prepHash = sha256(canonicalJson(preparado))
                        cloudMap[key] = CloudRecord(prepHash, ahora, false, deviceId, preparado)
                        nuevaBaseEntries[key] = BaseEntry(prepHash, ahora, false)
                        cloudDirty = true
                        subidos++
                    }
                    !localExiste && cloudActivo -> {
                        val aplicado = adapter.upsertLocal(key, cloudRec!!.data!!)
                        if (aplicado) {
                            nuevaBaseEntries[key] = BaseEntry(cloudRec.hash, cloudRec.updatedAt, false)
                            descargados++
                        }
                    }
                    !localExiste && cloudEliminado -> {
                        nuevaBaseEntries[key] = BaseEntry("", cloudRec!!.updatedAt, true)
                    }
                    localExiste && cloudEliminado -> {
                        // El otro teléfono lo borró antes de que este sincronizara por primera vez;
                        // preservamos los datos locales si existen (más seguro: nunca perder datos nuevos)
                        // subiéndolos como versión nueva.
                        val preparado = adapter.prepareBeforePush(key, localObj!!)
                        val prepHash = sha256(canonicalJson(preparado))
                        cloudMap[key] = CloudRecord(prepHash, ahora, false, deviceId, preparado)
                        nuevaBaseEntries[key] = BaseEntry(prepHash, ahora, false)
                        cloudDirty = true
                        subidos++
                    }
                    localExiste && cloudActivo -> {
                        if (localHash == cloudRec!!.hash) {
                            nuevaBaseEntries[key] = BaseEntry(cloudRec.hash, cloudRec.updatedAt, false)
                        } else {
                            val merged = adapter.mergeConflict(key, localObj!!, cloudRec.data!!, ahora, cloudRec.updatedAt, isFirstSync = true)
                            val mergedPreparado = if (sha256(canonicalJson(merged)) != cloudRec.hash) {
                                adapter.prepareBeforePush(key, merged)
                            } else merged
                            val mergedHash = sha256(canonicalJson(mergedPreparado))
                            val aplicado = if (mergedHash != localHash) adapter.upsertLocal(key, mergedPreparado) else true
                            if (mergedHash != cloudRec.hash) {
                                cloudMap[key] = CloudRecord(mergedHash, maxOf(ahora, cloudRec.updatedAt + 1L), false, deviceId, mergedPreparado)
                                cloudDirty = true
                            }
                            if (aplicado) {
                                nuevaBaseEntries[key] = BaseEntry(mergedHash, maxOf(ahora, cloudRec.updatedAt), false)
                            }
                            if (mergedHash == cloudRec.hash) descargados++ else fusionados++
                        }
                    }
                }
                continue
            }

            // Con línea base: evaluamos exactamente qué lado cambió desde la última sincronización.
            val localModificado = if (baseEntry.deleted) localExiste else (!localExiste || localHash != baseEntry.hash)
            val cloudModificado = when {
                cloudRec == null -> !baseEntry.deleted
                baseEntry.deleted -> !cloudRec.deleted
                else -> cloudRec.deleted || cloudRec.hash != baseEntry.hash
            }

            when {
                !localModificado && !cloudModificado -> {
                    nuevaBaseEntries[key] = baseEntry
                }
                !localModificado && cloudModificado -> {
                    if (cloudRec == null || cloudRec.deleted || cloudRec.data == null) {
                        if (localExiste) {
                            adapter.deleteLocal(key)
                            eliminados++
                        }
                        nuevaBaseEntries[key] = BaseEntry("", cloudRec?.updatedAt ?: ahora, true)
                    } else {
                        val aplicado = adapter.upsertLocal(key, cloudRec.data)
                        if (aplicado) {
                            nuevaBaseEntries[key] = BaseEntry(cloudRec.hash, cloudRec.updatedAt, false)
                            descargados++
                        } else {
                            nuevaBaseEntries[key] = baseEntry
                        }
                    }
                }
                localModificado && !cloudModificado -> {
                    if (!localExiste) {
                        // Borrado localmente desde la última sync -> propagar borrado lógico a Drive.
                        cloudMap[key] = CloudRecord("", ahora, true, deviceId, null)
                        nuevaBaseEntries[key] = BaseEntry("", ahora, true)
                        cloudDirty = true
                        eliminados++
                    } else {
                        val preparado = adapter.prepareBeforePush(key, localObj!!)
                        val prepHash = sha256(canonicalJson(preparado))
                        cloudMap[key] = CloudRecord(prepHash, ahora, false, deviceId, preparado)
                        nuevaBaseEntries[key] = BaseEntry(prepHash, ahora, false)
                        cloudDirty = true
                        subidos++
                    }
                }
                else -> {
                    // Conflicto real: ambos lados cambiaron entre sincronizaciones.
                    when {
                        !localExiste && (cloudRec == null || cloudRec.deleted) -> {
                            nuevaBaseEntries[key] = BaseEntry("", maxOf(ahora, cloudRec?.updatedAt ?: 0L), true)
                        }
                        !localExiste && cloudActivo -> {
                            // Local lo borró pero el otro teléfono lo editó: conservar el dato editado de la nube (más seguro).
                            val aplicado = adapter.upsertLocal(key, cloudRec!!.data!!)
                            if (aplicado) {
                                nuevaBaseEntries[key] = BaseEntry(cloudRec.hash, cloudRec.updatedAt, false)
                                descargados++
                            }
                        }
                        localExiste && (cloudRec == null || cloudRec.deleted) -> {
                            // El otro teléfono lo borró pero aquí se editó: conservar la edición local.
                            val preparado = adapter.prepareBeforePush(key, localObj!!)
                            val prepHash = sha256(canonicalJson(preparado))
                            cloudMap[key] = CloudRecord(prepHash, ahora, false, deviceId, preparado)
                            nuevaBaseEntries[key] = BaseEntry(prepHash, ahora, false)
                            cloudDirty = true
                            subidos++
                        }
                        localExiste && cloudActivo -> {
                            if (localHash == cloudRec!!.hash) {
                                nuevaBaseEntries[key] = BaseEntry(cloudRec.hash, maxOf(ahora, cloudRec.updatedAt), false)
                            } else {
                                val merged = adapter.mergeConflict(key, localObj!!, cloudRec.data!!, ahora, cloudRec.updatedAt, isFirstSync = false)
                                val mergedPreparado = if (sha256(canonicalJson(merged)) != cloudRec.hash) {
                                    adapter.prepareBeforePush(key, merged)
                                } else merged
                                val mergedHash = sha256(canonicalJson(mergedPreparado))
                                val aplicado = if (mergedHash != localHash) adapter.upsertLocal(key, mergedPreparado) else true
                                if (mergedHash != cloudRec.hash) {
                                    cloudMap[key] = CloudRecord(mergedHash, maxOf(ahora, cloudRec.updatedAt + 1L), false, deviceId, mergedPreparado)
                                    cloudDirty = true
                                }
                                if (aplicado) {
                                    nuevaBaseEntries[key] = BaseEntry(mergedHash, maxOf(ahora, cloudRec.updatedAt), false)
                                }
                                fusionados++
                            }
                        }
                    }
                }
            }
        }

        // Subir a Drive solo si hubo cambios en el estado de la nube (actualiza el mismo archivo en sitio).
        val metaFinal = if (cloudDirty) {
            val payload = serializarNube(adapter.nombre, ahora, cloudMap)
            driveHelper.upsertTextFile(FOLDER_SYNC, "${adapter.nombre}.json", remoteMeta?.id, payload)
        } else {
            remoteMeta
        }

        guardarBaseLocal(
            adapter.nombre,
            LocalBase(
                cloudFileId = metaFinal?.id ?: base.cloudFileId,
                cloudModifiedMillis = metaFinal?.modifiedMillis ?: base.cloudModifiedMillis,
                cloudMd5 = metaFinal?.md5 ?: base.cloudMd5,
                entries = nuevaBaseEntries
            )
        )

        val totalFinal = adapter.readLocal().size
        return ModuloSyncResumen(
            nombre = adapter.nombre,
            etiqueta = adapter.etiqueta,
            totalLocal = totalFinal,
            subidos = subidos,
            descargados = descargados,
            fusionados = fusionados,
            eliminados = eliminados
        )
    }

    private fun hayCambiosLocales(localHashes: Map<String, String>, baseEntries: Map<String, BaseEntry>): Boolean {
        for ((k, hash) in localHashes) {
            val b = baseEntries[k] ?: return true
            if (b.deleted || b.hash != hash) return true
        }
        for ((k, b) in baseEntries) {
            if (!b.deleted && !localHashes.containsKey(k)) return true
        }
        return false
    }

    // ──────────────────────── Adaptadores de los 11 módulos ────────────────────────

    private fun construirAdaptadores(): List<SyncModuleAdapter> = listOf(
        adaptadorRegistroContactos(),
        adaptadorMatrizExtra(),
        adaptadorSem6(),
        adaptadorVisitasMapa(),
        adaptadorCartuchosDia(),
        adaptadorTicketsPago(),
        adaptadorInformacion(),
        adaptadorPlantillasSms(),
        adaptadorReglasSemana(),
        adaptadorContactosExtra(),
        adaptadorControlManual()
    )

    private fun adaptadorRegistroContactos(): SyncModuleAdapter = object : SyncModuleAdapter {
        override val nombre = "registro_contactos"
        override val etiqueta = "TT2, Casa y nombres de Ref"
        private val dao = database.registroContactosDao()

        override suspend fun readLocal(): Map<String, JSONObject> =
            dao.obtenerTodos().filterNot { it.estaVacio() }.associate { e ->
                e.id.trim() to JSONObject().apply {
                    put("numTT2", e.numTT2.trim())
                    put("numCasa", e.numCasa.trim())
                    put("ref1Nombre", e.ref1Nombre.trim())
                    put("ref1Relacion", e.ref1Relacion.trim())
                    put("ref2Nombre", e.ref2Nombre.trim())
                    put("ref2Relacion", e.ref2Relacion.trim())
                    put("ref3Nombre", e.ref3Nombre.trim())
                    put("ref3Relacion", e.ref3Relacion.trim())
                    put("ref4Nombre", e.ref4Nombre.trim())
                    put("ref4Relacion", e.ref4Relacion.trim())
                }
            }

        override suspend fun upsertLocal(key: String, data: JSONObject): Boolean {
            val e = RegistroContactosEntity(
                id = key,
                numTT2 = data.optString("numTT2"),
                numCasa = data.optString("numCasa"),
                ref1Nombre = data.optString("ref1Nombre"),
                ref1Relacion = data.optString("ref1Relacion"),
                ref2Nombre = data.optString("ref2Nombre"),
                ref2Relacion = data.optString("ref2Relacion"),
                ref3Nombre = data.optString("ref3Nombre"),
                ref3Relacion = data.optString("ref3Relacion"),
                ref4Nombre = data.optString("ref4Nombre"),
                ref4Relacion = data.optString("ref4Relacion")
            )
            if (e.estaVacio()) dao.eliminar(key) else dao.guardar(e)
            return true
        }

        override suspend fun deleteLocal(key: String) {
            dao.eliminar(key)
        }

        override fun mergeConflict(
            key: String,
            local: JSONObject,
            cloud: JSONObject,
            localUpdatedAt: Long,
            cloudUpdatedAt: Long,
            isFirstSync: Boolean
        ): JSONObject {
            val campos = listOf("numTT2", "numCasa", "ref1Nombre", "ref1Relacion", "ref2Nombre", "ref2Relacion", "ref3Nombre", "ref3Relacion", "ref4Nombre", "ref4Relacion")
            val preferirNube = cloudUpdatedAt >= localUpdatedAt
            return JSONObject().apply {
                for (c in campos) {
                    val lv = local.optString(c).trim()
                    val cv = cloud.optString(c).trim()
                    val elegido = when {
                        lv.isBlank() -> cv
                        cv.isBlank() -> lv
                        preferirNube -> cv
                        else -> lv
                    }
                    put(c, elegido)
                }
            }
        }
    }

    private fun adaptadorMatrizExtra(): SyncModuleAdapter = object : SyncModuleAdapter {
        override val nombre = "matriz_extra"
        override val etiqueta = "Matriz (Ref3, Ref4, Día pago, Descuento hoy, Atraso, Monto)"
        private val dao = database.matrizDao()

        override suspend fun readLocal(): Map<String, JSONObject> {
            val hoy = DateUtils.hoyClaveYyyyMmDd()
            val mapa = LinkedHashMap<String, JSONObject>()
            for (m in dao.getTodosParaSync()) {
                val r3 = m.ref3?.trim().orEmpty()
                val r4 = m.ref4?.trim().orEmpty()
                val dp = m.diaPago?.trim().orEmpty()
                val dl = m.domicilioLaboral?.trim().orEmpty()
                val da = m.diasAtraso?.trim().orEmpty()
                val dap = m.diasApertura?.trim().orEmpty()
                val mc = m.montoCobrado
                val descP = m.descuentoPago?.trim()?.removePrefix("$")?.trim().orEmpty()
                val descA = m.descuentoAhorro?.trim()?.removePrefix("$")?.trim().orEmpty()
                val descFecha = if (descP.isNotEmpty() || descA.isNotEmpty()) hoy else ""
                if (r3.isEmpty() && r4.isEmpty() && dp.isEmpty() && dl.isEmpty() && da.isEmpty() && dap.isEmpty() && mc == null && descP.isEmpty() && descA.isEmpty()) continue
                mapa[m.id] = JSONObject().apply {
                    put("ref3", r3)
                    put("ref4", r4)
                    put("diaPago", dp)
                    put("domicilioLaboral", dl)
                    put("diasAtraso", da)
                    put("diasApertura", dap)
                    if (mc != null) put("montoCobrado", mc) else put("montoCobrado", JSONObject.NULL)
                    put("descuentoPago", descP)
                    put("descuentoAhorro", descA)
                    put("descuentoFecha", descFecha)
                }
            }
            return mapa
        }

        override suspend fun upsertLocal(key: String, data: JSONObject): Boolean {
            if (dao.getById(key) == null) return false
            val hoy = DateUtils.hoyClaveYyyyMmDd()
            val descVigente = data.optString("descuentoFecha").trim() == hoy
            dao.actualizarCamposExtraDesdeNube(
                id = key,
                ref3 = data.optString("ref3").takeIf { it.isNotBlank() },
                ref4 = data.optString("ref4").takeIf { it.isNotBlank() },
                diaPago = data.optString("diaPago").takeIf { it.isNotBlank() },
                domicilioLaboral = data.optString("domicilioLaboral").takeIf { it.isNotBlank() },
                diasAtraso = data.optString("diasAtraso").takeIf { it.isNotBlank() },
                diasApertura = data.optString("diasApertura").takeIf { it.isNotBlank() },
                montoCobrado = if (data.isNull("montoCobrado")) null else data.optDouble("montoCobrado").takeUnless { it.isNaN() },
                descuentoPago = if (descVigente) data.optString("descuentoPago").trim().takeIf { it.isNotBlank() } else null,
                descuentoAhorro = if (descVigente) data.optString("descuentoAhorro").trim().takeIf { it.isNotBlank() } else null
            )
            return true
        }

        override suspend fun deleteLocal(key: String) {
            if (dao.getById(key) == null) return
            dao.actualizarCamposExtraDesdeNube(key, null, null, null, null, null, null, null, null, null)
        }

        override fun mergeConflict(
            key: String,
            local: JSONObject,
            cloud: JSONObject,
            localUpdatedAt: Long,
            cloudUpdatedAt: Long,
            isFirstSync: Boolean
        ): JSONObject {
            val hoy = DateUtils.hoyClaveYyyyMmDd()
            val camposTexto = listOf("ref3", "ref4", "diaPago", "domicilioLaboral", "diasAtraso", "diasApertura")
            val preferirNube = cloudUpdatedAt >= localUpdatedAt
            return JSONObject().apply {
                for (c in camposTexto) {
                    val lv = local.optString(c).trim()
                    val cv = cloud.optString(c).trim()
                    put(c, when {
                        lv.isBlank() -> cv
                        cv.isBlank() -> lv
                        preferirNube -> cv
                        else -> lv
                    })
                }
                val lMc = if (local.isNull("montoCobrado")) null else local.optDouble("montoCobrado").takeUnless { it.isNaN() }
                val cMc = if (cloud.isNull("montoCobrado")) null else cloud.optDouble("montoCobrado").takeUnless { it.isNaN() }
                val mcFinal = when {
                    lMc == null -> cMc
                    cMc == null -> lMc
                    preferirNube -> cMc
                    else -> lMc
                }
                if (mcFinal != null) put("montoCobrado", mcFinal) else put("montoCobrado", JSONObject.NULL)

                val lDescVigente = local.optString("descuentoFecha").trim() == hoy
                val cDescVigente = cloud.optString("descuentoFecha").trim() == hoy
                val lDescP = if (lDescVigente) local.optString("descuentoPago").trim() else ""
                val cDescP = if (cDescVigente) cloud.optString("descuentoPago").trim() else ""
                val lDescA = if (lDescVigente) local.optString("descuentoAhorro").trim() else ""
                val cDescA = if (cDescVigente) cloud.optString("descuentoAhorro").trim() else ""
                val descPFinal = when {
                    lDescP.isBlank() -> cDescP
                    cDescP.isBlank() -> lDescP
                    preferirNube -> cDescP
                    else -> lDescP
                }
                val descAFinal = when {
                    lDescA.isBlank() -> cDescA
                    cDescA.isBlank() -> lDescA
                    preferirNube -> cDescA
                    else -> lDescA
                }
                put("descuentoPago", descPFinal)
                put("descuentoAhorro", descAFinal)
                put("descuentoFecha", if (descPFinal.isNotBlank() || descAFinal.isNotBlank()) hoy else "")
            }
        }
    }

    private fun adaptadorSem6(): SyncModuleAdapter = object : SyncModuleAdapter {
        override val nombre = "sem6"
        override val etiqueta = "Semana 6"
        private val dao = database.sem6Dao()

        override suspend fun readLocal(): Map<String, JSONObject> =
            dao.obtenerTodos().associate { e ->
                "${e.hoja}|${e.id}" to JSONObject().apply {
                    put("hoja", e.hoja)
                    put("id", e.id)
                    put("nombre", e.nombre)
                    put("sem", e.sem)
                    put("req", e.req)
                    put("cu", e.cu)
                    put("ubicacion", e.ubicacion)
                    put("imagenUrl", e.imagenUrl ?: "")
                    put("colonia", e.colonia)
                    put("visitas", e.visitas)
                    put("ultimaFechaVisita", e.ultimaFechaVisita)
                    put("numTT", e.numTT)
                    put("seContiene", e.seContiene)
                    put("susceptible", e.susceptible)
                    put("observaciones", e.observaciones)
                    put("capital", e.capital)
                    put("abono", e.abono)
                    put("planes", e.planes)
                    put("imagenUrl2", e.imagenUrl2 ?: "")
                    put("imagenUrl3", e.imagenUrl3 ?: "")
                    put("diaPago", e.diaPago)
                    put("fotoTitular", e.fotoTitular ?: "")
                    put("tienePlan", e.tienePlan)
                    put("compromiso", e.compromiso)
                }
            }

        override suspend fun prepareBeforePush(key: String, local: JSONObject): JSONObject {
            val copia = JSONObject(local.toString())
            val hoja = copia.optString("hoja")
            val id = copia.optString("id")
            for (campo in listOf("imagenUrl", "imagenUrl2", "imagenUrl3", "fotoTitular")) {
                val valor = copia.optString(campo).trim()
                if (valor.isBlank() || valor.startsWith("http://") || valor.startsWith("https://")) continue
                val urlSubida = subirFotoLocalSiExiste(valor)
                if (urlSubida != null) {
                    copia.put(campo, urlSubida)
                    when (campo) {
                        "fotoTitular" -> dao.actualizarFotoTitular(hoja, id, urlSubida)
                        "imagenUrl2" -> dao.actualizarImagen2(hoja, id, urlSubida)
                        "imagenUrl3" -> dao.actualizarImagen3(hoja, id, urlSubida)
                    }
                }
            }
            return copia
        }

        override suspend fun upsertLocal(key: String, data: JSONObject): Boolean {
            val hoja = data.optString("hoja").ifBlank { key.substringBefore('|') }
            val id = data.optString("id").ifBlank { key.substringAfter('|') }
            if (hoja.isBlank() || id.isBlank()) return false
            dao.guardar(
                Sem6RegistroEntity(
                    hoja = hoja,
                    id = id,
                    nombre = data.optString("nombre"),
                    sem = data.optString("sem", "6"),
                    req = data.optString("req"),
                    cu = data.optString("cu"),
                    ubicacion = data.optString("ubicacion"),
                    imagenUrl = data.optString("imagenUrl").takeIf { it.isNotBlank() },
                    colonia = data.optString("colonia"),
                    visitas = data.optInt("visitas", 0),
                    ultimaFechaVisita = data.optString("ultimaFechaVisita"),
                    numTT = data.optString("numTT"),
                    seContiene = data.optString("seContiene"),
                    susceptible = data.optString("susceptible"),
                    observaciones = data.optString("observaciones"),
                    capital = data.optString("capital"),
                    abono = data.optString("abono"),
                    planes = data.optString("planes"),
                    imagenUrl2 = data.optString("imagenUrl2").takeIf { it.isNotBlank() },
                    imagenUrl3 = data.optString("imagenUrl3").takeIf { it.isNotBlank() },
                    diaPago = data.optString("diaPago"),
                    fotoTitular = data.optString("fotoTitular").takeIf { it.isNotBlank() },
                    tienePlan = data.optString("tienePlan"),
                    compromiso = data.optString("compromiso")
                )
            )
            return true
        }

        override suspend fun deleteLocal(key: String) {
            val hoja = key.substringBefore('|')
            val id = key.substringAfter('|', "")
            if (hoja.isNotBlank() && id.isNotBlank()) dao.eliminar(hoja, id)
        }

        override fun mergeConflict(
            key: String,
            local: JSONObject,
            cloud: JSONObject,
            localUpdatedAt: Long,
            cloudUpdatedAt: Long,
            isFirstSync: Boolean
        ): JSONObject {
            val preferirNube = cloudUpdatedAt >= localUpdatedAt
            val base = JSONObject((if (preferirNube) cloud else local).toString())
            val otro = if (preferirNube) local else cloud
            val camposTexto = listOf("req", "cu", "ubicacion", "imagenUrl", "colonia", "ultimaFechaVisita", "numTT", "seContiene", "susceptible", "observaciones", "capital", "abono", "planes", "imagenUrl2", "imagenUrl3", "diaPago", "fotoTitular", "tienePlan", "compromiso")
            for (c in camposTexto) {
                if (base.optString(c).isBlank() && otro.optString(c).isNotBlank()) {
                    base.put(c, otro.optString(c))
                }
            }
            base.put("visitas", maxOf(local.optInt("visitas", 0), cloud.optInt("visitas", 0)))
            return base
        }
    }

    private fun adaptadorVisitasMapa(): SyncModuleAdapter = object : SyncModuleAdapter {
        override val nombre = "visitas_mapa"
        override val etiqueta = "Visitas de Mapa"
        private val dao = database.visitaMapaDao()

        override suspend fun readLocal(): Map<String, JSONObject> {
            val limite = inicioDelDia() - RETENCION_VISITAS_MS
            return dao.obtenerTodasVisitas()
                .filter { it.fechaDia >= limite }
                .associate { v ->
                    "${v.clave}|${v.fechaDia}" to JSONObject().apply {
                        put("clave", v.clave)
                        put("fechaDia", v.fechaDia)
                        put("nombre", v.nombre)
                        put("ubicacion", v.ubicacion)
                        put("matrizId", v.matrizId ?: "")
                        put("cartucho", v.cartucho)
                        put("timestamp", v.timestamp)
                    }
                }
        }

        override suspend fun upsertLocal(key: String, data: JSONObject): Boolean {
            val clave = data.optString("clave")
            val fechaDia = data.optLong("fechaDia", 0L)
            if (clave.isBlank() || fechaDia <= 0L) return false
            dao.reemplazar(
                VisitaMapaEntity(
                    clave = clave,
                    fechaDia = fechaDia,
                    nombre = data.optString("nombre"),
                    ubicacion = data.optString("ubicacion"),
                    matrizId = data.optString("matrizId").takeIf { it.isNotBlank() },
                    cartucho = data.optInt("cartucho", 1),
                    timestamp = data.optLong("timestamp", System.currentTimeMillis())
                )
            )
            return true
        }

        override suspend fun deleteLocal(key: String) {
            val clave = key.substringBefore('|')
            val fechaDia = key.substringAfter('|', "").toLongOrNull() ?: return
            dao.eliminarVisita(clave, fechaDia)
        }

        override fun mergeConflict(
            key: String,
            local: JSONObject,
            cloud: JSONObject,
            localUpdatedAt: Long,
            cloudUpdatedAt: Long,
            isFirstSync: Boolean
        ): JSONObject {
            val ganador = if (cloud.optLong("timestamp") >= local.optLong("timestamp")) cloud else local
            val otro = if (ganador === cloud) local else cloud
            return JSONObject(ganador.toString()).apply {
                if (optString("ubicacion").isBlank() && otro.optString("ubicacion").isNotBlank()) {
                    put("ubicacion", otro.optString("ubicacion"))
                }
            }
        }
    }

    private fun adaptadorCartuchosDia(): SyncModuleAdapter = object : SyncModuleAdapter {
        override val nombre = "cartuchos_dia"
        override val etiqueta = "Cartuchos por día"
        private val dao = database.visitaMapaDao()

        override suspend fun readLocal(): Map<String, JSONObject> {
            val limite = inicioDelDia() - RETENCION_VISITAS_MS
            return dao.obtenerTodosCartuchos()
                .filter { it.fechaDia >= limite }
                .associate { c ->
                    c.fechaDia.toString() to JSONObject().apply {
                        put("fechaDia", c.fechaDia)
                        put("cartuchoActivo", c.cartuchoActivo)
                    }
                }
        }

        override suspend fun upsertLocal(key: String, data: JSONObject): Boolean {
            val fechaDia = data.optLong("fechaDia", key.toLongOrNull() ?: 0L)
            if (fechaDia <= 0L) return false
            dao.guardarCartucho(CartuchoDiaEntity(fechaDia = fechaDia, cartuchoActivo = data.optInt("cartuchoActivo", 1)))
            return true
        }

        override suspend fun deleteLocal(key: String) {
            // Los cartuchos por día no se borran destructivamente.
        }

        override fun mergeConflict(
            key: String,
            local: JSONObject,
            cloud: JSONObject,
            localUpdatedAt: Long,
            cloudUpdatedAt: Long,
            isFirstSync: Boolean
        ): JSONObject {
            return JSONObject().apply {
                put("fechaDia", local.optLong("fechaDia", cloud.optLong("fechaDia")))
                put("cartuchoActivo", maxOf(local.optInt("cartuchoActivo", 1), cloud.optInt("cartuchoActivo", 1)))
            }
        }
    }

    private fun adaptadorTicketsPago(): SyncModuleAdapter = object : SyncModuleAdapter {
        override val nombre = "tickets_pago"
        override val etiqueta = "Tickets de pago (OCR)"
        private val dao = database.ticketPagoDao()

        override suspend fun readLocal(): Map<String, JSONObject> =
            dao.obtenerTodos().associate { t ->
                t.id to JSONObject().apply {
                    put("id", t.id)
                    put("fecha", t.fecha)
                    put("nombre", t.nombre ?: "")
                    put("cu", t.cu ?: "")
                    put("monto", t.monto)
                }
            }

        override suspend fun upsertLocal(key: String, data: JSONObject): Boolean {
            val id = data.optString("id").ifBlank { key }
            if (id.isBlank()) return false
            dao.guardarReemplazando(
                TicketPagoEntity(
                    id = id,
                    fecha = data.optLong("fecha", System.currentTimeMillis()),
                    nombre = data.optString("nombre").takeIf { it.isNotBlank() },
                    cu = data.optString("cu").takeIf { it.isNotBlank() },
                    monto = data.optDouble("monto", 0.0)
                )
            )
            return true
        }

        override suspend fun deleteLocal(key: String) {
            dao.borrar(key)
        }
    }

    private fun adaptadorInformacion(): SyncModuleAdapter = object : SyncModuleAdapter {
        override val nombre = "informacion"
        override val etiqueta = "Información y adjuntos"
        private val dao = database.informacionDao()
        private val carpetaInfo: File = File(context.filesDir, "informacion").apply { mkdirs() }

        private fun claveNota(n: InformacionEntity): String =
            if (n.creado > 0L) n.creado.toString() else "local_${n.id}"

        override suspend fun readLocal(): Map<String, JSONObject> =
            dao.obtenerTodas().associate { n ->
                val adjuntos = parseAdjuntos(n.adjuntos)
                val adjArr = JSONArray()
                for (a in adjuntos) {
                    adjArr.put(JSONObject().apply {
                        put("nombre", a.nombre)
                        put("mime", a.mime)
                        if (a.ocr != null) put("ocr", a.ocr)
                        if (!a.driveUrl.isNullOrBlank()) put("driveUrl", a.driveUrl)
                        // Nombre de archivo local relativo (no ruta absoluta, porque varía por teléfono)
                        put("archivoLocal", File(a.ruta).name)
                    })
                }
                claveNota(n) to JSONObject().apply {
                    put("titulo", n.titulo)
                    put("texto", n.texto)
                    put("creado", n.creado)
                    put("actualizado", n.actualizado)
                    put("adjuntos", adjArr)
                }
            }

        override suspend fun prepareBeforePush(key: String, local: JSONObject): JSONObject {
            val notasLocales = dao.obtenerTodas()
            val notaActual = notasLocales.firstOrNull { claveNota(it) == key } ?: return local
            val adjuntosLocales = parseAdjuntos(notaActual.adjuntos)
            if (adjuntosLocales.isEmpty()) return local

            var cambioLocal = false
            val actualizados = adjuntosLocales.map { adj ->
                if (!adj.driveUrl.isNullOrBlank()) return@map adj
                val archivo = File(adj.ruta)
                if (!archivo.exists() || archivo.length() <= 0L) return@map adj
                val url = runCatching {
                    driveHelper.uploadLocalFile(archivo, FOLDER_SYNC_FILES, adj.mime.ifBlank { "application/octet-stream" })
                }.getOrNull()
                if (url != null) {
                    cambioLocal = true
                    adj.copy(driveUrl = url)
                } else adj
            }
            if (cambioLocal) {
                val driveUrlPorRuta = actualizados.associate { it.ruta to it.driveUrl }
                val fresca = dao.obtener(notaActual.id)
                if (fresca != null) {
                    val fusionados = parseAdjuntos(fresca.adjuntos).map { adj ->
                        val urlNueva = driveUrlPorRuta[adj.ruta]
                        if (adj.driveUrl.isNullOrBlank() && !urlNueva.isNullOrBlank()) adj.copy(driveUrl = urlNueva) else adj
                    }
                    dao.actualizarAdjuntos(fresca.id, adjuntosAJson(fusionados))
                }
            }

            val copia = JSONObject(local.toString())
            val adjArr = JSONArray()
            for (a in actualizados) {
                adjArr.put(JSONObject().apply {
                    put("nombre", a.nombre)
                    put("mime", a.mime)
                    if (a.ocr != null) put("ocr", a.ocr)
                    if (!a.driveUrl.isNullOrBlank()) put("driveUrl", a.driveUrl)
                    put("archivoLocal", File(a.ruta).name)
                })
            }
            copia.put("adjuntos", adjArr)
            return copia
        }

        override suspend fun upsertLocal(key: String, data: JSONObject): Boolean {
            val existente = dao.obtenerTodas().firstOrNull { claveNota(it) == key }
            val adjArr = data.optJSONArray("adjuntos") ?: JSONArray()
            val listaFinal = mutableListOf<AdjuntoInfo>()
            for (i in 0 until adjArr.length()) {
                val o = adjArr.optJSONObject(i) ?: continue
                val nombre = o.optString("nombre", "archivo")
                val mime = o.optString("mime", "application/octet-stream")
                val ocr = if (o.has("ocr") && !o.isNull("ocr")) o.optString("ocr") else null
                val driveUrl = o.optString("driveUrl").takeIf { it.isNotBlank() }
                val nombreSeguro = o.optString("archivoLocal").ifBlank {
                    "${key}_${i}_${nombre.replace(Regex("[^A-Za-z0-9._-]"), "_")}"
                }
                val destino = File(carpetaInfo, nombreSeguro)
                if ((!destino.exists() || destino.length() == 0L) && driveUrl != null) {
                    runCatching { driveHelper.downloadFile(driveUrl, destino) }
                }
                listaFinal.add(AdjuntoInfo(nombre = nombre, ruta = destino.absolutePath, mime = mime, ocr = ocr, driveUrl = driveUrl))
            }
            dao.guardar(
                InformacionEntity(
                    id = existente?.id ?: 0L,
                    titulo = data.optString("titulo"),
                    texto = data.optString("texto"),
                    adjuntos = adjuntosAJson(listaFinal),
                    creado = data.optLong("creado", key.toLongOrNull() ?: System.currentTimeMillis()),
                    actualizado = data.optLong("actualizado", System.currentTimeMillis())
                )
            )
            return true
        }

        override suspend fun deleteLocal(key: String) {
            val existente = dao.obtenerTodas().firstOrNull { claveNota(it) == key } ?: return
            parseAdjuntos(existente.adjuntos).forEach { runCatching { File(it.ruta).delete() } }
            dao.eliminar(existente.id)
        }

        override fun mergeConflict(
            key: String,
            local: JSONObject,
            cloud: JSONObject,
            localUpdatedAt: Long,
            cloudUpdatedAt: Long,
            isFirstSync: Boolean
        ): JSONObject {
            return if (cloud.optLong("actualizado") >= local.optLong("actualizado")) cloud else local
        }
    }

    private fun adaptadorPlantillasSms(): SyncModuleAdapter = object : SyncModuleAdapter {
        override val nombre = "plantillas_sms"
        override val etiqueta = "Plantillas SMS y WhatsApp"
        private val dao = database.plantillaSmsDao()

        override suspend fun readLocal(): Map<String, JSONObject> =
            dao.obtenerTodas().associate { p ->
                "${p.tipo}|${p.semana}|${p.slot}" to JSONObject().apply {
                    put("tipo", p.tipo)
                    put("semana", p.semana)
                    put("slot", p.slot)
                    put("texto", p.texto)
                }
            }

        override suspend fun upsertLocal(key: String, data: JSONObject): Boolean {
            val tipo = data.optString("tipo")
            val semana = data.optInt("semana", 0)
            val slot = data.optInt("slot", 0)
            val texto = data.optString("texto")
            if (tipo.isBlank() || semana <= 0 || slot <= 0) return false
            val actualizadas = dao.actualizarTextoPorClave(tipo, semana, slot, texto)
            if (actualizadas == 0) {
                dao.insertarIgnorando(listOf(PlantillaSmsEntity(tipo = tipo, semana = semana, slot = slot, texto = texto)))
                dao.actualizarTextoPorClave(tipo, semana, slot, texto)
            }
            return true
        }

        override suspend fun deleteLocal(key: String) {
            // Las plantillas se desactivan dejándolas en blanco, nunca borrando la fila.
        }

        override fun mergeConflict(
            key: String,
            local: JSONObject,
            cloud: JSONObject,
            localUpdatedAt: Long,
            cloudUpdatedAt: Long,
            isFirstSync: Boolean
        ): JSONObject {
            if (isFirstSync) {
                val tipo = local.optString("tipo")
                val sem = local.optInt("semana", 0)
                val slot = local.optInt("slot", 0)
                val fabrica = PlantillasSemillaSms.textoDeFabrica(tipo, sem, slot)
                val localEsFabrica = fabrica != null && local.optString("texto") == fabrica
                val cloudEsFabrica = fabrica != null && cloud.optString("texto") == fabrica
                if (localEsFabrica && !cloudEsFabrica) return cloud
                if (!localEsFabrica && cloudEsFabrica) return local
            }
            return if (cloudUpdatedAt >= localUpdatedAt) cloud else local
        }
    }

    private fun adaptadorReglasSemana(): SyncModuleAdapter = object : SyncModuleAdapter {
        override val nombre = "reglas_semana"
        override val etiqueta = "Reglas por semana (1–5)"
        private val dao = database.reglaSemanaDao()

        override suspend fun readLocal(): Map<String, JSONObject> =
            dao.obtenerTodas().associate { r ->
                r.semana.toString() to JSONObject().apply {
                    put("semana", r.semana)
                    put("offsets", r.offsets)
                    put("catchupActivo", r.catchupActivo)
                }
            }

        override suspend fun upsertLocal(key: String, data: JSONObject): Boolean {
            val semana = data.optInt("semana", key.toIntOrNull() ?: 0)
            if (semana !in 1..5) return false
            dao.guardarReemplazando(
                ReglaSemanaEntity(
                    semana = semana,
                    offsets = data.optString("offsets"),
                    catchupActivo = data.optBoolean("catchupActivo", true)
                )
            )
            return true
        }

        override suspend fun deleteLocal(key: String) {
            // Reglas 1..5 siempre existen.
        }

        override fun mergeConflict(
            key: String,
            local: JSONObject,
            cloud: JSONObject,
            localUpdatedAt: Long,
            cloudUpdatedAt: Long,
            isFirstSync: Boolean
        ): JSONObject {
            if (isFirstSync) {
                val sem = local.optInt("semana", 0)
                val defOffsets = ReglaRepeticion.BLOQUES_POR_SEM[sem]?.joinToString(",")
                val localEsDef = defOffsets != null && local.optString("offsets") == defOffsets && local.optBoolean("catchupActivo", true)
                val cloudEsDef = defOffsets != null && cloud.optString("offsets") == defOffsets && cloud.optBoolean("catchupActivo", true)
                if (localEsDef && !cloudEsDef) return cloud
                if (!localEsDef && cloudEsDef) return local
            }
            return if (cloudUpdatedAt >= localUpdatedAt) cloud else local
        }
    }

    private fun adaptadorContactosExtra(): SyncModuleAdapter = object : SyncModuleAdapter {
        override val nombre = "contactos_extra"
        override val etiqueta = "Contactos extra (Filtrar)"
        private val dao = database.contactoExtraDao()

        override suspend fun readLocal(): Map<String, JSONObject> =
            dao.obtenerTodos().associate { c ->
                "${c.clienteId.trim()}|${c.telefono.trim()}" to JSONObject().apply {
                    put("clienteId", c.clienteId.trim())
                    put("telefono", c.telefono.trim())
                    put("nombreOrigen", c.nombreOrigen)
                    put("fechaAgregado", c.fechaAgregado)
                }
            }

        override suspend fun upsertLocal(key: String, data: JSONObject): Boolean {
            val clienteId = data.optString("clienteId").trim()
            val telefono = data.optString("telefono").trim()
            if (clienteId.isBlank() || telefono.isBlank()) return false
            if (!dao.existeTelefono(clienteId, telefono)) {
                dao.insertar(
                    ContactoExtraEntity(
                        clienteId = clienteId,
                        telefono = telefono,
                        nombreOrigen = data.optString("nombreOrigen"),
                        fechaAgregado = data.optLong("fechaAgregado", System.currentTimeMillis())
                    )
                )
            }
            return true
        }

        override suspend fun deleteLocal(key: String) {
            val clienteId = key.substringBefore('|')
            val telefono = key.substringAfter('|', "")
            if (clienteId.isNotBlank() && telefono.isNotBlank()) dao.eliminarPorClave(clienteId, telefono)
        }
    }

    private fun adaptadorControlManual(): SyncModuleAdapter = object : SyncModuleAdapter {
        override val nombre = "control_manual"
        override val etiqueta = "Control (Velocidades, Comisión, Bolsa)"
        private val velDao = database.velocidadDao()
        private val comDao = database.comisionDao()
        private val bolDao = database.bolsaGerenciaDao()

        override suspend fun readLocal(): Map<String, JSONObject> {
            val mapa = LinkedHashMap<String, JSONObject>()
            velDao.obtener()?.let { v ->
                mapa["velocidad"] = JSONObject().apply {
                    put("rk", v.rk); put("plan100", v.plan100); put("total", v.total)
                    put("reque36", v.reque36); put("monto36", v.monto36)
                    put("cuPase", v.cuPase); put("capital", v.capital); put("diasOp", v.diasOp)
                    put("lastUpdate", v.lastUpdate)
                }
            }
            comDao.obtener()?.let { c ->
                mapa["comision"] = JSONObject().apply {
                    put("momento12", c.momento12); put("indirecta12", c.indirecta12)
                    put("momento3", c.momento3); put("indirecta3", c.indirecta3)
                    put("momento46", c.momento46); put("indirecta46", c.indirecta46)
                    put("momento79", c.momento79); put("indirecta79", c.indirecta79)
                    put("meta", c.meta); put("lastUpdate", c.lastUpdate)
                }
            }
            bolDao.obtener()?.let { b ->
                mapa["bolsa"] = JSONObject().apply {
                    put("cobranzaGerencia", b.cobranzaGerencia); put("cumplimientoPlan", b.cumplimientoPlan)
                    put("montoBase", b.montoBase); put("numeroGestores", b.numeroGestores)
                    put("cobranza1a9Gestor", b.cobranza1a9Gestor); put("cobranza1a9Gerencia", b.cobranza1a9Gerencia)
                    put("lastUpdate", b.lastUpdate)
                }
            }
            return mapa
        }

        override suspend fun upsertLocal(key: String, data: JSONObject): Boolean {
            when (key) {
                "velocidad" -> velDao.guardar(
                    VelocidadEntity(
                        id = 1,
                        rk = data.optString("rk"),
                        plan100 = data.optDouble("plan100", 0.0),
                        total = data.optDouble("total", 0.0),
                        reque36 = data.optDouble("reque36", 0.0),
                        monto36 = data.optDouble("monto36", 0.0),
                        cuPase = data.optInt("cuPase", 0),
                        capital = data.optDouble("capital", 0.0),
                        diasOp = data.optInt("diasOp", 6),
                        lastUpdate = data.optLong("lastUpdate", System.currentTimeMillis())
                    )
                )
                "comision" -> comDao.guardar(
                    ComisionEntity(
                        id = 1,
                        momento12 = data.optDouble("momento12", 0.0),
                        indirecta12 = data.optDouble("indirecta12", 0.0),
                        momento3 = data.optDouble("momento3", 0.0),
                        indirecta3 = data.optDouble("indirecta3", 0.0),
                        momento46 = data.optDouble("momento46", 0.0),
                        indirecta46 = data.optDouble("indirecta46", 0.0),
                        momento79 = data.optDouble("momento79", 0.0),
                        indirecta79 = data.optDouble("indirecta79", 0.0),
                        meta = data.optDouble("meta", 0.0),
                        lastUpdate = data.optLong("lastUpdate", System.currentTimeMillis())
                    )
                )
                "bolsa" -> bolDao.guardar(
                    BolsaGerenciaEntity(
                        id = 1,
                        cobranzaGerencia = data.optDouble("cobranzaGerencia", 0.0),
                        cumplimientoPlan = data.optDouble("cumplimientoPlan", 0.0),
                        montoBase = data.optDouble("montoBase", 0.0),
                        numeroGestores = data.optInt("numeroGestores", 0),
                        cobranza1a9Gestor = data.optDouble("cobranza1a9Gestor", 0.0),
                        cobranza1a9Gerencia = data.optDouble("cobranza1a9Gerencia", 0.0),
                        lastUpdate = data.optLong("lastUpdate", System.currentTimeMillis())
                    )
                )
                else -> return false
            }
            return true
        }

        override suspend fun deleteLocal(key: String) {
            // Filas únicas de captura manual no se eliminan.
        }

        override fun mergeConflict(
            key: String,
            local: JSONObject,
            cloud: JSONObject,
            localUpdatedAt: Long,
            cloudUpdatedAt: Long,
            isFirstSync: Boolean
        ): JSONObject {
            return if (cloud.optLong("lastUpdate", 0L) >= local.optLong("lastUpdate", 0L)) cloud else local
        }
    }

    // ──────────────────────── Helpers de archivos, JSON y hashes ────────────────────────

    private suspend fun subirFotoLocalSiExiste(valor: String): String? {
        return try {
            when {
                valor.startsWith("content://") -> {
                    driveHelper.uploadFile(Uri.parse(valor), Constants.FOLDER_IMAGES, "image/jpeg")
                }
                valor.startsWith("file://") -> {
                    val f = File(Uri.parse(valor).path ?: return null)
                    if (f.exists() && f.length() > 0L) driveHelper.uploadLocalFile(f, Constants.FOLDER_IMAGES, "image/jpeg") else null
                }
                valor.startsWith("/") -> {
                    val f = File(valor)
                    if (f.exists() && f.length() > 0L) driveHelper.uploadLocalFile(f, Constants.FOLDER_IMAGES, "image/jpeg") else null
                }
                else -> null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun leerBaseLocal(modulo: String): LocalBase {
        val archivo = File(baseDir, "$modulo.json")
        if (!archivo.exists()) return LocalBase()
        return try {
            val root = JSONObject(archivo.readText(Charsets.UTF_8))
            val entriesObj = root.optJSONObject("entries") ?: JSONObject()
            val mapa = LinkedHashMap<String, BaseEntry>()
            val keys = entriesObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                val e = entriesObj.optJSONObject(k) ?: continue
                mapa[k] = BaseEntry(
                    hash = e.optString("h"),
                    updatedAt = e.optLong("u", 0L),
                    deleted = e.optBoolean("d", false)
                )
            }
            LocalBase(
                cloudFileId = root.optString("cloudFileId").takeIf { it.isNotBlank() },
                cloudModifiedMillis = root.optLong("cloudModifiedMillis", 0L),
                cloudMd5 = root.optString("cloudMd5").takeIf { it.isNotBlank() },
                entries = mapa
            )
        } catch (_: Exception) {
            LocalBase()
        }
    }

    private fun guardarBaseLocal(modulo: String, base: LocalBase) {
        val root = JSONObject().apply {
            if (!base.cloudFileId.isNullOrBlank()) put("cloudFileId", base.cloudFileId)
            put("cloudModifiedMillis", base.cloudModifiedMillis)
            if (!base.cloudMd5.isNullOrBlank()) put("cloudMd5", base.cloudMd5)
            val entriesObj = JSONObject()
            for ((k, e) in base.entries) {
                entriesObj.put(k, JSONObject().apply {
                    put("h", e.hash)
                    put("u", e.updatedAt)
                    put("d", e.deleted)
                })
            }
            put("entries", entriesObj)
        }
        val destino = File(baseDir, "$modulo.json")
        val tmp = File(baseDir, "$modulo.json.tmp")
        tmp.writeText(root.toString(), Charsets.UTF_8)
        if (!tmp.renameTo(destino)) {
            destino.writeText(root.toString(), Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun parsearNube(jsonText: String): MutableMap<String, CloudRecord> {
        val mapa = LinkedHashMap<String, CloudRecord>()
        val root = JSONObject(jsonText)
        val records = root.optJSONObject("records") ?: return mapa
        val keys = records.keys()
        while (keys.hasNext()) {
            val k = keys.next()
            val o = records.optJSONObject(k) ?: continue
            val deleted = o.optBoolean("deleted", false)
            val data = if (!deleted && !o.isNull("data")) o.optJSONObject("data") else null
            val hash = o.optString("hash").ifBlank { if (data != null) sha256(canonicalJson(data)) else "" }
            mapa[k] = CloudRecord(
                hash = hash,
                updatedAt = o.optLong("updatedAt", 0L),
                deleted = deleted,
                deviceId = o.optString("deviceId"),
                data = data
            )
        }
        return mapa
    }

    private fun serializarNube(modulo: String, updatedAt: Long, records: Map<String, CloudRecord>): String {
        val root = JSONObject().apply {
            put("schema", 1)
            put("module", modulo)
            put("updatedAt", updatedAt)
            val recObj = JSONObject()
            for ((k, r) in records.entries.sortedBy { it.key }) {
                recObj.put(k, JSONObject().apply {
                    put("hash", r.hash)
                    put("updatedAt", r.updatedAt)
                    put("deleted", r.deleted)
                    put("deviceId", r.deviceId)
                    if (!r.deleted && r.data != null) put("data", r.data)
                })
            }
            put("records", recObj)
        }
        return root.toString()
    }

    private fun canonicalJson(value: Any?): String = when (value) {
        null, JSONObject.NULL -> "null"
        is JSONObject -> {
            val keys = mutableListOf<String>()
            val it = value.keys()
            while (it.hasNext()) keys.add(it.next())
            keys.sort()
            keys.joinToString(prefix = "{", postfix = "}", separator = ",") { k ->
                JSONObject.quote(k) + ":" + canonicalJson(value.opt(k))
            }
        }
        is JSONArray -> {
            (0 until value.length()).joinToString(prefix = "[", postfix = "]", separator = ",") { i ->
                canonicalJson(value.opt(i))
            }
        }
        is String -> JSONObject.quote(value)
        is Number, is Boolean -> value.toString()
        else -> JSONObject.quote(value.toString())
    }

    private fun sha256(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(digest.size * 2)
        for (b in digest) sb.append(String.format(Locale.ROOT, "%02x", b))
        return sb.toString()
    }

    private fun esErrorSinRed(e: Throwable): Boolean {
        val m = e.message.orEmpty()
        return listOf("Unable to resolve host", "No address associated", "timeout", "timed out", "Failed to connect", "Network is unreachable", "UnknownHost")
            .any { m.contains(it, ignoreCase = true) }
    }
}
