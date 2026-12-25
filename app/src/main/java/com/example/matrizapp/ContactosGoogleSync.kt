package com.example.matrizapp

import android.Manifest
import android.content.ContentProviderOperation
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.ContactsContract
import android.provider.ContactsContract.CommonDataKinds.GroupMembership
import android.provider.ContactsContract.CommonDataKinds.Note
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.ContactsContract.CommonDataKinds.StructuredName
import android.provider.ContactsContract.Data
import android.provider.ContactsContract.Groups
import android.provider.ContactsContract.RawContacts
import androidx.core.content.ContextCompat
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
    val omitidosPersonal: Int,
    val sinTelefono: Int,
    val errores: Int,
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
        if (omitidosPersonal > 0) append(" · Personal protegido: ").append(omitidosPersonal)
        if (sinTelefono > 0) append(" · Sin teléfono: ").append(sinTelefono)
        if (errores > 0) append(" · Errores: ").append(errores)
    }
}

data class EstadoSyncContactos(
    val enCurso: Boolean = false,
    val origen: String = "",
    val procesados: Int = 0,
    val total: Int = 0,
    val ultimoResumen: String? = null,
    val ultimaFechaMs: Long = 0L,
    val ultimoError: String? = null
)

/**
 * Sincronizador directo a Contactos de Google vía Android ContactsContract.
 *
 * Nomenclatura aplicada (por prioridad para evitar duplicados cuando un número se repite):
 * - TT (1)     -> Tt1/NOMBRE
 * - TT (2)     -> Tt2/NOMBRE
 * - Casa       -> Casa/NOMBRE
 * - Ref 1..4   -> Ref1/NOMBRE .. Ref4/NOMBRE
 *
 * Cada contacto creado se vincula directamente a la cuenta de Google (`com.google`) y a la
 * etiqueta/grupo "Matriz", con una marca en Notas (`MATRIZ_SYNC:<id>:<slot>`) que permite
 * actualizarlo en el futuro sin tocar nunca contactos personales del teléfono.
 */
object ContactosGoogleSync {
    const val NOMBRE_GRUPO_MATRIZ = "Matriz"
    private const val PREFIJO_TAG = "MATRIZ_SYNC:"
    private val PREFIJOS_MATRIZ = listOf("Tt1/", "Tt2/", "Casa/", "Ref1/", "Ref2/", "Ref3/", "Ref4/")

    private val syncMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var autoDebounceJob: Job? = null
    @Volatile private var manualJob: Job? = null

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
                origen = "Automático (hoy)"
            )
        } finally {
            syncMutex.unlock()
        }
    }

    /**
     * Ejecución manual (botón "Sincronizar hoy ahora" o "Sincronizar toda la Matriz ahora").
     * Cancela cualquier debounce automático pendiente y espera al Mutex global para garantizar
     * que nunca se pisen automático y manual.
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
        manualJob = scope.launch {
            syncMutex.withLock {
                ejecutarInterno(
                    context = appCtx,
                    soloHoy = soloHoy,
                    crearNuevos = crearNuevos,
                    actualizarExistentes = actualizarExistentes,
                    origen = origen
                )
            }
        }
    }

    fun cancelarManual() {
        manualJob?.cancel()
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
        var tagKey: String? = null
    )

    private data class IndiceContactos(
        val matrizPorTag: MutableMap<String, ContactoExistente>,
        val matrizPorTel: MutableMap<String, ContactoExistente>,
        val telefonosPersonales: MutableSet<String>
    )

    private suspend fun ejecutarInterno(
        context: Context,
        soloHoy: Boolean,
        crearNuevos: Boolean,
        actualizarExistentes: Boolean,
        origen: String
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

        _estado.value = _estado.value.copy(enCurso = true, origen = origen, procesados = 0, total = 0, ultimoError = null)
        var creados = 0
        var actualizados = 0
        var sinCambios = 0
        var yaExistianOmitidos = 0
        var omitidosPersonal = 0
        var sinTelefono = 0
        var errores = 0
        var clientesRevisados = 0
        var cancelado = false

        try {
            val container = (context.applicationContext as MainApplication).container
            val todosMatriz = container.database.matrizDao().getAllMatriz().first()
            val extrasPorId = container.database.registroContactosDao().obtenerTodos().associateBy { it.id }

            val hoyInicio = inicioDelDia()
            val hoyFin = hoyInicio + 24L * 60 * 60 * 1000L
            val objetivos = if (soloHoy) {
                todosMatriz.filter { val f = it.fecha; f != null && f >= hoyInicio && f < hoyFin }
            } else {
                todosMatriz
            }

            clientesRevisados = objetivos.size
            _estado.value = _estado.value.copy(total = objetivos.size, procesados = 0)

            val resolver = context.contentResolver
            val grupoMatrizId = obtenerOCrearGrupoMatriz(resolver, cuenta)
            val indice = construirIndiceContactos(resolver, cuenta)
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

                        val existente = indice.matrizPorTag[cand.tagKey] ?: indice.matrizPorTel[cand.clave10]
                        if (existente != null) {
                            if (!actualizarExistentes) {
                                yaExistianOmitidos++
                            } else if (existente.displayName == cand.nombreMostrar && existente.phone10 == cand.clave10 && existente.note == cand.nota) {
                                sinCambios++
                            } else {
                                val ok = actualizarContacto(resolver, existente, cand)
                                if (ok) {
                                    if (existente.phone10 != cand.clave10) {
                                        indice.matrizPorTel.remove(existente.phone10)
                                        indice.matrizPorTel[cand.clave10] = existente
                                    }
                                    existente.displayName = cand.nombreMostrar
                                    existente.phoneRaw = cand.telLimpio
                                    existente.phone10 = cand.clave10
                                    existente.note = cand.nota
                                    existente.tagKey = cand.tagKey
                                    indice.matrizPorTag[cand.tagKey] = existente
                                    actualizados++
                                } else {
                                    errores++
                                }
                            }
                        } else {
                            if (!crearNuevos) continue
                            if (cand.clave10 in indice.telefonosPersonales) {
                                omitidosPersonal++
                                continue
                            }
                            val nuevoRawId = crearContacto(resolver, cuenta, grupoMatrizId, cand)
                            if (nuevoRawId != null) {
                                val creadoObj = ContactoExistente(
                                    rawContactId = nuevoRawId,
                                    displayName = cand.nombreMostrar,
                                    phoneRaw = cand.telLimpio,
                                    phone10 = cand.clave10,
                                    note = cand.nota,
                                    tagKey = cand.tagKey
                                )
                                indice.matrizPorTag[cand.tagKey] = creadoObj
                                indice.matrizPorTel[cand.clave10] = creadoObj
                                creados++
                            } else {
                                errores++
                            }
                        }
                    }
                }
                if (cancelado) break
                val hecho = idx + 1
                if (hecho == objetivos.size || hecho % 5 == 0) {
                    _estado.value = _estado.value.copy(procesados = hecho)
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
                omitidosPersonal = omitidosPersonal,
                sinTelefono = sinTelefono,
                errores = errores,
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
                ultimoResumen = texto,
                ultimaFechaMs = ahora,
                ultimoError = null
            )
            resultado
        } catch (e: CancellationException) {
            val texto = "$origen (cancelado) · Creados: $creados · Actualizados: $actualizados"
            val ahora = System.currentTimeMillis()
            ContactosGooglePrefs.guardarResultado(context, texto, ahora)
            _estado.value = _estado.value.copy(enCurso = false, ultimoResumen = texto, ultimaFechaMs = ahora)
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

    /** Devuelve Pair(telefonoLimpio, clave10Digitos) o null si no es un teléfono válido (mín. 7 dígitos). */
    internal fun normalizarTelefonoContacto(raw: String?): Pair<String, String>? {
        val d = raw.orEmpty().filter { it.isDigit() }
        if (d.length < 7) return null
        val clave10 = when {
            d.length == 12 && d.startsWith("52") -> d.substring(2)
            d.length == 13 && d.startsWith("521") -> d.substring(3)
            d.length >= 10 -> d.takeLast(10)
            else -> d
        }
        return clave10 to clave10
    }

    private fun esNombreMatriz(nombre: String): Boolean =
        PREFIJOS_MATRIZ.any { nombre.startsWith(it, ignoreCase = true) }

    private fun extraerTagDeNota(nota: String): String? {
        val idx = nota.indexOf(PREFIJO_TAG)
        if (idx == -1) return null
        val resto = nota.substring(idx + PREFIJO_TAG.length)
        return resto.substringBefore(" |").substringBefore("\n").trim().takeIf { it.contains(':') }
    }

    private fun obtenerOCrearGrupoMatriz(resolver: ContentResolver, cuenta: CuentaGoogleContactos): Long? {
        try {
            resolver.query(
                Groups.CONTENT_URI,
                arrayOf(Groups._ID),
                "${Groups.ACCOUNT_NAME} = ? AND ${Groups.ACCOUNT_TYPE} = ? AND ${Groups.TITLE} = ? AND ${Groups.DELETED} = 0",
                arrayOf(cuenta.email, cuenta.accountType, NOMBRE_GRUPO_MATRIZ),
                null
            )?.use { c ->
                if (c.moveToFirst()) return c.getLong(0)
            }
            val valores = ContentValues().apply {
                put(Groups.ACCOUNT_NAME, cuenta.email)
                put(Groups.ACCOUNT_TYPE, cuenta.accountType)
                put(Groups.TITLE, NOMBRE_GRUPO_MATRIZ)
                put(Groups.GROUP_VISIBLE, 1)
                put(Groups.SHOULD_SYNC, 1)
            }
            val uri = resolver.insert(Groups.CONTENT_URI, valores) ?: return null
            return ContentUris.parseId(uri)
        } catch (_: Exception) {
            return null
        }
    }

    /**
     * Lee en memoria todos los contactos vigentes una sola vez por corrida (rápido incluso con
     * miles de contactos): separa los administrados por Matriz (por tag o prefijo en la cuenta
     * de Google) de los contactos personales para nunca sobrescribir ni duplicar estos últimos.
     */
    private fun construirIndiceContactos(resolver: ContentResolver, cuenta: CuentaGoogleContactos): IndiceContactos {
        val rawsEnCuentaGoogle = HashSet<Long>()
        val rawsActivos = HashSet<Long>()
        resolver.query(
            RawContacts.CONTENT_URI,
            arrayOf(RawContacts._ID, RawContacts.ACCOUNT_NAME, RawContacts.ACCOUNT_TYPE),
            "${RawContacts.DELETED} = 0",
            null,
            null
        )?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0)
                val accName = c.getString(1)
                val accType = c.getString(2)
                rawsActivos.add(id)
                if (accType == cuenta.accountType && accName.equals(cuenta.email, ignoreCase = true)) {
                    rawsEnCuentaGoogle.add(id)
                }
            }
        }

        val porRawId = HashMap<Long, ContactoExistente>()
        val selection = "${Data.MIMETYPE} IN (?, ?, ?)"
        val args = arrayOf(StructuredName.CONTENT_ITEM_TYPE, Phone.CONTENT_ITEM_TYPE, Note.CONTENT_ITEM_TYPE)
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
                if (rawId !in rawsActivos) continue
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
                }
            }
        }

        val matrizPorTag = mutableMapOf<String, ContactoExistente>()
        val matrizPorTel = mutableMapOf<String, ContactoExistente>()
        val telefonosPersonales = mutableSetOf<String>()

        porRawId.values.forEach { entry ->
            val esDeMatriz = entry.rawContactId in rawsEnCuentaGoogle &&
                (entry.tagKey != null || esNombreMatriz(entry.displayName))
            if (esDeMatriz) {
                entry.tagKey?.let { matrizPorTag[it] = entry }
                if (entry.phone10.isNotEmpty()) matrizPorTel[entry.phone10] = entry
            } else {
                telefonosPersonales.addAll(entry.allPhones10)
            }
        }

        return IndiceContactos(matrizPorTag, matrizPorTel, telefonosPersonales)
    }

    private fun crearContacto(
        resolver: ContentResolver,
        cuenta: CuentaGoogleContactos,
        grupoMatrizId: Long?,
        cand: CandidatoContacto
    ): Long? {
        return try {
            val ops = ArrayList<ContentProviderOperation>(5)
            ops.add(
                ContentProviderOperation.newInsert(RawContacts.CONTENT_URI)
                    .withValue(RawContacts.ACCOUNT_NAME, cuenta.email)
                    .withValue(RawContacts.ACCOUNT_TYPE, cuenta.accountType)
                    .build()
            )
            ops.add(
                ContentProviderOperation.newInsert(Data.CONTENT_URI)
                    .withValueBackReference(Data.RAW_CONTACT_ID, 0)
                    .withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                    .withValue(StructuredName.DISPLAY_NAME, cand.nombreMostrar)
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
            if (grupoMatrizId != null) {
                ops.add(
                    ContentProviderOperation.newInsert(Data.CONTENT_URI)
                        .withValueBackReference(Data.RAW_CONTACT_ID, 0)
                        .withValue(Data.MIMETYPE, GroupMembership.CONTENT_ITEM_TYPE)
                        .withValue(GroupMembership.GROUP_ROW_ID, grupoMatrizId)
                        .build()
                )
            }
            val results = resolver.applyBatch(ContactsContract.AUTHORITY, ops)
            results.firstOrNull()?.uri?.let { ContentUris.parseId(it) }
        } catch (_: Exception) {
            null
        }
    }

    private fun actualizarContacto(
        resolver: ContentResolver,
        existente: ContactoExistente,
        cand: CandidatoContacto
    ): Boolean {
        return try {
            val ops = ArrayList<ContentProviderOperation>(3)
            if (existente.nameDataId != null) {
                ops.add(
                    ContentProviderOperation.newUpdate(Data.CONTENT_URI)
                        .withSelection("${Data._ID} = ?", arrayOf(existente.nameDataId.toString()))
                        .withValue(StructuredName.DISPLAY_NAME, cand.nombreMostrar)
                        .withValue(StructuredName.GIVEN_NAME, cand.nombreMostrar)
                        .withValue(StructuredName.FAMILY_NAME, "")
                        .withValue(StructuredName.MIDDLE_NAME, "")
                        .build()
                )
            } else {
                ops.add(
                    ContentProviderOperation.newInsert(Data.CONTENT_URI)
                        .withValue(Data.RAW_CONTACT_ID, existente.rawContactId)
                        .withValue(Data.MIMETYPE, StructuredName.CONTENT_ITEM_TYPE)
                        .withValue(StructuredName.DISPLAY_NAME, cand.nombreMostrar)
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
            resolver.applyBatch(ContactsContract.AUTHORITY, ops)
            true
        } catch (_: Exception) {
            false
        }
    }
}
