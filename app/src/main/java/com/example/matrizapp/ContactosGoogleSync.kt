package com.example.matrizapp

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Groups
import android.provider.ContactsContract.RawContacts
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.android.gms.auth.api.signin.GoogleSignIn
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Preferencias locales (por dispositivo) de sincronización directa con Contactos de Google.
 * Apagadas por defecto para que el usuario elija en qué teléfono activar cada modo.
 *
 * Regla anti-choque: cuando [modoGeneralMatriz] está encendido, el modo automático del día se
 * pausa por completo para que nunca se pisen el automático y el manual. Además, todas las
 * corridas pasan por un mismo Mutex global en [ContactosGoogleSync].
 */
object ContactosGooglePrefs {
    private const val PREFS = "contactos_google_prefs"
    private const val KEY_AUTO_NUEVOS_HOY = "auto_nuevos_hoy"
    private const val KEY_AUTO_ACTUALIZAR_HOY = "auto_actualizar_hoy"
    private const val KEY_MODO_GENERAL_MATRIZ = "modo_general_matriz"
    private const val KEY_GENERAL_ACTUALIZAR = "general_actualizar_existentes"
    private const val KEY_ULTIMO_RESUMEN = "ultimo_resumen"
    private const val KEY_ULTIMA_FECHA = "ultima_fecha_ms"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun autoNuevosHoy(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_NUEVOS_HOY, false)
    fun setAutoNuevosHoy(context: Context, valor: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_NUEVOS_HOY, valor).apply()
    }

    fun autoActualizarHoy(context: Context): Boolean = prefs(context).getBoolean(KEY_AUTO_ACTUALIZAR_HOY, false)
    fun setAutoActualizarHoy(context: Context, valor: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_ACTUALIZAR_HOY, valor).apply()
    }

    fun modoGeneralMatriz(context: Context): Boolean = prefs(context).getBoolean(KEY_MODO_GENERAL_MATRIZ, false)
    fun setModoGeneralMatriz(context: Context, valor: Boolean) {
        prefs(context).edit().putBoolean(KEY_MODO_GENERAL_MATRIZ, valor).apply()
    }

    fun generalActualizarExistentes(context: Context): Boolean = prefs(context).getBoolean(KEY_GENERAL_ACTUALIZAR, true)
    fun setGeneralActualizarExistentes(context: Context, valor: Boolean) {
        prefs(context).edit().putBoolean(KEY_GENERAL_ACTUALIZAR, valor).apply()
    }

    fun ultimoResumen(context: Context): String? = prefs(context).getString(KEY_ULTIMO_RESUMEN, null)
    fun ultimaFechaMs(context: Context): Long = prefs(context).getLong(KEY_ULTIMA_FECHA, 0L)

    fun guardarResultado(context: Context, resumen: String, fechaMs: Long = System.currentTimeMillis()) {
        prefs(context).edit()
            .putString(KEY_ULTIMO_RESUMEN, resumen)
            .putLong(KEY_ULTIMA_FECHA, fechaMs)
            .apply()
    }
}

data class CuentaGoogleContactos(val email: String, val accountType: String = ACCOUNT_TYPE_GOOGLE) {
    companion object {
        const val ACCOUNT_TYPE_GOOGLE = "com.google"
    }
}

data class ResultadoSyncContactos(
    val origen: String,
    val cuentaEmail: String,
    val clientesRevisados: Int,
    val creados: Int,
    val actualizados: Int,
    val sinCambios: Int,
    val yaExistianOmitidos: Int,
    val sinTelefono: Int,
    val errores: Int,
    val primerError: String? = null,
    val cancelado: Boolean = false
) {
    fun textoResumen(): String = buildString {
        append(origen)
        if (cancelado) append(" (cancelado)")
        append(" · ").append(clientesRevisados).append(" cliente(s)")
        append("\nCreados: ").append(creados)
        append(" · Actualizados: ").append(actualizados)
        append(" · Al día: ").append(sinCambios)
        if (yaExistianOmitidos > 0) append(" · Existentes omitidos: ").append(yaExistianOmitidos)
        if (sinTelefono > 0) append(" · Sin teléfono: ").append(sinTelefono)
        if (errores > 0) {
            append(" · Errores: ").append(errores)
            if (!primerError.isNullOrBlank()) append("\nDetalle: ").append(primerError)
        }
    }
}

data class EstadoSyncContactos(
    val enCurso: Boolean = false,
    val origen: String = "",
    val procesados: Int = 0,
    val total: Int = 0,
    val creados: Int = 0,
    val actualizados: Int = 0,
    val sinCambios: Int = 0,
    val errores: Int = 0,
    val ultimoResumen: String? = null,
    val ultimaFechaMs: Long = 0L,
    val ultimoError: String? = null
)

/**
 * Sincronizador directo a la cuenta general de Contactos de Google vía Android ContactsContract
 * (sin etiquetas personalizadas; agrega al grupo del sistema "My Contacts" si existe).
 *
 * Nomenclatura aplicada (por prioridad para evitar duplicados cuando un número se repite):
 * - TT (1)     -> Tt1/NOMBRE
 * - TT (2)     -> Tt2/NOMBRE
 * - Casa       -> Casa/NOMBRE
 * - Ref 1..4   -> Ref1/NOMBRE .. Ref4/NOMBRE
 *
 * Solo inspecciona contactos de la cuenta de Google destino (ignora cuentas de WhatsApp,
 * WhatsApp Business, Telegram, etc. para que nunca bloqueen la creación o actualización).
 * Si un teléfono ya existe en la cuenta de Google y `actualizarExistentes = true`, lo actualiza
 * tal cual está en los registros de la app.
 */
object ContactosGoogleSync {
    private const val PREFIJO_TAG = "MATRIZ_SYNC:"
    internal const val WORK_MANUAL_NAME = "contactos_google_sync_manual"
    internal const val NOTIF_CHANNEL_ID = "contactos_google_sync"
    internal const val NOTIF_ID = 7320

    private val syncMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var autoDebounceJob: Job? = null

    private val _estado = MutableStateFlow(EstadoSyncContactos())
    val estado: StateFlow<EstadoSyncContactos> = _estado

    fun inicializarEstado(context: Context) {
        if (_estado.value.ultimoResumen == null && !_estado.value.enCurso) {
            _estado.value = _estado.value.copy(
                ultimoResumen = ContactosGooglePrefs.ultimoResumen(context),
                ultimaFechaMs = ContactosGooglePrefs.ultimaFechaMs(context)
            )
        }
    }

    fun tienePermisos(context: Context): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CONTACTS) == PackageManager.PERMISSION_GRANTED

    /**
     * Detecta la cuenta de Google destino: primero la sesión iniciada en la app (GoogleSignIn),
     * y como respaldo la primera cuenta `com.google` registrada en Contactos del teléfono.
     */
    fun detectarCuentaGoogle(context: Context): CuentaGoogleContactos? {
        val emailSesion = GoogleSignIn.getLastSignedInAccount(context)?.email?.trim()?.takeIf { it.isNotEmpty() }
        if (emailSesion != null) return CuentaGoogleContactos(emailSesion)
        if (!tienePermisos(context)) return null
        return try {
            context.contentResolver.query(
                Groups.CONTENT_URI,
                arrayOf(Groups.ACCOUNT_NAME, Groups.ACCOUNT_TYPE),
                "${Groups.ACCOUNT_TYPE} = ? AND ${Groups.ACCOUNT_NAME} IS NOT NULL AND ${Groups.ACCOUNT_NAME} != ''",
                arrayOf(CuentaGoogleContactos.ACCOUNT_TYPE_GOOGLE),
                null
            )?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val email = cursor.getString(0)?.trim()
                    if (!email.isNullOrEmpty()) CuentaGoogleContactos(email) else null
                } else null
            }
        } catch (_: Exception) { null }
    }

    /**
     * Disparo automático tras guardar/editar en Matriz o recibir datos nuevos.
     * - Si el interruptor general (Toda la Matriz) está encendido -> no hace nada (no pisa manual).
     * - Si ambas opciones automáticas están apagadas -> no hace nada.
     * - Agrupa varios guardados seguidos con una pausa corta (800 ms) para dar tiempo a que
     *   también se guarde RegistroContactosEntity (TT2, Casa y nombres de referencias).
     */
    fun dispararAutomaticoSiAplica(context: Context) {
        val appCtx = context.applicationContext
        if (ContactosGooglePrefs.modoGeneralMatriz(appCtx)) return
        val crearNuevos = ContactosGooglePrefs.autoNuevosHoy(appCtx)
        val actualizarExistentes = ContactosGooglePrefs.autoActualizarHoy(appCtx)
        if (!crearNuevos && !actualizarExistentes) return
        if (!tienePermisos(appCtx)) return
        if (syncMutex.isLocked) return // ya hay una corrida activa (manual o automática): no se pisan

        autoDebounceJob?.cancel()
        autoDebounceJob = scope.launch {
            delay(800L)
            sincronizarAutomaticoHoy(appCtx)
        }
    }

    /** Ejecuta la pasada automática del día (también usada tras refreshAll / SyncAutoWorker). */
    suspend fun sincronizarAutomaticoHoy(context: Context): ResultadoSyncContactos? {
        val appCtx = context.applicationContext
        if (ContactosGooglePrefs.modoGeneralMatriz(appCtx)) return null
        val crearNuevos = ContactosGooglePrefs.autoNuevosHoy(appCtx)
        val actualizarExistentes = ContactosGooglePrefs.autoActualizarHoy(appCtx)
        if (!crearNuevos && !actualizarExistentes) return null
        if (!tienePermisos(appCtx)) return null
        // tryLock: si hay una sincronización manual o automática corriendo, el automático cede
        // el paso inmediatamente en lugar de apilarse o pisarse con el manual.
        if (!syncMutex.tryLock()) return null
        return try {
            ejecutarInterno(
                context = appCtx,
                soloHoy = true,
                crearNuevos = crearNuevos,
                actualizarExistentes = actualizarExistentes,
                origen = "Automático (hoy)",
                onProgreso = null
            )
        } finally {
            syncMutex.unlock()
        }
    }

    /**
     * Ejecución manual vía WorkManager en primer plano (con notificación de progreso), así
     * Android no mata el proceso al apagar la pantalla o cambiar de app aunque sean miles de
     * clientes. Cancela cualquier debounce automático pendiente.
     */
    fun ejecutarManual(
        context: Context,
        soloHoy: Boolean,
        crearNuevos: Boolean,
        actualizarExistentes: Boolean,
        origen: String
    ) {
        val appCtx = context.applicationContext
        autoDebounceJob?.cancel()
        if (_estado.value.enCurso) return
        _estado.value = _estado.value.copy(
            enCurso = true,
            origen = origen,
            procesados = 0,
            total = 0,
            creados = 0,
            actualizados = 0,
            sinCambios = 0,
            errores = 0,
            ultimoError = null
        )
        val req = OneTimeWorkRequestBuilder<ContactosGoogleSyncWorker>()
            .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
            .setInputData(
                workDataOf(
                    ContactosGoogleSyncWorker.KEY_SOLO_HOY to soloHoy,
                    ContactosGoogleSyncWorker.KEY_CREAR_NUEVOS to crearNuevos,
                    ContactosGoogleSyncWorker.KEY_ACTUALIZAR_EXISTENTES to actualizarExistentes,
                    ContactosGoogleSyncWorker.KEY_ORIGEN to origen
                )
            )
            .build()
        WorkManager.getInstance(appCtx).enqueueUniqueWork(WORK_MANUAL_NAME, ExistingWorkPolicy.KEEP, req)
    }

    fun cancelarManual(context: Context) {
        WorkManager.getInstance(context.applicationContext).cancelUniqueWork(WORK_MANUAL_NAME)
    }

    internal suspend fun ejecutarDesdeWorker(
        context: Context,
        soloHoy: Boolean,
        crearNuevos: Boolean,
        actualizarExistentes: Boolean,
        origen: String,
        onProgreso: (suspend (procesados: Int, total: Int, creados: Int, actualizados: Int) -> Unit)?
    ): ResultadoSyncContactos? {
        autoDebounceJob?.cancel()
        return syncMutex.withLock {
            ejecutarInterno(
                context = context.applicationContext,
                soloHoy = soloHoy,
                crearNuevos = crearNuevos,
                actualizarExistentes = actualizarExistentes,
                origen = origen,
                onProgreso = onProgreso
            )
        }
    }

    internal data class CandidatoContacto(
        val matrizId: String,
        val slot: String,
        val prefijo: String,
        val nombreMostrar: String,
        val telLimpio: String,
        val clave10: String,
        val phoneType: Int,
        val nota: String
    ) {
        val tagKey: String get() = "$matrizId:$slot"
    }

    private data class ContactoExistente(
        val rawContactId: Long,
        var nameDataId: Long? = null,
        var displayName: String = "",
        var phoneDataId: Long? = null,
        var phoneRaw: String = "",
        var phone10: String = "",
        val allPhones10: MutableSet<String> = mutableSetOf(),
        var noteDataId: Long? = null,
        var note: String = "",
        var tagKey: String? = null,
        var enMyContacts: Boolean = false
    )

    private data class IndiceContactosGoogle(
        val porTag: MutableMap<String, ContactoExistente>,
        val porTel: MutableMap<String, ContactoExistente>
    )

    private suspend fun ejecutarInterno(
        context: Context,
        soloHoy: Boolean,
        crearNuevos: Boolean,
        actualizarExistentes: Boolean,
        origen: String,
        onProgreso: (suspend (procesados: Int, total: Int, creados: Int, actualizados: Int) -> Unit)?
    ): ResultadoSyncContactos? = withContext(Dispatchers.IO) {
        if (!tienePermisos(context)) {
            _estado.value = _estado.value.copy(enCurso = false, ultimoError = "Falta permiso de Contactos.")
            return@withContext null
        }
        val cuenta = detectarCuentaGoogle(context)
        if (cuenta == null) {
            _estado.value = _estado.value.copy(enCurso = false, ultimoError = "No se encontró una cuenta de Google activa en el teléfono.")
            return@withContext null
        }

        _estado.value = _estado.value.copy(
            enCurso = true, origen = origen, procesados = 0, total = 0,
            creados = 0, actualizados = 0, sinCambios = 0, errores = 0, ultimoError = null
        )
        var creados = 0
        var actualizados = 0
        var sinCambios = 0
        var yaExistianOmitidos = 0
        var sinTelefono = 0
        var errores = 0
        var primerError: String? = null
        var cancelado = false

        try {
            val container = (context.applicationContext as MainApplication).container
            val todosMatriz = container.database.matrizDao().getAllMatriz().first()
            val extrasPorId = container.database.registroContactosDao().obtenerTodos().associateBy { it.id }

            val hoyInicio = inicioDelDia()
            val hoyFin = hoyInicio + 24L * 60 * 60 * 1000L
            // Más recientes primero: si dos registros comparten número, siempre gana el más actual.
            val objetivos = (if (soloHoy) {
                todosMatriz.filter { val f = it.fecha; f != null && f >= hoyInicio && f < hoyFin }
            } else {
                todosMatriz
            }).sortedByDescending { it.fecha ?: 0L }

            val clientesRevisados = objetivos.size
            _estado.value = _estado.value.copy(total = objetivos.size, procesados = 0)
            onProgreso?.invoke(0, objetivos.size, 0, 0)

            val resolver = context.contentResolver
            val myContactsGroupId = buscarGrupoMyContacts(resolver, cuenta)
            val indice = construirIndiceContactosGoogle(resolver, cuenta, myContactsGroupId)
            val clavesProcesadasEnLote = mutableSetOf<String>()

            for ((idx, item) in objetivos.withIndex()) {
                if (!currentCoroutineContext().isActive) {
                    cancelado = true
                    break
                }
                val extra = extrasPorId[item.id]
                val candidatos = construirCandidatos(item, extra)
                if (candidatos.isEmpty()) {
                    sinTelefono++
                } else {
                    for (cand in candidatos) {
                        if (!currentCoroutineContext().isActive) {
                            cancelado = true
                            break
                        }
                        if (!clavesProcesadasEnLote.add(cand.clave10)) continue

                        val existente = indice.porTag[cand.tagKey] ?: indice.porTel[cand.clave10]
                        if (existente != null) {
                            if (!actualizarExistentes) {
                                yaExistianOmitidos++
                            } else if (existente.displayName == cand.nombreMostrar &&
                                existente.phone10 == cand.clave10 &&
                                existente.note == cand.nota &&
                                (myContactsGroupId == null || existente.enMyContacts)
                            ) {
                                sinCambios++
                            } else {
                                val err = actualizarContacto(resolver, existente, cand, myContactsGroupId)
                                if (err == null) {
                                    if (existente.phone10 != cand.clave10) {
                                        indice.porTel.remove(existente.phone10)
                                        indice.porTel[cand.clave10] = existente
                                    }
                                    existente.displayName = cand.nombreMostrar
                                    existente.phoneRaw = cand.telLimpio
                                    existente.phone10 = cand.clave10
                                    existente.note = cand.nota
                                    existente.tagKey = cand.tagKey
                                    if (myContactsGroupId != null) existente.enMyContacts = true
                                    indice.porTag[cand.tagKey] = existente
                                    actualizados++
                                } else {
                                    errores++
                                    if (primerError == null) primerError = err
                                }
                            }
                        } else {
                            if (!crearNuevos) continue
                            val (nuevoRawId, err) = crearContacto(resolver, cuenta, myContactsGroupId, cand)
                            if (nuevoRawId != null) {
                                val creadoObj = ContactoExistente(
                                    rawContactId = nuevoRawId,
                                    displayName = cand.nombreMostrar,
                                    phoneRaw = cand.telLimpio,
                                    phone10 = cand.clave10,
                                    note = cand.nota,
                                    tagKey = cand.tagKey,
                                    enMyContacts = myContactsGroupId != null
                                )
                                indice.porTag[cand.tagKey] = creadoObj
                                indice.porTel[cand.clave10] = creadoObj
                                creados++
                            } else {
                                errores++
                                if (primerError == null) primerError = err
                            }
                        }
                    }
                }
                if (cancelado) break
                val hecho = idx + 1
                if (hecho == objetivos.size || hecho % 5 == 0) {
                    _estado.value = _estado.value.copy(
                        procesados = hecho,
                        creados = creados,
                        actualizados = actualizados,
                        sinCambios = sinCambios,
                        errores = errores
                    )
                }
                if (hecho == objetivos.size || hecho % 25 == 0) {
                    onProgreso?.invoke(hecho, objetivos.size, creados, actualizados)
                }
            }

            val resultado = ResultadoSyncContactos(
                origen = origen,
                cuentaEmail = cuenta.email,
                clientesRevisados = clientesRevisados,
                creados = creados,
                actualizados = actualizados,
                sinCambios = sinCambios,
                yaExistianOmitidos = yaExistianOmitidos,
                sinTelefono = sinTelefono,
                errores = errores,
                primerError = primerError,
                cancelado = cancelado
            )
            val texto = resultado.textoResumen()
            val ahora = System.currentTimeMillis()
            ContactosGooglePrefs.guardarResultado(context, texto, ahora)
            _estado.value = EstadoSyncContactos(
                enCurso = false,
                origen = "",
                procesados = clientesRevisados,
                total = clientesRevisados,
                creados = creados,
                actualizados = actualizados,
                sinCambios = sinCambios,
                errores = errores,
                ultimoResumen = texto,
                ultimaFechaMs = ahora,
                ultimoError = null
            )
            resultado
        } catch (e: CancellationException) {
            val texto = "$origen (cancelado) · Creados: $creados · Actualizados: $actualizados · Al día: $sinCambios"
            val ahora = System.currentTimeMillis()
            ContactosGooglePrefs.guardarResultado(context, texto, ahora)
            _estado.value = _estado.value.copy(
                enCurso = false,
                creados = creados,
                actualizados = actualizados,
                sinCambios = sinCambios,
                errores = errores,
                ultimoResumen = texto,
                ultimaFechaMs = ahora
            )
            throw e
        } catch (e: Exception) {
            _estado.value = _estado.value.copy(
                enCurso = false,
                ultimoError = "Error al sincronizar contactos: ${e.message ?: "desconocido"}"
            )
            null
        }
    }

    /**
     * Construye los contactos del cliente en orden de prioridad:
     * Tt1 -> Tt2 -> Casa -> Ref1 -> Ref2 -> Ref3 -> Ref4.
     * Si un número se repite dentro del mismo cliente (ej. TT1 y Ref1 iguales), se conserva solo
     * la etiqueta de mayor prioridad para no crear contactos duplicados con el mismo teléfono.
     */
    internal fun construirCandidatos(item: MatrizEntity, extra: RegistroContactosEntity?): List<CandidatoContacto> {
        val nombreCliente = item.nombre.trim().uppercase()
        if (nombreCliente.isBlank()) return emptyList()

        data class Entrada(val slot: String, val prefijo: String, val raw: String?, val phoneType: Int, val refNombre: String = "", val refRelacion: String = "")
        val entradas = listOf(
            Entrada("TT1", "Tt1", item.numTT, Phone.TYPE_MOBILE),
            Entrada("TT2", "Tt2", extra?.numTT2, Phone.TYPE_MOBILE),
            Entrada("CASA", "Casa", extra?.numCasa, Phone.TYPE_HOME),
            Entrada("REF1", "Ref1", item.ref1, Phone.TYPE_MOBILE, extra?.ref1Nombre.orEmpty(), extra?.ref1Relacion.orEmpty()),
            Entrada("REF2", "Ref2", item.ref2, Phone.TYPE_MOBILE, extra?.ref2Nombre.orEmpty(), extra?.ref2Relacion.orEmpty()),
            Entrada("REF3", "Ref3", item.ref3, Phone.TYPE_MOBILE, extra?.ref3Nombre.orEmpty(), extra?.ref3Relacion.orEmpty()),
            Entrada("REF4", "Ref4", item.ref4, Phone.TYPE_MOBILE, extra?.ref4Nombre.orEmpty(), extra?.ref4Relacion.orEmpty())
        )

        val vistosCliente = mutableSetOf<String>()
        val salida = mutableListOf<CandidatoContacto>()
        for (e in entradas) {
            val normalizado = normalizarTelefonoContacto(e.raw) ?: continue
            if (!vistosCliente.add(normalizado.second)) continue
            val nota = buildString {
                append(PREFIJO_TAG).append(item.id).append(':').append(e.slot)
                val infoRef = listOf(e.refNombre.trim(), e.refRelacion.trim().takeIf { it.isNotEmpty() }?.let { "($it)" })
                    .filter { !it.isNullOrBlank() }.joinToString(" ")
                if (infoRef.isNotBlank()) append(" | ").append(infoRef)
                val cu = item.folioP?.trim().orEmpty()
                if (cu.isNotBlank()) append(" | CU: ").append(cu)
            }
            salida.add(
                CandidatoContacto(
                    matrizId = item.id,
                    slot = e.slot,
                    prefijo = e.prefijo,
                    nombreMostrar = "${e.prefijo}/$nombreCliente",
                    telLimpio = normalizado.first,
                    clave10 = normalizado.second,
                    phoneType = e.phoneType,
                    nota = nota
                )
            )
        }
        return salida
    }

    /**
     * Prueba inmediata y diagnóstico línea por línea para UN solo cliente (por ID).
     * Sincroniza sus 7 slots (Tt1, Tt2, Casa, Ref1..Ref4) en la cuenta general de Google y
     * devuelve exactamente qué había guardado en este teléfono y qué ocurrió con cada número.
     */
    suspend fun probarCliente(context: Context, clienteId: String): String = withContext(Dispatchers.IO) {
        val appCtx = context.applicationContext
        if (!tienePermisos(appCtx)) return@withContext "Falta permiso de Contactos."
        val cuenta = detectarCuentaGoogle(appCtx) ?: return@withContext "No se encontró cuenta de Google activa."
        syncMutex.withLock {
            val container = (appCtx as MainApplication).container
            val item = container.database.matrizDao().getById(clienteId.trim())
                ?: return@withContext "No existe ningún cliente con ID '$clienteId'."
            val extra = container.database.registroContactosDao().obtener(item.id)
            val resolver = appCtx.contentResolver
            val myContactsGroupId = buscarGrupoMyContacts(resolver, cuenta)
            val indice = construirIndiceContactosGoogle(resolver, cuenta, myContactsGroupId)

            val sb = StringBuilder()
            sb.appendLine("Cliente: ${item.nombre.trim().uppercase()} (ID: ${item.id})")
            sb.appendLine("Cuenta Google: ${cuenta.email}")
            sb.appendLine("Registro local TT2/Casa: ${if (extra != null) "SÍ existe" else "NO existe en este teléfono"}")
            sb.appendLine()

            val nombreCliente = item.nombre.trim().uppercase()
            data class SlotPrueba(val slot: String, val prefijo: String, val raw: String?, val phoneType: Int, val refNom: String = "", val refRel: String = "")
            val slots = listOf(
                SlotPrueba("TT1", "Tt1", item.numTT, Phone.TYPE_MOBILE),
                SlotPrueba("TT2", "Tt2", extra?.numTT2, Phone.TYPE_MOBILE),
                SlotPrueba("CASA", "Casa", extra?.numCasa, Phone.TYPE_HOME),
                SlotPrueba("REF1", "Ref1", item.ref1, Phone.TYPE_MOBILE, extra?.ref1Nombre.orEmpty(), extra?.ref1Relacion.orEmpty()),
                SlotPrueba("REF2", "Ref2", item.ref2, Phone.TYPE_MOBILE, extra?.ref2Nombre.orEmpty(), extra?.ref2Relacion.orEmpty()),
                SlotPrueba("REF3", "Ref3", item.ref3, Phone.TYPE_MOBILE, extra?.ref3Nombre.orEmpty(), extra?.ref3Relacion.orEmpty()),
                SlotPrueba("REF4", "Ref4", item.ref4, Phone.TYPE_MOBILE, extra?.ref4Nombre.orEmpty(), extra?.ref4Relacion.orEmpty())
            )

            val vistos = mutableSetOf<String>()
            for (s in slots) {
                val rawLimpio = s.raw?.trim().orEmpty()
                if (rawLimpio.isBlank()) {
                    sb.appendLine("• ${s.prefijo}: vacío")
                    continue
                }
                val norm = normalizarTelefonoContacto(rawLimpio)
                if (norm == null) {
                    sb.appendLine("• ${s.prefijo} ($rawLimpio): inválido (< 7 dígitos)")
                    continue
                }
                if (!vistos.add(norm.second)) {
                    sb.appendLine("• ${s.prefijo} (${norm.first}): omitido (número repetido en este mismo cliente)")
                    continue
                }
                val nota = buildString {
                    append(PREFIJO_TAG).append(item.id).append(':').append(s.slot)
                    val infoRef = listOf(s.refNom.trim(), s.refRel.trim().takeIf { it.isNotEmpty() }?.let { "($it)" })
                        .filter { !it.isNullOrBlank() }.joinToString(" ")
                    if (infoRef.isNotBlank()) append(" | ").append(infoRef)
                    val cu = item.folioP?.trim().orEmpty()
                    if (cu.isNotBlank()) append(" | CU: ").append(cu)
                }
                val cand = CandidatoContacto(
                    matrizId = item.id, slot = s.slot, prefijo = s.prefijo,
                    nombreMostrar = "${s.prefijo}/$nombreCliente",
                    telLimpio = norm.first, clave10 = norm.second, phoneType = s.phoneType, nota = nota
                )
                val existente = indice.porTag[cand.tagKey] ?: indice.porTel[cand.clave10]
                if (existente != null) {
                    val err = actualizarContacto(resolver, existente, cand, myContactsGroupId)
                    if (err == null) sb.appendLine("• ${cand.nombreMostrar} (${cand.telLimpio}): ACTUALIZADO (antes: '${existente.displayName.ifBlank { "sin nombre" }}')")
                    else sb.appendLine("• ${cand.nombreMostrar} (${cand.telLimpio}): ERROR al actualizar -> $err")
                } else {
                    val (rawId, err) = crearContacto(resolver, cuenta, myContactsGroupId, cand)
                    if (rawId != null) sb.appendLine("• ${cand.nombreMostrar} (${cand.telLimpio}): CREADO")
                    else sb.appendLine("• ${cand.nombreMostrar} (${cand.telLimpio}): ERROR al crear -> $err")
                }
            }
            sb.toString().trim()
        }
    }

    /**
     * Extrae un teléfono válido del texto (soporta guiones, espacios, +52/521 o varios números
     * separados por barra/coma/salto tomando el primero válido de 7+ dígitos).
     */
    internal fun normalizarTelefonoContacto(raw: String?): Pair<String, String>? {
        val texto = raw.orEmpty().trim()
        if (texto.isBlank()) return null
        val candidatos = Regex("[+0-9][0-9\\s().-]{6,}").findAll(texto).map { it.value.filter { c -> c.isDigit() } }.toList()
        val d = candidatos.firstOrNull { it.length >= 7 } ?: texto.filter { it.isDigit() }
        if (d.length < 7) return null
        val clave10 = when {
            d.length == 12 && d.startsWith("52") -> d.substring(2)
            d.length == 13 && d.startsWith("521") -> d.substring(3)
            d.length >= 10 -> d.takeLast(10)
            else -> d
        }
        return clave10 to clave10
    }

    private fun extraerTagDeNota(nota: String): String? {
        val idx = nota.indexOf(PREFIJO_TAG)
        if (idx == -1) return null
        val resto = nota.substring(idx + PREFIJO_TAG.length)
        return resto.substringBefore(" |").substringBefore("\n").trim().takeIf { it.contains(':') }
    }

    /**
     * Busca el grupo del sistema "My Contacts" (`SYSTEM_ID = 'Contacts'`) de la cuenta de Google.
     * Agregar nuevos contactos a este grupo garantiza que aparezcan en la lista general de
     * Contactos de Google (sin etiquetas personalizadas) y no caigan en "Otros contactos".
     */
    private fun buscarGrupoMyContacts(resolver: ContentResolver, cuenta: CuentaGoogleContactos): Long? {
        return try {
            resolver.query(
                Groups.CONTENT_URI,
                arrayOf(Groups._ID),
                "${Groups.ACCOUNT_NAME} = ? AND ${Groups.ACCOUNT_TYPE} = ? AND ${Groups.SYSTEM_ID} = ? AND ${Groups.DELETED} = 0",
                arrayOf(cuenta.email, cuenta.accountType, "Contacts"),
                null
            )?.use { c ->
                if (c.moveToFirst()) c.getLong(0) else null
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Indexa únicamente los contactos vigentes de la cuenta de Google destino (ignorando
     * cuentas de WhatsApp, WhatsApp Business, Telegram, SIM, etc.). Así ningún contacto de
     * WhatsApp bloquea la creación en Google, y cualquier contacto previo en la cuenta de Google
     * con ese teléfono se encuentra y actualiza tal cual está en la app.
     */
    private fun construirIndiceContactosGoogle(
        resolver: ContentResolver,
        cuenta: CuentaGoogleContactos,
        myContactsGroupId: Long?
    ): IndiceContactosGoogle {
        val rawsEnCuentaGoogle = HashSet<Long>()
        resolver.query(
            RawContacts.CONTENT_URI,
            arrayOf(RawContacts._ID, RawContacts.ACCOUNT_NAME, RawContacts.ACCOUNT_TYPE),
            "${RawContacts.DELETED} = 0 AND ${RawContacts.ACCOUNT_TYPE} = ?",
            arrayOf(cuenta.accountType),
            null
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val accName = c.getString(1)
                if (accName.equals(cuenta.email, ignoreCase = true)) {
                    rawsEnCuentaGoogle.add(id)
                }
            }
        }

        val porRawId = HashMap<Long, ContactoExistente>()
        val selection = "${Data.MIMETYPE} IN (?, ?, ?, ?)"
        val args = arrayOf(
            StructuredName.CONTENT_ITEM_TYPE,
            Phone.CONTENT_ITEM_TYPE,
            Note.CONTENT_ITEM_TYPE,
            GroupMembership.CONTENT_ITEM_TYPE
        )
        resolver.query(
            Data.CONTENT_URI,
            arrayOf(Data._ID, Data.RAW_CONTACT_ID, Data.MIMETYPE, Data.DATA1),
            selection,
            args,
            null
        )?.use { c ->
            while (c.moveToNext()) {
                val dataId = c.getLong(0)
                val rawId = c.getLong(1)
                if (rawId !in rawsEnCuentaGoogle) continue
                val mime = c.getString(2) ?: continue
                val data1 = c.getString(3) ?: ""
                val entry = porRawId.getOrPut(rawId) { ContactoExistente(rawId) }
                when (mime) {
                    StructuredName.CONTENT_ITEM_TYPE -> {
                        if (entry.nameDataId == null) {
                            entry.nameDataId = dataId
                            entry.displayName = data1.trim()
                        }
                    }
                    Phone.CONTENT_ITEM_TYPE -> {
                        val norm = normalizarTelefonoContacto(data1)
                        if (norm != null) {
                            entry.allPhones10.add(norm.second)
                            if (entry.phoneDataId == null) {
                                entry.phoneDataId = dataId
                                entry.phoneRaw = data1.trim()
                                entry.phone10 = norm.second
                            }
                        }
                    }
                    Note.CONTENT_ITEM_TYPE -> {
                        if (entry.noteDataId == null) {
                            entry.noteDataId = dataId
                            entry.note = data1.trim()
                            entry.tagKey = extraerTagDeNota(entry.note)
                        }
                    }
                    GroupMembership.CONTENT_ITEM_TYPE -> {
                        if (myContactsGroupId != null && data1.toLongOrNull() == myContactsGroupId) {
                            entry.enMyContacts = true
                        }
                    }
                }
            }
        }

        val porTag = mutableMapOf<String, ContactoExistente>()
        val porTel = mutableMapOf<String, ContactoExistente>()

        porRawId.values.forEach { entry ->
            entry.tagKey?.let { porTag[it] = entry }
            if (entry.phone10.isNotEmpty()) {
                // Si hay dos contactos con el mismo teléfono, preferir el que ya tiene tag de Matriz.
                val previo = porTel[entry.phone10]
                if (previo == null || (previo.tagKey == null && entry.tagKey != null)) {
                    porTel[entry.phone10] = entry
                }
            }
        }

        return IndiceContactosGoogle(porTag, porTel)
    }

    private fun crearContacto(
        resolver: ContentResolver,
        cuenta: CuentaGoogleContactos,
        myContactsGroupId: Long?,
        cand: CandidatoContacto
    ): Pair<Long?, String?> {
        return try {
            val ops = ArrayList<ContentProviderOperation>(5)
            ops.add(
                ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                    .withValue(RawContacts.ACCOUNT_NAME, cuenta.email)
                    .withValue(RawContacts.ACCOUNT_TYPE, cuenta.accountType)
                    .build()
            )
            // Solo GIVEN_NAME (sin pasar DISPLAY_NAME a la vez): Android ContactsProvider y
            // Google Contacts Sync generan DISPLAY_NAME automáticamente desde GIVEN_NAME y nunca
            // queda el contacto en "Sin nombre".
            ops.add(
                ContentProviderOperation.newInsert(Data.CONTENT_URI)
                    .withValueBackReference(Data.RAW_CONTACT_ID, 0)
                    .withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(StructuredName.GIVEN_NAME, cand.nombreMostrar)
                    .build()
            )
            ops.add(
                ContentProviderOperation.newInsert(Data.CONTENT_URI)
                    .withValueBackReference(Data.RAW_CONTACT_ID, 0)
                    .withValue(Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                    .withValue(Phone.NUMBER, cand.telLimpio)
                    .withValue(Phone.TYPE, cand.phoneType)
                    .build()
            )
            ops.add(
                ContentProviderOperation.newInsert(Data.CONTENT_URI)
                    .withValueBackReference(Data.RAW_CONTACT_ID, 0)
                    .withValue(Data.MIMETYPE, Note.CONTENT_ITEM_TYPE)
                    .withValue(Note.NOTE, cand.nota)
                    .build()
            )
            if (myContactsGroupId != null) {
                ops.add(
                    ContentProviderOperation.newInsert(Data.CONTENT_URI)
                        .withValueBackReference(Data.RAW_CONTACT_ID, 0)
                        .withValue(Data.MIMETYPE, GroupMembership.CONTENT_ITEM_TYPE)
                        .withValue(GroupMembership.GROUP_ROW_ID, myContactsGroupId)
                        .build()
                )
            }
            val results = resolver.applyBatch(ContactsContract.AUTHORITY, ops)
            val id = results.firstOrNull()?.uri?.let { ContentUris.parseId(it) }
            id to if (id == null) "Sin ID al insertar contacto" else null
        } catch (e: Exception) {
            null to (e.message ?: e.javaClass.simpleName)
        }
    }

    private fun actualizarContacto(
        resolver: ContentResolver,
        existente: ContactoExistente,
        cand: CandidatoContacto,
        myContactsGroupId: Long?
    ): String? {
        return try {
            val ops = ArrayList<ContentProviderOperation>(4)
            if (existente.nameDataId != null) {
                ops.add(
                    ContentProviderOperation.newUpdate(Data.CONTENT_URI)
                        .withSelection("${Data._ID} = ?", arrayOf(existente.nameDataId.toString()))
                        .withValue(StructuredName.GIVEN_NAME, cand.nombreMostrar)
                        .withValue(StructuredName.FAMILY_NAME, null)
                        .withValue(StructuredName.MIDDLE_NAME, null)
                        .withValue(StructuredName.PREFIX, null)
                        .withValue(StructuredName.SUFFIX, null)
                        .build()
                )
            } else {
                ops.add(
                    ContentProviderOperation.newInsert(Data.CONTENT_URI)
                        .withValue(Data.RAW_CONTACT_ID, existente.rawContactId)
                        .withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                        .withValue(StructuredName.GIVEN_NAME, cand.nombreMostrar)
                        .build()
                )
            }
            if (existente.phoneDataId != null) {
                ops.add(
                    ContentProviderOperation.newUpdate(Data.CONTENT_URI)
                        .withSelection("${Data._ID} = ?", arrayOf(existente.phoneDataId.toString()))
                        .withValue(Phone.NUMBER, cand.telLimpio)
                        .withValue(Phone.TYPE, cand.phoneType)
                        .build()
                )
            } else {
                ops.add(
                    ContentProviderOperation.newInsert(Data.CONTENT_URI)
                        .withValue(Data.RAW_CONTACT_ID, existente.rawContactId)
                        .withValue(Data.MIMETYPE, Phone.CONTENT_ITEM_TYPE)
                        .withValue(Phone.NUMBER, cand.telLimpio)
                        .withValue(Phone.TYPE, cand.phoneType)
                        .build()
                )
            }
            if (existente.noteDataId != null) {
                ops.add(
                    ContentProviderOperation.newUpdate(Data.CONTENT_URI)
                        .withSelection("${Data._ID} = ?", arrayOf(existente.noteDataId.toString()))
                        .withValue(Note.NOTE, cand.nota)
                        .build()
                )
            } else {
                ops.add(
                    ContentProviderOperation.newInsert(Data.CONTENT_URI)
                        .withValue(Data.RAW_CONTACT_ID, existente.rawContactId)
                        .withValue(Data.MIMETYPE, Note.CONTENT_ITEM_TYPE)
                        .withValue(Note.NOTE, cand.nota)
                        .build()
                )
            }
            if (myContactsGroupId != null && !existente.enMyContacts) {
                ops.add(
                    ContentProviderOperation.newInsert(Data.CONTENT_URI)
                        .withValue(Data.RAW_CONTACT_ID, existente.rawContactId)
                        .withValue(Data.MIMETYPE, GroupMembership.CONTENT_ITEM_TYPE)
                        .withValue(GroupMembership.GROUP_ROW_ID, myContactsGroupId)
                        .build()
                )
            }
            resolver.applyBatch(ContactsContract.AUTHORITY, ops)
            null
        } catch (e: Exception) {
            e.message ?: e.javaClass.simpleName
        }
    }
}

/**
 * Worker en primer plano para ejecutar la sincronización manual (Hoy o Toda la Matriz)
 * mostrando progreso en la barra de notificaciones, de modo que Android no corte el proceso
 * al apagar la pantalla o cambiar de app durante lotes grandes (ej. 2,600+ clientes).
 */
class ContactosGoogleSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun getForegroundInfo(): ForegroundInfo =
        construirForegroundInfo("Preparando sincronización de contactos…", 0, 0)

    override suspend fun doWork(): Result {
        val soloHoy = inputData.getBoolean(KEY_SOLO_HOY, true)
        val crearNuevos = inputData.getBoolean(KEY_CREAR_NUEVOS, true)
        val actualizarExistentes = inputData.getBoolean(KEY_ACTUALIZAR_EXISTENTES, true)
        val origen = inputData.getString(KEY_ORIGEN) ?: if (soloHoy) "Manual (hoy)" else "Manual (Toda Matriz)"

        try {
            setForeground(construirForegroundInfo("$origen: iniciando…", 0, 0))
        } catch (_: Exception) {
            // Si el sistema no deja promover a primer plano en ese momento, continúa igual.
        }

        ContactosGoogleSync.ejecutarDesdeWorker(
            context = applicationContext,
            soloHoy = soloHoy,
            crearNuevos = crearNuevos,
            actualizarExistentes = actualizarExistentes,
            origen = origen,
            onProgreso = { procesados, total, creados, actualizados ->
                try {
                    val texto = "$procesados / $total clientes · +$creados creados · $actualizados act."
                    setForeground(construirForegroundInfo(texto, procesados, total))
                } catch (_: Exception) { }
            }
        )
        return Result.success()
    }

    private fun construirForegroundInfo(texto: String, procesados: Int, total: Int): ForegroundInfo {
        val ctx = applicationContext
        val canal = ContactosGoogleSync.NOTIF_CHANNEL_ID
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(canal) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(canal, "Sincronización de Contactos", NotificationManager.IMPORTANCE_LOW)
                )
            }
        }
        val builder = NotificationCompat.Builder(ctx, canal)
            .setSmallIcon(android.R.drawable.stat_notify_sync)
            .setContentTitle("Contactos Google")
            .setContentText(texto)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
        if (total > 0) builder.setProgress(total, procesados, false)
        else builder.setProgress(0, 0, true)

        val notif = builder.build()
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
            ForegroundInfo(ContactosGoogleSync.NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        else ForegroundInfo(ContactosGoogleSync.NOTIF_ID, notif)
    }

    companion object {
        const val KEY_SOLO_HOY = "solo_hoy"
        const val KEY_CREAR_NUEVOS = "crear_nuevos"
        const val KEY_ACTUALIZAR_EXISTENTES = "actualizar_existentes"
        const val KEY_ORIGEN = "origen"
    }
}
