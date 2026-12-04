package com.example.matrizapp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch

/** Antes leía de FiltroFechaEntity, una tabla aparte sincronizada desde una hoja de Sheets
 * ("Filtro Fecha") que a su vez se alimentaba de Matriz vía Apps Script -- un intermediario
 * lento y a veces desincronizado. Ahora lee directo de MatrizEntity (mismo dato que Matriz,
 * sin script ni hoja aparte de por medio), filtrado por defecto al día de hoy. Las alarmas de
 * Retorno/App ya las programa MatrizViewModel.sincronizarAlarmasRetornoMatriz -- no se duplica
 * aquí. */
class FiltroFechaViewModel(
    private val matrizDao: MatrizDao,
    val driveHelper: DriveHelper,
    private val repository: SheetsRepository,
    private val sem6CacheStore: Sem6CacheStore,
    private val visitaMapaDao: VisitaMapaDao,
    private val ticketPagoDao: TicketPagoDao,
    private val sem6Dao: Sem6Dao
) : ViewModel() {

    private fun inicioDeHoy(): Long = java.time.LocalDate.now()
        .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
    private fun finDeHoy(): Long = java.time.LocalDate.now().plusDays(1)
        .atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() - 1

    // Una única observación de Room compartida por la lista y las sumatorias evita abrir
    // consultas/observadores idénticos separados cuando ambas secciones están visibles.
    private val matrizSource: StateFlow<List<MatrizEntity>> = matrizDao.getAllMatriz()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _desde = MutableStateFlow<Long?>(inicioDeHoy())
    val desde: StateFlow<Long?> = _desde

    private val _hasta = MutableStateFlow<Long?>(finDeHoy())
    val hasta: StateFlow<Long?> = _hasta

    private val _orden = MutableStateFlow(OrdenLista.ORIGINAL)
    val orden: StateFlow<OrdenLista> = _orden
    private val _miUbicacion = MutableStateFlow<Pair<Double, Double>?>(null)
    fun setOrden(o: OrdenLista, miUbicacion: Pair<Double, Double>? = null) {
        _orden.value = o
        if (miUbicacion != null) _miUbicacion.value = miUbicacion
    }

    // Filtro "Pagados" (ver FiltroFechaOrdenButton en SharedComponents.kt): muestra solo los
    // registros con Status="Pagado" del rango de fecha actual, junto con la sumatoria del
    // monto cobrado ese rango (ver totalCobradoRango más abajo).
    private val _soloPagados = MutableStateFlow(false)
    val soloPagados: StateFlow<Boolean> = _soloPagados
    fun toggleSoloPagados() { _soloPagados.value = !_soloPagados.value }

    private fun ordenar(list: List<MatrizEntity>, o: OrdenLista, miUbicacion: Pair<Double, Double>?): List<MatrizEntity> = when (o) {
        OrdenLista.FECHA_HORA_RECIENTE -> list.sortedByDescending { it.fecha ?: 0L }
        OrdenLista.FECHA_HORA_ANTIGUA -> list.sortedBy { it.fecha ?: 0L }
        // Precalcular cada distancia una vez y mantener los mismos valores de respaldo para GPS inválido.
        OrdenLista.UBICACION_CERCA -> if (miUbicacion == null) list else list
            .map { item -> item to (distanciaOrNull(item.ubicacion, miUbicacion) ?: Double.MAX_VALUE) }
            .sortedBy { it.second }.map { it.first }
        OrdenLista.UBICACION_LEJOS -> if (miUbicacion == null) list else list
            .map { item -> item to (distanciaOrNull(item.ubicacion, miUbicacion) ?: -1.0) }
            .sortedByDescending { it.second }.map { it.first }
        OrdenLista.ALFABETICO_AZ -> list.sortedBy { it.nombre.lowercase() }
        OrdenLista.ALFABETICO_ZA -> list.sortedByDescending { it.nombre.lowercase() }
        OrdenLista.ORIGINAL -> list
    }
    private fun distanciaOrNull(raw: String?, miUbicacion: Pair<Double, Double>): Double? =
        parseLatLngOrden(raw)?.let { distanciaKm(miUbicacion, it) }

    private data class FiltroParams(val desde: Long?, val hasta: Long?, val orden: OrdenLista, val loc: Pair<Double, Double>?, val soloPagados: Boolean)

    @OptIn(ExperimentalCoroutinesApi::class)
    val filteredList: StateFlow<List<MatrizEntity>> = combine(_desde, _hasta, _orden, _miUbicacion, _soloPagados) { d, h, o, loc, solo ->
        FiltroParams(d, h, o, loc, solo)
    }.flatMapLatest { p ->
        matrizSource.map { list ->
            val enRango = if (p.desde != null && p.hasta != null) {
                list.filter { val f = it.fecha; f != null && f in p.desde..p.hasta && !tieneEstado(it.estado, "PASE") }
            } else {
                list.filter { !tieneEstado(it.estado, "PASE") }
            }
            val filtrada = if (p.soloPagados) enRango.filter { esPagado(it.estado) } else enRango
            ordenar(filtrada, p.orden, p.loc)
        }
    }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Sumatoria de montoCobrado de los registros "Pagado" del rango de fecha actual (para el
     * encabezado que se muestra cuando el filtro "Pagados" está activo). Independiente de
     * orden/soloPagados a propósito: siempre refleja el total del rango visible. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val totalCobradoRango: StateFlow<Double> = combine(_desde, _hasta) { d, h -> d to h }
        .flatMapLatest { (d, h) ->
            matrizSource.map { list ->
                list.filter { val f = it.fecha; (d == null || h == null || (f != null && f in d..h)) && esPagado(it.estado) }
                    .sumOf { montoPagadoDe(it) }
            }
        }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.0)

    /** Monto de un registro Pagado: lo cobrado según el ticket; si se marcó Pagado a mano (sin ticket), su Req. */
    private fun montoPagadoDe(r: MatrizEntity): Double {
        val cobrado = r.montoCobrado ?: 0.0
        return if (cobrado > 0.0) cobrado else r.requisito.replace(Regex("[^0-9.]"), "").toDoubleOrNull() ?: 0.0
    }

    /** Pagados marcados a mano (sin ticket leído): su Req. Se suma a los tickets para el TOTAL sin contar dos veces
     * a un cliente que ya entró por su ticket. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val totalPagadoSinTicketRango: StateFlow<Double> = combine(_desde, _hasta) { d, h -> d to h }
        .flatMapLatest { (d, h) ->
            matrizSource.map { list ->
                list.filter { val f = it.fecha; (d == null || h == null || (f != null && f in d..h)) && esPagado(it.estado) && (it.montoCobrado ?: 0.0) <= 0.0 }
                    .sumOf { montoPagadoDe(it) }
            }
        }.flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.0)

    /** Tickets leídos por OCR en el rango visible (para verlos y borrar uno mal leído). */
    @OptIn(ExperimentalCoroutinesApi::class)
    val ticketsRango: StateFlow<List<TicketPagoEntity>> = combine(_desde, _hasta) { d, h -> d to h }
        .flatMapLatest { (d, h) ->
            if (d != null && h != null) ticketPagoDao.listarEnRango(d, h) else flowOf(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    fun borrarTicket(id: String) { viewModelScope.launch { ticketPagoDao.borrar(id) } }

    /** Suma exclusivamente los montos de tickets leídos por OCR, independiente del status. */
    @OptIn(ExperimentalCoroutinesApi::class)
    val totalTicketsRango: StateFlow<Double> = combine(_desde, _hasta) { d, h -> d to h }
        .flatMapLatest { (d, h) ->
            if (d != null && h != null) ticketPagoDao.totalEnRango(d, h)
            else flowOf(0.0)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.0)

    /** TOTAL de la barra: tickets leídos + clientes con status Pagado que no tienen ticket (cada cobro cuenta una sola vez). */
    val totalGeneralRango: StateFlow<Double> = combine(totalTicketsRango, totalPagadoSinTicketRango) { a, b -> a + b }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0.0)

    fun setRangoFecha(desde: Long?, hasta: Long?) {
        _desde.value = desde
        _hasta.value = hasta
    }

    /** Restaura el filtro al día de hoy (para el botón "Hoy" si se agrega uno más adelante). */
    fun filtrarHoy() = setRangoFecha(inicioDeHoy(), finDeHoy())

    /** Guarda status y hora localmente (Room) y los marca dirty para subirlos al Sheet de
     * Matriz en el próximo sync -- ya no hay una hoja "Filtro Fecha" aparte que actualizar. */
    fun guardarEstadoYHora(id: String, nuevoEstado: String, nuevaHora: String, notificacionesHelper: NotificacionesHelper, onResult: (String?) -> Unit = {}) {
        viewModelScope.launch {
            val anterior = matrizDao.getById(id)
            matrizDao.updateEstadoYHora(id, nuevoEstado, nuevaHora)
            // Retorno: el aviso solo suena si el status o la hora cambiaron en este guardado.
            if (anterior != null && (anterior.estado.trim() != nuevoEstado.trim() || (anterior.hora ?: "").trim() != nuevaHora.trim())) notificacionesHelper.confirmarRetorno(id)
            // Mapa: solo cuenta como visita si el registro editado tiene fecha de hoy.
            if (anterior?.fecha != null && inicioDelDia(anterior.fecha) == inicioDelDia()) {
                visitaMapaDao.registrarVisitaHoy("M:$id", anterior.nombre, anterior.ubicacion, id)
            }
            onResult(notificacionesHelper.evaluarProgramacion(nuevoEstado, nuevaHora))
        }
    }

    // Escaneo de ticket de cobranza (foto) -- ver FiltroFechaOrdenButton/ícono en el drawer
    // (AppNavigationDrawer.kt) y extraerDatosTicketDeImagen (SharedComponents.kt).
    private val _ticketPagoEnProgreso = MutableStateFlow(false)
    val ticketPagoEnProgreso: StateFlow<Boolean> = _ticketPagoEnProgreso
    private val _ticketPagoResultado = MutableStateFlow<String?>(null)
    val ticketPagoResultado: StateFlow<String?> = _ticketPagoResultado
    fun limpiarTicketPagoResultado() { _ticketPagoResultado.value = null }

    /** Lee la foto del ticket de cobranza (OCR) y busca al cliente en DOS lugares:
     * 1) Filtro Fecha (registros de hoy): si lo encuentra lo marca "Pagado" con el monto leído.
     * 2) Semana 6 (hoja de la semana actual): si lo encuentra lo marca "Recuperado" SOLO si el
     *    monto del ticket es igual o mayor al campo Abono del registro.
     * La búsqueda (CU, nombre tolerante, texto completo) es la misma en ambos. [onSem6Cambio] se
     * llama cuando se escribió algo en Semana 6, para que la pantalla recargue. */
    private val _ticketPendiente = MutableStateFlow<TicketPendiente?>(null)
    val ticketPendiente: StateFlow<TicketPendiente?> = _ticketPendiente
    fun cancelarTicketPendiente() { _ticketPendiente.value = null }

    /** El usuario escribió el monto de un ticket que el OCR no pudo leer: se procesa igual que uno leído. */
    fun confirmarMontoTicket(monto: Double, onSem6Cambio: () -> Unit = {}) {
        val pendiente = _ticketPendiente.value ?: return
        _ticketPendiente.value = null
        viewModelScope.launch {
            _ticketPagoEnProgreso.value = true
            procesarDatosTicket(pendiente.datos.copy(monto = monto), onSem6Cambio)
        }
    }

    fun registrarPagoDesdeTicket(context: android.content.Context, uri: android.net.Uri, onSem6Cambio: () -> Unit = {}) {
        viewModelScope.launch {
            _ticketPagoEnProgreso.value = true
            val datos = extraerDatosTicketDeImagen(context, uri)
            val cuTicket = datos.cu?.filter { it.isDigit() }.orEmpty()
            if (datos.nombre.isNullOrBlank() && cuTicket.isBlank() && datos.textoCompleto.isBlank()) {
                _ticketPagoEnProgreso.value = false
                _ticketPagoResultado.value = "No se pudo leer el nombre del cliente en el ticket"
                return@launch
            }
            // Sin monto: se pide a mano (con los montos vistos y el texto leído) en vez de perder el ticket.
            if (datos.monto == null) {
                _ticketPagoEnProgreso.value = false
                _ticketPendiente.value = TicketPendiente(datos, candidatosDeMonto(datos.textoCompleto))
                return@launch
            }
            procesarDatosTicket(datos, onSem6Cambio)
        }
    }

    private suspend fun procesarDatosTicket(datos: DatosTicketOcr, onSem6Cambio: () -> Unit) {
        run {
            val mensajes = mutableListOf<String>()
            val montoTxt = datos.monto?.let { "$" + "%.2f".format(java.util.Locale.US, it) }

            // Cada ticket leído con monto se guarda como ticket independiente para el total.
            datos.monto?.let { monto ->
                val cuDigitos = datos.cu?.filter { it.isDigit() }.orEmpty()
                val nombreTk = datos.nombre?.trim()?.uppercase().orEmpty()
                // Sin duplicados: el mismo cliente con el mismo monto el mismo día cuenta una sola vez.
                val yaEsta = (cuDigitos.isNotEmpty() || nombreTk.isNotEmpty()) &&
                    ticketPagoDao.contarSimilares(monto, cuDigitos, nombreTk, inicioDeHoy()) > 0
                if (yaEsta) mensajes += "Ese ticket ya estaba contado hoy (no se suma otra vez)"
                else ticketPagoDao.insertar(
                    TicketPagoEntity(
                        id = "T:" + System.currentTimeMillis() + ":" + kotlin.math.abs(datos.textoCompleto.hashCode()),
                        fecha = System.currentTimeMillis(),
                        nombre = nombreTk.ifEmpty { null },
                        cu = cuDigitos.ifEmpty { null },
                        monto = monto
                    )
                )
            }

            // ── 1) Filtro Fecha (hoy) ──
            val candidatosHoy = matrizDao.getMatrizEnRango(inicioDeHoy(), finDeHoy())
                .filter { !tieneEstado(it.estado, "PASE") }
            val busquedaFf = buscarClienteDeTicket(datos, candidatosHoy, { it.nombre }, { it.folioP })
            val matchFf = busquedaFf.match
            if (matchFf != null) {
                val hora = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date())
                // Conserva el otro status del registro (máximo 2): queda "Pagado" más el que ya tenía.
                val estadoNuevo = unirEstados((estadosDe(matchFf.estado).filterNot { it.equals("Pagado", ignoreCase = true) } + "Pagado").takeLast(MAX_ESTADOS))
                matrizDao.marcarPagadoConMonto(matchFf.id, datos.monto ?: 0.0, hora, estadoNuevo)
                visitaMapaDao.registrarVisitaHoy("M:${matchFf.id}", matchFf.nombre, matchFf.ubicacion, matchFf.id)
                mensajes += if (datos.monto != null) "Marcado como Pagado: ${matchFf.nombre} ($montoTxt)"
                else "Marcado como Pagado: ${matchFf.nombre} (no se detectó el monto, revísalo manualmente)"
            } else if (busquedaFf.ambiguos.isNotEmpty()) {
                mensajes += if (busquedaFf.porTexto) "Varios clientes de hoy aparecen en el ticket: ${busquedaFf.ambiguos.joinToString()}. Márcalo manualmente"
                else "Varios clientes de hoy coinciden con \"${datos.nombre}\": ${busquedaFf.ambiguos.joinToString()}. Márcalo manualmente"
            }

            // ── 2) Semana 6 (hoja de la semana actual; si no hay red, la última copia guardada) ──
            val hojaSem6 = currentSem6SheetName()
            val itemsSem6 = sem6Dao.obtenerHoja(hojaSem6).map { it.toItem() }
            val busquedaS6 = buscarClienteDeTicket(datos, itemsSem6, { it.nombre }, { it.cu })
            val matchS6 = busquedaS6.match
            if (matchS6 != null) {
                val abono = matchS6.abono.replace("[^0-9.]".toRegex(), "").toDoubleOrNull()
                val monto = datos.monto
                when {
                    monto == null -> mensajes += "Semana 6: encontré a ${matchS6.nombre} pero no se detectó el monto, no se marcó Recuperado"
                    abono == null || abono <= 0.0 -> mensajes += "Semana 6: ${matchS6.nombre} no tiene Abono capturado, no se marcó Recuperado"
                    monto + 0.005 < abono -> mensajes += "Semana 6: ${matchS6.nombre} pagó $montoTxt, menos del Abono ($${"%.2f".format(java.util.Locale.US, abono)}); no se marcó Recuperado"
                    else -> {
                        val ok = sem6Dao.actualizarSusceptible(hojaSem6, matchS6.id, "Recuperado") > 0
                        if (ok) {
                            onSem6Cambio()
                            mensajes += "Semana 6: ${matchS6.nombre} marcado Recuperado ($montoTxt ≥ Abono)"
                        } else mensajes += "Semana 6: no se pudo marcar a ${matchS6.nombre} como Recuperado (revisa tu conexión)"
                    }
                }
            } else if (busquedaS6.ambiguos.isNotEmpty()) {
                mensajes += "Semana 6: varios clientes coinciden (${busquedaS6.ambiguos.joinToString()}). Márcalo manualmente"
            }

            _ticketPagoEnProgreso.value = false
            _ticketPagoResultado.value = if (mensajes.isEmpty())
                "No se encontró a \"${datos.nombre.orEmpty()}\" en Filtro Fecha (hoy) ni en Semana 6"
            else mensajes.joinToString("\n")
        }
    }
}

/** Resultado de buscar al cliente del ticket: [match] si hubo uno solo; [ambiguos] (nombres) si
 * varios empataron; [porTexto] indica que el empate fue por el respaldo de texto completo. */
internal class BusquedaTicket<T>(val match: T?, val ambiguos: List<String> = emptyList(), val porTexto: Boolean = false)

/** Busca al cliente del ticket entre [candidatos]: 1) CU exacto, 2) nombre tolerante (todas las
 * palabras del nombre más corto dentro del más largo), 3) respaldo: todas las palabras del nombre
 * del candidato en cualquier parte del texto del ticket. Misma lógica para Filtro Fecha y Semana 6. */
internal fun <T> buscarClienteDeTicket(
    datos: DatosTicketOcr,
    candidatos: List<T>,
    nombreDe: (T) -> String,
    cuDe: (T) -> String?
): BusquedaTicket<T> {
    val cuTicket = datos.cu?.filter { it.isDigit() }.orEmpty()
    // 1) CU (número de cliente): es único, así que si coincide es el cliente.
    if (cuTicket.length >= 8) {
        candidatos.firstOrNull { cuDe(it)?.filter { c -> c.isDigit() } == cuTicket }?.let { return BusquedaTicket(it) }
    }
    // 2) Nombre tolerante: el ticket trae el nombre completo (con apellido materno) y en la lista
    //    a veces está abreviado, o con otro orden/un typo del OCR.
    if (!datos.nombre.isNullOrBlank()) {
        val tokensTicket = tokensNombre(datos.nombre)
        val puntuados = candidatos.mapNotNull { c ->
            val tokensC = tokensNombre(nombreDe(c))
            val (corto, largo) = if (tokensC.size <= tokensTicket.size) tokensC to tokensTicket else tokensTicket to tokensC
            if (corto.size < 2) return@mapNotNull null
            val enComun = corto.count { t -> largo.any { l -> tokenParecido(t, l) } }
            if (enComun == corto.size) c to enComun else null
        }
        val mejor = puntuados.maxOfOrNull { it.second }
        val ganadores = puntuados.filter { it.second == mejor }.map { it.first }
        if (ganadores.size > 1) return BusquedaTicket(null, ganadores.map(nombreDe))
        ganadores.firstOrNull()?.let { return BusquedaTicket(it) }
    }
    // 3) Respaldo: nombre incompleto en el renglón (partido en varios renglones o mal leído).
    if (datos.textoCompleto.isNotBlank()) {
        val tokensTexto = tokensNombre(datos.textoCompleto)
        val puntuados = candidatos.mapNotNull { c ->
            val tokensC = tokensNombre(nombreDe(c))
            if (tokensC.size < 2) return@mapNotNull null
            if (tokensC.all { t -> tokensTexto.any { l -> tokenParecido(t, l) } }) c to tokensC.size else null
        }
        val mejor = puntuados.maxOfOrNull { it.second }
        val ganadores = puntuados.filter { it.second == mejor }.map { it.first }
        if (ganadores.size > 1) return BusquedaTicket(null, ganadores.map(nombreDe), porTexto = true)
        ganadores.firstOrNull()?.let { return BusquedaTicket(it) }
    }
    return BusquedaTicket(null)
}

/** Palabras del nombre en mayúsculas y sin acentos, sin puntuación ni partículas sueltas. */
internal fun tokensNombre(nombre: String): List<String> =
    quitarAcentos(nombre).uppercase().split(Regex("[^A-Z]+")).filter { it.length >= 2 }

/** Igual, o a 1 letra de diferencia (error típico de OCR) si la palabra tiene 5+ letras. */
internal fun tokenParecido(a0: String, b0: String): Boolean {
    // El OCR confunde "I" con "L" (Iván/Lván): para comparar se tratan como la misma letra.
    val a = a0.replace('L', 'I'); val b = b0.replace('L', 'I')
    if (a == b) return true
    if (a.length < 5 || b.length < 5 || kotlin.math.abs(a.length - b.length) > 1) return false
    var i = 0; var j = 0; var difs = 0
    while (i < a.length && j < b.length) {
        if (a[i] == b[j]) { i++; j++; continue }
        if (++difs > 1) return false
        when {
            a.length > b.length -> i++
            b.length > a.length -> j++
            else -> { i++; j++ }
        }
    }
    return difs + (a.length - i) + (b.length - j) <= 1
}
