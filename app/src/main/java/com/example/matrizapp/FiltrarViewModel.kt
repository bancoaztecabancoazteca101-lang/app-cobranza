package com.example.matrizapp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.concurrent.TimeUnit

/** Un registro de Matriz encontrado cerca (<= 10 m) del titular que se está Filtrando, con sus
 * datos completos de contacto (no solo nombre/distancia) para poder llamar/mandar SMS desde
 * la vista rápida. `yaAgregado` indica si Diego ya confirmó sumar los Ref1/Ref2 de este cercano
 * como contacto extra del titular (ver ContactoExtraEntity) -- si es true, ya entran al ciclo
 * automático de Bloques y no hace falta mostrar el botón de agregar de nuevo. */
data class CercanoDetalle(
    val nombre: String,
    val numTT: String,
    val ref1: String,
    val ref2: String,
    val ref3: String? = null,
    val ref4: String? = null,
    val ubicacion: String?,
    val distanciaM: Int,
    val yaAgregado: Boolean = false,
    val estado: String = ""
)

/** Una solicitud (solicitud_table) cuya ubicación (GPS) cae a <= 10 m del registro de Matriz de la
 * tarjeta -- se usa para identificar en Filtrar que ese cliente "viene de solicitud". */
data class SolicitudCoincide(
    val id: String,
    val nombre: String,
    val distanciaM: Int
)

/** El titular con Status = "Filtrar", solo con lo que de verdad se ocupa de él (nombre, foto,
 * dirección) más la lista de registros encontrados cerca con sus datos completos. Guarda también
 * el MatrizEntity original completo (para el diálogo de "Actualizar Gestión", que sí necesita
 * observaciones/estado tal como están en Matriz). */
data class FiltrarItem(
    val id: String,
    val nombre: String,
    val estado: String,
    val imagen: String?,
    val ubicacion: String?,
    val cercanos: List<CercanoDetalle>,
    val original: MatrizEntity,
    val solicitudes: List<SolicitudCoincide> = emptyList()
)

/**
 * "Filtrar" ya no depende de la hoja de Google Sheet "Filtrar" ni del script de Apps Script que
 * la alimentaba: se calcula directo de los datos de Matriz ya sincronizados en el teléfono
 * (matriz_table), así que aparece al instante sin esperar a que el script corra y funciona
 * incluso sin conexión.
 *
 * Reglas (confirmadas con el usuario, actualizadas 15/09/2026):
 * - Detección automática por coordenadas: fuera de una zona "unidad" (ver más abajo), si un
 *   registro tiene entre 1 y MAX_VECINOS_AUTOMATICO vecinos a 10 metros o menos (grupo de hasta
 *   5 registros contando al titular), aparece automático, sin necesitar marcarlo a mano. La
 *   relación es mutua: CADA miembro del grupo sale con su propia tarjeta (no solo el de id
 *   menor), listando a los demás como cercanos -- así, si Jesús tiene cerca a María, también
 *   sale la tarjeta de María con Jesús como cercano (antes solo salía una de las dos).
 * - Si un registro tiene más de MAX_VECINOS_AUTOMATICO vecinos a 10 metros o menos, se trata como
 *   "vecindario" (edificio con muchos domicilios pegados) y NO aparece automático -- solo si se
 *   marca su Status como "Filtrar" a mano, igual que antes.
 * - Dentro de una zona "unidad" conocida (ver ZONAS_UNIDAD más abajo), nunca aparece automático
 *   sin importar cuántos vecinos tenga -- siempre requiere Status="Filtrar" manual.
 * - La idea de Filtrar es traer los datos de contacto completos (Num TT, Ref1, Ref2, dirección)
 *   de los registros de Matriz encontrados a 10 metros o menos del titular, ordenados del más
 *   cercano al más lejano, máximo 7 -- del titular mismo solo se necesita nombre/foto/dirección.
 * - Solo considera registros del día de hoy (misma fecha que usa por defecto Filtro Fecha) --
 *   ni como titular ni como vecino entra un registro de otro día, para no comparar contra
 *   historial viejo que ya no es relevante hoy.
 */
private const val RADIO_CERCANOS_METROS = 10.0
private const val MAX_VECINOS_AUTOMATICO = 4

/** Zonas conocidas como "unidad habitacional" (varios domicilios pegados) donde, aunque el
 * algoritmo detecte exactamente 1 vecino a <= 10m, no se debe tratar como par aislado automático
 * -- la coordenada del titular puede caer cerca de un vecino real sin que ambos formen parte del
 * mismo edificio/unidad. Radio fijo de 50m por zona (ajustado de 100m a 50m el 13/09/2026,
 * porque a 100m tapaba pares reales como Cira Balderas Alarcón / Marisela Salvador González). */
private data class ZonaUnidad(val nombre: String, val lat: Double, val lng: Double, val radioMetros: Double = 50.0)

private val ZONAS_UNIDAD = listOf(
    ZonaUnidad("Av. Canal Nacional 110", 19.347889, -99.119333),
    ZonaUnidad("San Francisco Culhuacán", 19.344294, -99.119858),
    ZonaUnidad("Av. H. Escuela Naval Militar 180", 19.342833, -99.120278),
    ZonaUnidad("La Viga 1416", 19.372255, -99.121199),
    ZonaUnidad("Porto Alegre 305", 19.373484, -99.127671)
)

private fun estaEnZonaUnidad(coord: Pair<Double, Double>?): Boolean {
    if (coord == null) return false
    return ZONAS_UNIDAD.any { zona -> distanciaKm(coord, zona.lat to zona.lng) * 1000.0 <= zona.radioMetros }
}

class FiltrarViewModel(
    private val matrizDao: MatrizDao,
    private val workManager: WorkManager,
    val driveHelper: DriveHelper,
    private val repository: SheetsRepository,
    private val contactoExtraDao: ContactoExtraDao,
    private val solicitudDao: SolicitudDao,
    private val appContext: android.content.Context
) : ViewModel() {

    private fun inicioDeHoy(): Long = java.time.LocalDate.now()
        .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun finDeHoy(): Long = java.time.LocalDate.now().plusDays(1)
        .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() - 1

    val items: StateFlow<List<FiltrarItem>> = combine(
        matrizDao.getAllMatriz(), contactoExtraDao.observarTodos(), solicitudDao.getAllSolicitud()
    ) { todos, extras, solicitudes ->
        val agregados = extras.map { it.clienteId to it.nombreOrigen }.toSet()
        calcularFiltrar(todos.filter { val f = it.fecha; f != null && f in inicioDeHoy()..finDeHoy() }, agregados, solicitudes)
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private fun calcularFiltrar(
        todos: List<MatrizEntity>,
        agregados: Set<Pair<String, String>>,
        solicitudes: List<SolicitudEntity>
    ): List<FiltrarItem> {
        // Parsear coordenadas una sola vez por registro.
        val coords = todos.associate { it.id to parseLatLngOrden(it.ubicacion) }

        // Construir relaciones de cercanía en una pasada por cada par no ordenado. La distancia
        // se calcula una sola vez y se añade a ambos titulares; se conserva el radio exacto de
        // 10 m y luego se ordena cada lista por distancia como antes.
        val cercanosPorId = todos.associate { it.id to mutableListOf<Pair<MatrizEntity, Double>>() }
        for (i in todos.indices) {
            val primero = todos[i]
            val coordPrimero = coords[primero.id] ?: continue
            for (j in i + 1 until todos.size) {
                val segundo = todos[j]
                val coordSegundo = coords[segundo.id] ?: continue
                val metros = distanciaKm(coordPrimero, coordSegundo) * 1000.0
                if (metros <= RADIO_CERCANOS_METROS) {
                    cercanosPorId.getValue(primero.id).add(segundo to metros)
                    cercanosPorId.getValue(segundo.id).add(primero to metros)
                }
            }
        }
        cercanosPorId.values.forEach { vecinos -> vecinos.sortBy { it.second } }

        fun cercanosDe(item: MatrizEntity, limite: Int): List<Pair<MatrizEntity, Double>> =
            cercanosPorId[item.id].orEmpty().take(limite)

        // Las solicitudes también se parsean una sola vez y las coincidencias se calculan una
        // sola vez por registro de Matriz; se conserva el mismo umbral, orden y redondeo.
        val solicitudesConCoord = solicitudes.mapNotNull { sol ->
            parseLatLngOrden(sol.ubicacionRaw)?.let { sol to it }
        }
        val solicitudesPorId = todos.associate { item ->
            val miCoord = coords[item.id]
            item.id to if (miCoord == null) emptyList() else solicitudesConCoord
                .map { (sol, coordSolicitud) -> sol to distanciaKm(miCoord, coordSolicitud) * 1000.0 }
                .filter { (_, metros) -> metros <= RADIO_CERCANOS_METROS }
                .sortedBy { (_, metros) -> metros }
                .map { (sol, metros) -> SolicitudCoincide(sol.id, sol.nombre, metros.toInt()) }
        }

        val candidatos = todos.filter { item ->
            val manual = tieneEstado(item.estado, "Filtrar")
            if (manual) return@filter true
            // Una coincidencia específica con Solicitud sigue teniendo prioridad y no depende
            // de zona unidad ni del número de vecinos.
            if (solicitudesPorId[item.id].orEmpty().isNotEmpty()) return@filter true
            val vecinos = cercanosDe(item, MAX_VECINOS_AUTOMATICO + 1)
            vecinos.isNotEmpty() && vecinos.size <= MAX_VECINOS_AUTOMATICO &&
                !estaEnZonaUnidad(coords[item.id])
        }
        if (candidatos.isEmpty()) return emptyList()

        return candidatos.map { item ->
            val cercanos = cercanosDe(item, 7).map { (otro, metros) ->
                CercanoDetalle(
                    nombre = otro.nombre, numTT = otro.numTT, ref1 = otro.ref1, ref2 = otro.ref2,
                    ref3 = otro.ref3, ref4 = otro.ref4,
                    ubicacion = otro.ubicacion, distanciaM = metros.toInt(),
                    yaAgregado = (item.id to otro.nombre) in agregados,
                    estado = otro.estado
                )
            }
            FiltrarItem(
                id = item.id, nombre = item.nombre, estado = item.estado,
                imagen = item.imagenUrl, ubicacion = item.ubicacion, cercanos = cercanos,
                original = item, solicitudes = solicitudesPorId[item.id].orEmpty()
            )
        }.sortedByDescending { it.solicitudes.isNotEmpty() } // conserva orden estable en cada grupo
    }

    /** Confirma sumar los Ref1/Ref2 de un cercano (encontrado por Filtrar) como contacto extra
     * del cliente titular -- desde ese momento entran a la misma ronda de SMS de referencia del
     * flujo automático de Bloques, mencionando siempre el nombre del titular. */
    fun agregarContactoExtra(clienteId: String, cercano: CercanoDetalle) {
        viewModelScope.launch {
            listOfNotNull(cercano.ref1.takeIf { it.isNotBlank() }, cercano.ref2.takeIf { it.isNotBlank() }).forEach { tel ->
                if (!contactoExtraDao.existeTelefono(clienteId, tel)) {
                    contactoExtraDao.insertar(
                        ContactoExtraEntity(
                            clienteId = clienteId,
                            telefono = tel,
                            nombreOrigen = cercano.nombre
                        )
                    )
                }
            }
        }
    }

    /** Modo automático: agrega los Ref1/Ref2 de todos los cercanos detectados en Filtrar.
     * El DAO verifica cada teléfono antes de insertarlo, así que no se duplican contactos. */
    fun agregarContactosAutomaticamente(items: List<FiltrarItem>) {
        viewModelScope.launch {
            items.forEach { item ->
                item.cercanos.forEach { cercano ->
                    listOfNotNull(
                        cercano.ref1.takeIf { it.isNotBlank() },
                        cercano.ref2.takeIf { it.isNotBlank() }
                    ).forEach { tel ->
                        if (!contactoExtraDao.existeTelefono(item.id, tel)) {
                            contactoExtraDao.insertar(
                                ContactoExtraEntity(
                                    clienteId = item.id,
                                    telefono = tel,
                                    nombreOrigen = cercano.nombre
                                )
                            )
                        }
                    }
                }
            }
        }
    }

    /** Guarda el cambio directo sobre el registro de Matriz (misma fila que ya existe ahí,
     * no hay una tabla "Filtrar" aparte) y dispara el push normal hacia el Sheet de Matriz. */
    fun guardarGestion(id: String, nuevoEstado: String, obs: String) {
        viewModelScope.launch {
            matrizDao.updateGestionLocal(id, nuevoEstado, obs)
            triggerSync()
        }
    }

    /** Igual que MatrizViewModel.cambiarIdYGuardar: guarda el registro completo de Matriz desde
     * el formulario completo (MatrizFullFormDialog) abierto desde Filtrar. */
    fun guardarRegistroCompleto(
        idAnterior: String, idNuevo: String, nombre: String, semana: String, requisito: String, numTT: String,
        ref1: String, ref2: String, observaciones: String?, estado: String, ubicacion: String?,
        fecha: Long?, hora: String?, ruta: String?, folioP: String?,
        descuentoPago: String? = null, descuentoAhorro: String? = null,
        ref3: String? = null, ref4: String? = null, diaPago: String? = null, domicilioLaboral: String? = null,
        diasAtraso: String? = null, diasApertura: String? = null,
        onResult: (exito: Boolean, error: String?) -> Unit
    ) {
        viewModelScope.launch {
            val idFinal = idNuevo.trim().ifBlank { idAnterior }
            if (idFinal != idAnterior) {
                try {
                    repository.renameRowId(Constants.SHEET_MATRIZ, idAnterior, idFinal, Constants.MatrizCols.COL_ID)
                    matrizDao.renameId(idAnterior, idFinal)
                } catch (e: Exception) {
                    onResult(false, "No se pudo cambiar el ID en el Sheet (revisa tu conexión): ${e.message}")
                    return@launch
                }
            }
            matrizDao.updateRegistroCompleto(
                idFinal, nombre.trim().uppercase(), semana, requisito, numTT, ref1, ref2,
                observaciones, estado, ubicacion, fecha, hora, ruta, folioP,
                descuentoPago?.takeIf { it.isNotBlank() }, descuentoAhorro?.takeIf { it.isNotBlank() },
                ref3?.takeIf { it.isNotBlank() }, ref4?.takeIf { it.isNotBlank() },
                diaPago?.takeIf { it.isNotBlank() }, domicilioLaboral?.takeIf { it.isNotBlank() },
                diasAtraso?.takeIf { it.isNotBlank() }, diasApertura?.takeIf { it.isNotBlank() }
            )
            triggerSync()
            ContactosGoogleSync.dispararAutomaticoSiAplica(appContext)
            onResult(true, null)
        }
    }

    private fun triggerSync() {
        val syncRequest = OneTimeWorkRequestBuilder<SyncWorker>()
            .setInitialDelay(3, TimeUnit.SECONDS)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        workManager.enqueueUniqueWork("sync_app_data", ExistingWorkPolicy.REPLACE, syncRequest)
    }
}
