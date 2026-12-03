package com.example.matrizapp

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.KeyboardArrowLeft
import androidx.compose.material.icons.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private data class FotoPendiente(val textoOcr: String, val candidatos: List<MatrizEntity>)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportarMatrizScreen(viewModel: MatrizViewModel) {
    val context = LocalContext.current
    val todos by viewModel.matrizList.collectAsState()
    val scope = rememberCoroutineScope()
    var busqueda by remember { mutableStateOf("") }
    var seleccionados by remember { mutableStateOf<List<MatrizEntity>>(emptyList()) }
    var mostrarResultados by remember { mutableStateOf(false) }
    var procesando by remember { mutableStateOf(false) }
    var progreso by remember { mutableStateOf("") }
    var generando by remember { mutableStateOf(false) }
    var generandoMalos by remember { mutableStateOf(false) }
    var limpiar by remember { mutableStateOf(false) }
    var pendientes by remember { mutableStateOf<List<FotoPendiente>>(emptyList()) }

    val resultados = remember(todos, busqueda, seleccionados) { buscarCoincidenciasExportacion(todos, busqueda, seleccionados) }
    val selector = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris: List<Uri> ->
        if (uris.isEmpty()) return@rememberLauncherForActivityResult
        procesando = true
        scope.launch {
            var auto = 0
            var sin = 0
            val nuevos = mutableListOf<FotoPendiente>()
            uris.forEachIndexed { i, uri ->
                progreso = "Procesando foto ${i + 1} de ${uris.size}…"
                val texto = extraerNombreDeImagen(context, uri)
                if (texto.isNullOrBlank()) { sin++ } else {
                    val candidatos = buscarCoincidenciasExportacion(todos, texto, seleccionados)
                    val normal = normalizarNombreParaExportacion(texto)
                    val exactas = candidatos.filter { normalizarNombreParaExportacion(it.nombre) == normal }
                    if (exactas.size == 1) {
                        val r = exactas.first()
                        if (seleccionados.none { it.id == r.id }) { seleccionados += r; auto++ }
                    } else if (candidatos.isNotEmpty()) nuevos += FotoPendiente(texto, candidatos.take(10)) else sin++
                }
            }
            pendientes += nuevos
            procesando = false
            progreso = ""
            Toast.makeText(context, "Fotos procesadas: ${uris.size}. Agregados: $auto. Revisar: ${nuevos.size}. Sin coincidencia: $sin.", Toast.LENGTH_LONG).show()
        }
    }

    Scaffold(topBar = { SmallTopAppBar(title = { Text("Exportar Matriz") }) }) { padding ->
        Column(Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Spacer(Modifier.height(4.dp))
            Text("Selecciona los clientes que quieres incluir. La información exportada se toma completa desde Matriz.", style = MaterialTheme.typography.bodyMedium)
            // Dos modos: selección manual (como siempre) o filtros por semana del año / fecha fija / rango + status.
            var modoFiltros by remember { mutableStateOf(false) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !modoFiltros, onClick = { modoFiltros = false }, label = { Text("Manual") })
                FilterChip(selected = modoFiltros, onClick = { modoFiltros = true }, label = { Text("Por fecha / semana") })
            }
            if (modoFiltros) {
                ExportarPorFiltrosSeccion(todos = todos, generando = generandoMalos) { lista, prefijo ->
                    generandoMalos = true
                    scope.launch {
                        try {
                            val resultado = generarExcelMatrizConUrls(context, lista, prefijo)
                            abrirArchivoExcel(context, resultado.archivo)
                            Toast.makeText(context, "Excel generado: ${lista.size} registros.", Toast.LENGTH_LONG).show()
                        } catch (e: Exception) {
                            Toast.makeText(context, "No se pudo generar el Excel: ${e.message ?: "error"}", Toast.LENGTH_LONG).show()
                        } finally { generandoMalos = false }
                    }
                }
            }
            if (!modoFiltros) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                OutlinedTextField(value = busqueda, onValueChange = { busqueda = it; mostrarResultados = it.isNotBlank() }, modifier = Modifier.weight(1f), singleLine = true, label = { Text("Nombre, TT o CU") }, leadingIcon = { Icon(Icons.Default.Search, null) }, trailingIcon = { if (busqueda.isNotBlank()) IconButton({ busqueda = ""; mostrarResultados = false }) { Icon(Icons.Default.Close, "Limpiar") } })
                Spacer(Modifier.width(6.dp))
                IconButton(onClick = { selector.launch("image/*") }, enabled = !procesando) { if (procesando) CircularProgressIndicator(Modifier.width(20.dp), strokeWidth = 2.dp) else Icon(Icons.Default.CameraAlt, "Agregar fotos") }
            }
            if (progreso.isNotBlank()) Text(progreso, style = MaterialTheme.typography.bodySmall)

            if (mostrarResultados && busqueda.isNotBlank()) {
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(Modifier.fillMaxWidth().padding(10.dp)) {
                        Text("Coincidencias", style = MaterialTheme.typography.titleSmall)
                        resultados.forEach { r ->
                            Row(Modifier.fillMaxWidth().padding(vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) { Text(r.nombre); Text("TT: ${r.numTT} · CU: ${r.folioP.orEmpty()}", style = MaterialTheme.typography.bodySmall) }
                                IconButton({ if (seleccionados.none { it.id == r.id }) seleccionados += r; busqueda = ""; mostrarResultados = false }) { Icon(Icons.Default.Add, "Agregar") }
                            }
                            Divider()
                        }
                        if (resultados.isEmpty()) Text("Sin coincidencias. Prueba otro texto.")
                    }
                }
            }

            if (pendientes.isNotEmpty()) {
                Card(Modifier.fillMaxWidth(), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)) {
                    Column(Modifier.fillMaxWidth().padding(10.dp)) {
                        Text("Revisar fotos (${pendientes.size})", style = MaterialTheme.typography.titleSmall)
                        Column(Modifier.fillMaxWidth().heightIn(max = 280.dp).verticalScroll(rememberScrollState())) {
                            pendientes.forEachIndexed { index, p ->
                                Text("OCR: ${p.textoOcr}", style = MaterialTheme.typography.bodySmall)
                                p.candidatos.forEach { r -> TextButton({ if (seleccionados.none { it.id == r.id }) seleccionados += r; pendientes = pendientes.toMutableList().also { it.removeAt(index) } }) { Text("${r.nombre} · TT ${r.numTT}") } }
                                Divider()
                            }
                        }
                        TextButton({ pendientes = emptyList() }) { Text("Cerrar revisiones") }
                    }
                }
            }

            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Text("Seleccionados: ${seleccionados.size}", style = MaterialTheme.typography.titleMedium)
                if (seleccionados.isNotEmpty()) TextButton({ limpiar = true }) { Text("Limpiar") }
            }
            Divider()
            if (seleccionados.isEmpty()) {
                Column(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) { Text("Aún no hay clientes seleccionados."); Text("Puedes buscarlos manualmente o agregar fotos.", style = MaterialTheme.typography.bodySmall) }
            } else {
                LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(seleccionados, key = { it.id }) { r -> Card(Modifier.fillMaxWidth()) { Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) { Column(Modifier.weight(1f)) { Text(r.nombre, style = MaterialTheme.typography.titleSmall); Text("TT: ${r.numTT} · CU: ${r.folioP.orEmpty()}", style = MaterialTheme.typography.bodySmall) }; IconButton({ seleccionados = seleccionados.filterNot { it.id == r.id } }) { Icon(Icons.Default.Delete, "Quitar") } } } }
                }
            }
            Button(onClick = {
                generando = true
                scope.launch {
                    try {
                        val resultado = generarExcelMatrizConUrls(context, seleccionados)
                        abrirArchivoExcel(context, resultado.archivo)
                        Toast.makeText(context, "Excel generado. Enlaces de imagen: ${resultado.urlsEncontradas}/${resultado.totalFuentes}.", Toast.LENGTH_LONG).show()
                    } catch (e: Exception) { Toast.makeText(context, "No se pudo generar el Excel: ${e.message ?: "error"}", Toast.LENGTH_LONG).show() }
                    finally { generando = false }
                }
            }, enabled = seleccionados.isNotEmpty() && !generando, modifier = Modifier.fillMaxWidth()) {
                if (generando) { CircularProgressIndicator(Modifier.width(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Generando…") } else { Icon(Icons.Default.FileDownload, null); Spacer(Modifier.width(8.dp)); Text("Generar Excel (${seleccionados.size})") }
            }
            Spacer(Modifier.height(8.dp))
            }
        }
    }
    if (limpiar) AlertDialog(onDismissRequest = { limpiar = false }, title = { Text("Limpiar selección") }, text = { Text("Se quitarán todos los clientes acumulados. Matriz no se modifica.") }, confirmButton = { TextButton({ seleccionados = emptyList(); limpiar = false }) { Text("Limpiar") } }, dismissButton = { TextButton({ limpiar = false }) { Text("Cancelar") } })
}

private fun buscarCoincidenciasExportacion(registros: List<MatrizEntity>, texto: String, seleccionados: List<MatrizEntity>): List<MatrizEntity> {
    val q = normalizarNombreParaExportacion(texto)
    if (q.isBlank()) return emptyList()
    return registros.asSequence().filter { r -> normalizarNombreParaExportacion(r.nombre).contains(q) || normalizarNombreParaExportacion(r.numTT).contains(q) || normalizarNombreParaExportacion(r.folioP).contains(q) }.filterNot { r -> seleccionados.any { it.id == r.id } }.take(30).toList()
}

private fun normalizarNombreParaExportacion(valor: String?): String = java.text.Normalizer.normalize(valor.orEmpty(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{InCombiningDiacriticalMarks}+"), "").uppercase(Locale.ROOT).replace("Ñ", "N").replace(Regex("[^A-Z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()

private fun abrirArchivoExcel(context: Context, archivo: File) {
    val uri = androidx.core.content.FileProvider.getUriForFile(context, "com.example.matrizapp.fileprovider", archivo)
    val intent = Intent(Intent.ACTION_VIEW).apply { setDataAndType(uri, "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    try { context.startActivity(Intent.createChooser(intent, "Abrir Excel")) } catch (_: Exception) { Toast.makeText(context, "Excel generado: ${archivo.name}", Toast.LENGTH_LONG).show() }
}

private data class ResultadoExcel(val archivo: File, val totalFuentes: Int, val urlsEncontradas: Int)

private val DIAS_CORTO_EXPORT = listOf("Lun", "Mar", "Mié", "Jue", "Vie", "Sáb", "Dom")
private val DIAS_ARCHIVO_EXPORT = listOf("lunes", "martes", "miercoles", "jueves", "viernes", "sabado", "domingo")
private val ESTADOS_INTERES_EXPORT = setOf("Mal Zonificada", "Mal Punteada")

/** Lunes de la semana actual a las 00:00 (hora local). */
private fun inicioSemanaExport(): Long {
    val c = java.util.Calendar.getInstance()
    c.set(java.util.Calendar.HOUR_OF_DAY, 0); c.set(java.util.Calendar.MINUTE, 0); c.set(java.util.Calendar.SECOND, 0); c.set(java.util.Calendar.MILLISECOND, 0)
    val atrasLunes = (c.get(java.util.Calendar.DAY_OF_WEEK) + 5) % 7 // lunes=0 ... domingo=6
    c.add(java.util.Calendar.DAY_OF_YEAR, -atrasLunes)
    return c.timeInMillis
}

private fun sumarDiasExport(base: Long, dias: Int): Long {
    val c = java.util.Calendar.getInstance()
    c.timeInMillis = base
    c.add(java.util.Calendar.DAY_OF_YEAR, dias)
    return c.timeInMillis
}

private fun diaDelMesExport(millis: Long): Int =
    java.util.Calendar.getInstance().apply { timeInMillis = millis }.get(java.util.Calendar.DAY_OF_MONTH)

private enum class ModoFiltroExport { SEMANA, FECHA, RANGO }

private fun inicioDelDiaExport(millis: Long): Long =
    java.util.Calendar.getInstance().apply {
        timeInMillis = millis
        set(java.util.Calendar.HOUR_OF_DAY, 0); set(java.util.Calendar.MINUTE, 0); set(java.util.Calendar.SECOND, 0); set(java.util.Calendar.MILLISECOND, 0)
    }.timeInMillis

/** Clave de día local (sirve para ordenar por día sin crear un Calendar por comparación). */
private fun claveDiaExport(millis: Long): Long = (millis + java.util.TimeZone.getDefault().getOffset(millis)) / 86_400_000L

/** Semana ISO (lunes a domingo, la semana 1 tiene el 4 de enero): (año ISO, número de semana). */
private fun semanaIsoDe(millis: Long): Pair<Int, Int> {
    val c = java.util.Calendar.getInstance()
    c.firstDayOfWeek = java.util.Calendar.MONDAY; c.minimalDaysInFirstWeek = 4
    c.timeInMillis = millis
    return c.weekYear to c.get(java.util.Calendar.WEEK_OF_YEAR)
}

/** Lunes 00:00 de la semana ISO [semana] del año [anio]. */
private fun lunesDeSemanaIso(anio: Int, semana: Int): Long {
    val c = java.util.Calendar.getInstance()
    c.firstDayOfWeek = java.util.Calendar.MONDAY; c.minimalDaysInFirstWeek = 4
    c.clear()
    c.setWeekDate(anio, semana.coerceIn(1, 53), java.util.Calendar.MONDAY)
    return c.timeInMillis
}

private fun elegirFechaExport(context: Context, inicial: Long, onFecha: (Long) -> Unit) {
    val c = java.util.Calendar.getInstance().apply { timeInMillis = inicial }
    android.app.DatePickerDialog(context, { _, y, m, d ->
        onFecha(java.util.Calendar.getInstance().apply { clear(); set(y, m, d, 0, 0, 0) }.timeInMillis)
    }, c.get(java.util.Calendar.YEAR), c.get(java.util.Calendar.MONTH), c.get(java.util.Calendar.DAY_OF_MONTH)).show()
}

/** Filtros para exportar: por SEMANA del año (ej. la 13), por FECHA fija o por RANGO de fechas, más el status.
 * La semana permite elegir un día (Lun-Dom) o toda la semana. Se exporta exactamente lo que se ve en la lista. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ColumnScope.ExportarPorFiltrosSeccion(
    todos: List<MatrizEntity>,
    generando: Boolean,
    onGenerar: (List<MatrizEntity>, String) -> Unit
) {
    val context = LocalContext.current
    val hoy = remember { inicioDelDiaExport(System.currentTimeMillis()) }
    var modo by remember { mutableStateOf(ModoFiltroExport.SEMANA) }
    var lunes by remember { mutableStateOf(inicioSemanaExport()) }
    fun hoyEnSemana(l: Long): Int? = (0..6).firstOrNull { sumarDiasExport(l, it) == hoy }
    var diaSel by remember { mutableStateOf(hoyEnSemana(lunes)) }
    var fechaFija by remember { mutableStateOf(hoy) }
    var desde by remember { mutableStateOf(hoy) }
    var hasta by remember { mutableStateOf(hoy) }
    var estadosSel by remember { mutableStateOf(ESTADOS_INTERES_EXPORT) } // vacío = todos los status
    var dialogoSemana by remember { mutableStateOf(false) }

    val limites = remember(lunes) { (0..7).map { sumarDiasExport(lunes, it) } } // 7 días + el lunes siguiente
    val (anioIso, semanaIso) = remember(lunes) { semanaIsoDe(lunes) }
    val fCorta = remember { SimpleDateFormat("d MMM", Locale("es", "MX")) }
    val fLarga = remember { SimpleDateFormat("dd/MM/yyyy", Locale.US) }
    val fItem = remember { SimpleDateFormat("EEE dd/MM HH:mm", Locale("es", "MX")) }

    fun pasaStatus(r: MatrizEntity) = estadosSel.isEmpty() || estadosSel.any { it.equals(r.estado.trim(), ignoreCase = true) }

    // Ventana de fechas [ini, fin) según el modo.
    val ini: Long
    val fin: Long
    when (modo) {
        ModoFiltroExport.SEMANA -> { val d = diaSel; ini = if (d == null) limites[0] else limites[d]; fin = if (d == null) limites[7] else limites[d + 1] }
        ModoFiltroExport.FECHA -> { ini = fechaFija; fin = sumarDiasExport(fechaFija, 1) }
        ModoFiltroExport.RANGO -> { ini = minOf(desde, hasta); fin = sumarDiasExport(maxOf(desde, hasta), 1) }
    }

    // Conteo por día para los chips de la semana (respeta el filtro de status).
    val conteoSemana = remember(todos, estadosSel, lunes) {
        val enSemana = todos.filter { r -> val f = r.fecha; f != null && f >= limites[0] && f < limites[7] && pasaStatus(r) }
        (0..6).map { i -> enSemana.count { (it.fecha ?: 0L) >= limites[i] && (it.fecha ?: 0L) < limites[i + 1] } }
    }
    val visibles = remember(todos, estadosSel, ini, fin) {
        todos.filter { r -> val f = r.fecha; f != null && f >= ini && f < fin && pasaStatus(r) }
            .sortedWith(compareBy({ claveDiaExport(it.fecha ?: 0L) }, { it.estado }, { it.fecha ?: 0L }, { it.nombre }))
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = modo == ModoFiltroExport.SEMANA, onClick = { modo = ModoFiltroExport.SEMANA }, label = { Text("Semana") })
        FilterChip(selected = modo == ModoFiltroExport.FECHA, onClick = { modo = ModoFiltroExport.FECHA }, label = { Text("Fecha") })
        FilterChip(selected = modo == ModoFiltroExport.RANGO, onClick = { modo = ModoFiltroExport.RANGO }, label = { Text("Rango") })
    }

    when (modo) {
        ModoFiltroExport.SEMANA -> {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { lunes = sumarDiasExport(lunes, -7); diaSel = hoyEnSemana(lunes) }) { Icon(Icons.Default.KeyboardArrowLeft, "Semana anterior") }
                TextButton(onClick = { dialogoSemana = true }, modifier = Modifier.weight(1f)) {
                    Text("Semana $semanaIso · ${fCorta.format(Date(limites[0]))} – ${fCorta.format(Date(limites[6]))} $anioIso")
                }
                IconButton(onClick = { lunes = sumarDiasExport(lunes, 7); diaSel = hoyEnSemana(lunes) }) { Icon(Icons.Default.KeyboardArrowRight, "Semana siguiente") }
            }
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                FilterChip(selected = diaSel == null, onClick = { diaSel = null }, label = { Text("Toda la semana · ${conteoSemana.sum()}") })
                (0..6).forEach { i ->
                    FilterChip(
                        selected = diaSel == i,
                        onClick = { diaSel = if (diaSel == i) null else i },
                        label = { Text("${DIAS_CORTO_EXPORT[i]} ${diaDelMesExport(limites[i])} · ${conteoSemana[i]}") }
                    )
                }
            }
        }
        ModoFiltroExport.FECHA -> {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { elegirFechaExport(context, fechaFija) { fechaFija = it } }) { Text("Fecha: ${fLarga.format(Date(fechaFija))}") }
                TextButton(onClick = { fechaFija = hoy }) { Text("Hoy") }
                TextButton(onClick = { fechaFija = sumarDiasExport(hoy, -1) }) { Text("Ayer") }
            }
        }
        ModoFiltroExport.RANGO -> {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { elegirFechaExport(context, desde) { desde = it } }, modifier = Modifier.weight(1f)) { Text("Desde: ${fCorta.format(Date(desde))}") }
                OutlinedButton(onClick = { elegirFechaExport(context, hasta) { hasta = it } }, modifier = Modifier.weight(1f)) { Text("Hasta: ${fCorta.format(Date(hasta))}") }
            }
        }
    }

    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("Status:", style = MaterialTheme.typography.labelLarge)
        ESTADOS_MATRIZ.forEach { e ->
            FilterChip(
                selected = e in estadosSel,
                onClick = { estadosSel = if (e in estadosSel) estadosSel - e else estadosSel + e },
                label = { Text(e) }
            )
        }
    }
    Text(
        if (estadosSel.isEmpty()) "Sin filtro de status: se muestran todos." else "Solo: ${estadosSel.joinToString(" · ")}",
        style = MaterialTheme.typography.bodySmall
    )
    Divider()
    if (visibles.isEmpty()) {
        Column(Modifier.fillMaxWidth().weight(1f), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text("No hay registros con esos filtros.")
            Text("La fecha es la del último guardado del registro.", style = MaterialTheme.typography.bodySmall)
        }
    } else {
        LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(bottom = 8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(visibles) { r ->
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth().padding(12.dp)) {
                        Text(r.nombre, style = MaterialTheme.typography.titleSmall)
                        Text("${r.estado.ifBlank { "Sin status" }} · ${fItem.format(Date(r.fecha ?: 0L))}", style = MaterialTheme.typography.bodySmall)
                        Text("TT: ${r.numTT} · Sem: ${r.semana}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }

    val etiqueta = when (modo) {
        ModoFiltroExport.SEMANA -> diaSel?.let { "${DIAS_CORTO_EXPORT[it]} ${diaDelMesExport(limites[it])}" } ?: "toda la semana $semanaIso"
        ModoFiltroExport.FECHA -> fLarga.format(Date(fechaFija))
        ModoFiltroExport.RANGO -> "${fCorta.format(Date(ini))} – ${fCorta.format(Date(sumarDiasExport(fin, -1)))}"
    }
    val base = when (modo) {
        ModoFiltroExport.SEMANA -> diaSel?.let { "${DIAS_ARCHIVO_EXPORT[it]}_sem$semanaIso" } ?: "semana$semanaIso"
        ModoFiltroExport.FECHA -> "fecha_" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(fechaFija))
        ModoFiltroExport.RANGO -> "rango_" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(ini)) + "_" + SimpleDateFormat("yyyyMMdd", Locale.US).format(Date(sumarDiasExport(fin, -1)))
    }
    val prefijo = base + "_" + (if (estadosSel == ESTADOS_INTERES_EXPORT) "mal_zonificada_punteada" else if (estadosSel.isEmpty()) "todos" else "filtrado")
    Button(
        onClick = { onGenerar(visibles, prefijo) },
        enabled = visibles.isNotEmpty() && !generando,
        modifier = Modifier.fillMaxWidth().height(52.dp)
    ) {
        if (generando) { CircularProgressIndicator(Modifier.width(20.dp), strokeWidth = 2.dp); Spacer(Modifier.width(8.dp)); Text("Generando…") }
        else { Icon(Icons.Default.FileDownload, null); Spacer(Modifier.width(8.dp)); Text("Excel de $etiqueta (${visibles.size})") }
    }

    if (dialogoSemana) {
        var textoSemana by remember { mutableStateOf(semanaIso.toString()) }
        var textoAnio by remember { mutableStateOf(anioIso.toString()) }
        AlertDialog(
            onDismissRequest = { dialogoSemana = false },
            title = { Text("Ir a una semana del año") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = textoSemana, onValueChange = { textoSemana = it.filter { c -> c.isDigit() }.take(2) }, label = { Text("Semana (1 a 53)") }, singleLine = true)
                    OutlinedTextField(value = textoAnio, onValueChange = { textoAnio = it.filter { c -> c.isDigit() }.take(4) }, label = { Text("Año") }, singleLine = true)
                }
            },
            confirmButton = {
                Button(onClick = {
                    val s = textoSemana.toIntOrNull(); val a = textoAnio.toIntOrNull()
                    if (s != null && a != null && s in 1..53 && a in 2000..2100) {
                        lunes = lunesDeSemanaIso(a, s)
                        diaSel = hoyEnSemana(lunes)
                        dialogoSemana = false
                    } else Toast.makeText(context, "Escribe una semana de 1 a 53 y un año válido.", Toast.LENGTH_SHORT).show()
                }) { Text("Ir") }
            },
            dismissButton = { TextButton(onClick = { dialogoSemana = false }) { Text("Cancelar") } }
        )
    }
}

private suspend fun generarExcelMatrizConUrls(context: Context, registros: List<MatrizEntity>, prefijo: String = "matriz"): ResultadoExcel = withContext(Dispatchers.IO) {
    val carpeta = File(context.cacheDir, "exportaciones").apply { mkdirs() }
    val archivo = File(carpeta, "${prefijo}_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}.xlsx")
    val driveHelper = (context.applicationContext as MainApplication).container.driveHelper
    data class Enlace(val fila: Int, val columna: Int, val url: String)
    val enlaces = mutableListOf<Enlace>()
    var totalFuentes = 0

    suspend fun resolver(raw: String?, fila: Int, columna: Int) {
        if (raw.isNullOrBlank()) return
        totalFuentes++
        driveHelper.findImageUrl(raw)?.let { enlaces += Enlace(fila, columna, it) }
    }
    registros.forEachIndexed { index, r -> val fila = index + 2; resolver(r.imagenUrl, fila, 9); resolver(r.imagenUrl2, fila, 10) }

    FileOutputStream(archivo).use { fos -> ZipOutputStream(fos).use { zip ->
        fun entry(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray(Charsets.UTF_8)); zip.closeEntry() }
        fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;").replace("'", "&apos;")
        fun col(n: Int): String { var x=n+1; var o=""; while(x>0){ val r=(x-1)%26; o=('A'.code+r).toChar()+o; x=(x-1)/26 }; return o }
        val enlacePorCelda = enlaces.associateBy { "${it.fila}:${it.columna}" }
        fun cell(c: String, row: Int, value: String) = "<c r=\"$c$row\" t=\"inlineStr\"><is><t>${esc(value)}</t></is></c>"
        val headers = listOf("Nombre","Sem","Req","NumTT","Ref1","Ref2","Obs","Estado","Ubicación","Img","Img2","Fecha","Id","Hora","Ruta","CU")
        val rows = StringBuilder("<row r=\"1\">")
        headers.forEachIndexed { i,h -> rows.append(cell(col(i),1,h)) }; rows.append("</row>")
        registros.forEachIndexed { i,r ->
            val row=i+2
            val fecha=r.fecha?.let { SimpleDateFormat("dd/MM/yyyy", Locale("es","MX")).format(Date(it)) }.orEmpty()
            val vals=listOf(r.nombre,r.semana,r.requisito,r.numTT,r.ref1,r.ref2,r.observaciones.orEmpty(),r.estado,r.ubicacion.orEmpty(),"","",fecha,r.id,r.hora.orEmpty(),r.ruta.orEmpty(),r.folioP.orEmpty())
            rows.append("<row r=\"$row\">")
            vals.forEachIndexed { c,v -> val link=enlacePorCelda["$row:$c"]; rows.append(cell(col(c),row,if(link!=null) "Ver imagen" else v)) }
            rows.append("</row>")
        }
        val linksXml=StringBuilder()
        val relsXml=StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">")
        enlaces.forEachIndexed { i,e -> val rid="rId${i+1}"; linksXml.append("<hyperlink ref=\"${col(e.columna)}${e.fila}\" r:id=\"$rid\"/>"); relsXml.append("<Relationship Id=\"$rid\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/hyperlink\" Target=\"${esc(e.url)}\" TargetMode=\"External\"/>") }
        relsXml.append("</Relationships>")
        val sheetRels=if(enlaces.isNotEmpty()) "<hyperlinks>$linksXml</hyperlinks>" else ""
        val sheet="<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheetData>$rows</sheetData>$sheetRels</worksheet>"
        val ct="<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\"><Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/><Default Extension=\"xml\" ContentType=\"application/xml\"/><Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/><Override PartName=\"/xl/worksheets/sheet1.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/></Types>"
        entry("[Content_Types].xml",ct)
        entry("_rels/.rels","<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>")
        entry("xl/workbook.xml","<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets><sheet name=\"Matriz Exportada\" sheetId=\"1\" r:id=\"rId1\"/></sheets></workbook>")
        entry("xl/_rels/workbook.xml.rels","<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\"><Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet1.xml\"/></Relationships>")
        entry("xl/worksheets/sheet1.xml",sheet)
        if(enlaces.isNotEmpty()) entry("xl/worksheets/_rels/sheet1.xml.rels",relsXml.toString())
    }}
    ResultadoExcel(archivo,totalFuentes,enlaces.size)
}