package com.example.matrizapp

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun MatrizScreen(viewModel: MatrizViewModel, searchQuery: String = "", filtro: (MatrizEntity) -> Boolean = { true }, initialOpenId: String? = null, onInitialOpenConsumed: () -> Unit = {}) {
    val context = LocalContext.current
    val allItems by viewModel.matrizList.collectAsState()
    val deleteInProgress by viewModel.deleteInProgress.collectAsState()
    var itemToEdit by remember { mutableStateOf<MatrizEntity?>(null) }
    var itemToView by remember { mutableStateOf<MatrizEntity?>(null) }
    var showCreateDialog by remember { mutableStateOf(false) }
    var itemToDelete by remember { mutableStateOf<MatrizEntity?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val buscados = rememberItemsFiltrados(allItems, searchQuery) { listOf(it.nombre, it.numTT, it.ref1, it.ref2, it.observaciones, it.estado) }
    val items = remember(buscados, filtro) { buscados.filter(filtro) }
    // Abrir directo un registro (desde el Mapa): espera a que la lista cargue y luego lo abre una sola vez.
    LaunchedEffect(initialOpenId, allItems) {
        val id = initialOpenId ?: return@LaunchedEffect
        allItems.firstOrNull { it.id == id }?.let { itemToView = it }
        onInitialOpenConsumed()
    }
    Box(Modifier.fillMaxSize()) {
        Column {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(items, key = { it.id }) { item ->
                    MatrizItemCard(item, viewModel.driveHelper, onCardClick = { itemToView = item }, onDeleteClick = { itemToDelete = item })
                }
            }
        }
        FloatingActionButton(onClick = { showCreateDialog = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
            Icon(Icons.Default.Add, contentDescription = "Nuevo registro")
        }
        SnackbarHost(hostState = snackbarHostState, modifier = Modifier.align(Alignment.BottomCenter))
    }
    itemToView?.let { item ->
        MatrizDetailDialog(item, viewModel.driveHelper, onDismiss = { itemToView = null }, onEditClick = { itemToEdit = item; itemToView = null },
            onAbrirRegistro = { id -> allItems.firstOrNull { it.id == id }?.let { itemToView = it } })
    }
    itemToEdit?.let { item ->
        MatrizFullFormDialog(item, viewModel, onDismiss = { itemToEdit = null }, onAbrirRegistro = { id -> allItems.firstOrNull { it.id == id }?.let { itemToEdit = null; itemToView = it } }, onSave = { idEditado, nombre, semana, requisito, numTT, ref1, ref2, observaciones, estado, ubicacion, fecha, hora, ruta, folioP, descuentoPago, descuentoAhorro, ref3, ref4, diaPago, domicilioLaboral, diasAtraso, diasApertura ->
            viewModel.cambiarIdYGuardar(item.id, idEditado, nombre, semana, requisito, numTT, ref1, ref2, observaciones, estado, ubicacion, fecha, hora, ruta, folioP, descuentoPago, descuentoAhorro, ref3, ref4, diaPago, domicilioLaboral, diasAtraso, diasApertura) { exito, error ->
                if (!exito) Toast.makeText(context, error ?: "No se pudo guardar", Toast.LENGTH_LONG).show()
            }
            itemToEdit = null
        })
    }
    if (showCreateDialog) {
        MatrizFullFormDialog(
            item = null,
            viewModel = viewModel,
            onDismiss = { showCreateDialog = false },
            onAbrirRegistro = { id -> allItems.firstOrNull { it.id == id }?.let { showCreateDialog = false; itemToView = it } },
            onSave = { idEditado, nombre, semana, requisito, numTT, ref1, ref2, observaciones, estado, ubicacion, fecha, hora, ruta, folioP, descuentoPago, descuentoAhorro, ref3, ref4, diaPago, domicilioLaboral, diasAtraso, diasApertura ->
                viewModel.crearRegistro(idEditado, nombre, semana, requisito, numTT, ref1, ref2, observaciones, estado, ubicacion, fecha, hora, ruta, folioP, descuentoPago, descuentoAhorro, ref3, ref4, diaPago, domicilioLaboral, diasAtraso, diasApertura) { creado ->
                    itemToView = creado
                }
                showCreateDialog = false
            }
        )
    }
    itemToDelete?.let { item ->
        AlertDialog(
            onDismissRequest = { if (!deleteInProgress) itemToDelete = null },
            title = { Text("Eliminar registro") },
            text = { Text("¿Seguro que quieres eliminar a \"${item.nombre}\"? Esta acción borra el registro tanto en la app como en la hoja de Google Sheets y no se puede deshacer.") },
            confirmButton = {
                Button(
                    onClick = {
                        viewModel.eliminarRegistro(item.id) { exito, error ->
                            itemToDelete = null
                            scope.launch {
                                snackbarHostState.showSnackbar(
                                    if (exito) "Registro eliminado" else "No se pudo eliminar: ${error ?: "sin conexión"}"
                                )
                            }
                        }
                    },
                    enabled = !deleteInProgress,
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.error)
                ) {
                    Text(if (deleteInProgress) "Eliminando…" else "Eliminar")
                }
            },
            dismissButton = {
                TextButton(onClick = { itemToDelete = null }, enabled = !deleteInProgress) { Text("Cancelar") }
            }
        )
    }
}

fun estaEnSemanaActual(fechaMillis: Long?): Boolean {
    if (fechaMillis == null) return false
    val fecha = java.time.Instant.ofEpochMilli(fechaMillis).atZone(java.time.ZoneId.systemDefault()).toLocalDate()
    val hoy = java.time.LocalDate.now()
    val inicio = hoy.with(java.time.DayOfWeek.MONDAY)
    return !fecha.isBefore(inicio) && !fecha.isAfter(inicio.plusDays(6))
}

fun esPaseDeLaSemanaActual(item: MatrizEntity): Boolean = tieneEstado(item.estado, "PASE") && estaEnSemanaActual(item.fecha)

fun formatearMontoMatriz(req: String): String {
    val limpio = req.replace("[^0-9.]".toRegex(), "")
    val numero = limpio.toDoubleOrNull() ?: return req
    val f = java.text.NumberFormat.getNumberInstance(Locale("es", "MX")).apply { maximumFractionDigits = 0 }
    return "$" + f.format(numero)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatrizDetailDialog(
    item: MatrizEntity, driveHelper: DriveHelper, onDismiss: () -> Unit, onEditClick: (() -> Unit)?,
    // Si viene, se muestra el botón "Ruta en Maps" (lo usa Ruta IA para navegar a la parada).
    onRutaClick: (() -> Unit)? = null,
    // Si viene, el aviso de registros cercanos (<10 m) deja abrir ese registro en Matriz.
    onAbrirRegistro: ((String) -> Unit)? = null
) {
    val clipboard = androidx.compose.ui.platform.LocalClipboardManager.current
    val context = LocalContext.current
    var showPaymentChannels by remember(item.id) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    DetalleRegistroPantalla(
        nombre = item.nombre,
        onDismiss = onDismiss,
        onImprimir = { showPaymentChannels = true },
        onCopiarNombre = {
            clipboard.setText(androidx.compose.ui.text.AnnotatedString(item.nombre))
            Toast.makeText(context, "Nombre copiado", Toast.LENGTH_SHORT).show()
        },
        barraInferior = {
            IconButton(onClick = { scope.launch { compartirMatrizPorWhatsApp(context, item) } }) {
                Icon(Icons.Default.Share, contentDescription = "Compartir por WhatsApp", tint = Color(0xFF25D366))
            }
            Spacer(Modifier.weight(1f))
            if (onRutaClick != null) {
                Button(onClick = onRutaClick, contentPadding = PaddingValues(horizontal = 12.dp), modifier = Modifier.height(40.dp)) {
                    Icon(Icons.Default.Directions, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Ruta")
                }
            }
            if (onEditClick != null) {
                Button(onClick = onEditClick, contentPadding = PaddingValues(horizontal = 14.dp), modifier = Modifier.height(40.dp)) {
                    Icon(Icons.Default.Edit, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("Editar")
                }
            }
            TextButton(onClick = onDismiss) { Text("Cerrar") }
        }
    ) {
        CabeceraRegistro(item, driveHelper)
        AvisoMismaUbicacion(rememberCoincidenciasUbicacion(item.ubicacion, item.id), onAbrirRegistro)
        AvisoNumerosRepetidos(rememberCoincidenciasNumeros(item.numTT, item.ref1, item.ref2, item.ref3, item.ref4, item.id), onAbrirRegistro)
        DetalleContactos(item)
        // Fecha, hora, ruta y CU en una sola línea (se parte en dos si no cabe).
        val datos = listOfNotNull(
            item.fecha?.let { "Fecha: " + SimpleDateFormat("dd/MM/yyyy", Locale.getDefault()).format(Date(it)) },
            item.hora?.takeIf { it.isNotBlank() }?.let { "Hora: $it" },
            item.ruta?.takeIf { it.isNotBlank() }?.let { "Ruta: $it" },
            item.folioP?.takeIf { it.isNotBlank() }?.let { "CU: $it" }
        )
        if (datos.isNotEmpty()) Text(datos.joinToString("  ·  "), style = MaterialTheme.typography.bodySmall)
        val descP = item.descuentoPago?.trim()?.removePrefix("$")?.trim().orEmpty()
        val descA = item.descuentoAhorro?.trim()?.removePrefix("$")?.trim().orEmpty()
        if (descP.isNotBlank() || descA.isNotBlank()) {
            Surface(
                color = ClayGreenContainer,
                shape = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = buildString {
                        append("Oferta descuento hoy: ")
                        if (descP.isNotBlank()) append("paga \$$descP")
                        if (descP.isNotBlank() && descA.isNotBlank()) append(" · ")
                        if (descA.isNotBlank()) append("ahorra \$$descA")
                    },
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }
        ColoniaLabel(ubicacion = item.ubicacion, style = MaterialTheme.typography.bodySmall, compacto = true)
        if (!item.observaciones.isNullOrBlank()) Text("Observaciones: ${item.observaciones}", style = MaterialTheme.typography.bodySmall)
        if (!item.ubicacion.isNullOrBlank() && item.ubicacion != "N/A") ContactActionsRow(numTT = null, ubicacion = item.ubicacion)
    }
    if (showPaymentChannels) PaymentChannelsDialog(customerName = item.nombre, ubicacion = item.ubicacion, onDismiss = { showPaymentChannels = false })
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MatrizItemCard(
    item: MatrizEntity,
    driveHelper: DriveHelper,
    onCardClick: () -> Unit,
    onDeleteClick: () -> Unit = {},
    contiene: String? = null,
    capitales: String? = null,
    resaltarPagado: Boolean = false,
    onEditClick: (() -> Unit)? = null
) {
    val pagado = resaltarPagado && esPagado(item.estado)
    Card(
        onClick = onCardClick,
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (pagado) ClayGreenContainer else MaterialTheme.colorScheme.surface
        )
    ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
            PortadaThumbnail(item.imagenUrl, driveHelper, size = 64.dp)
            Column(Modifier.weight(1f)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
                    Text(item.nombre, style = MaterialTheme.typography.titleSmall, maxLines = 2, modifier = Modifier.weight(1f))
                    StatusBadge(item.estado)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (!item.folioP.isNullOrBlank()) Text("CU: ${item.folioP}", style = MaterialTheme.typography.bodySmall, color = Color.Gray, maxLines = 1, modifier = Modifier.weight(1f, fill = false))
                    if (!item.diaPago.isNullOrBlank()) Text("Pago: ${item.diaPago}", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, maxLines = 1)
                }
                ColoniaLabel(item.ubicacion, compacto = true)
                if (!contiene.isNullOrBlank() || !capitales.isNullOrBlank()) {
                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (!contiene.isNullOrBlank()) Text("Contiene: ${formatearMontoMatriz(contiene)}", style = MaterialTheme.typography.bodySmall)
                        if (!capitales.isNullOrBlank()) Text("Capitales: ${formatearMontoMatriz(capitales)}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) { ContactActionsRow(numTT = item.numTT, ref1 = item.ref1, ubicacion = item.ubicacion) }
                    if (item.isDirty) Icon(Icons.Default.CloudUpload, contentDescription = null, tint = Color.Red, modifier = Modifier.size(16.dp))
                    if (onEditClick != null) IconButton(onClick = onEditClick, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Edit, contentDescription = "Editar registro", modifier = Modifier.size(20.dp)) }
                    IconButton(onClick = onDeleteClick, modifier = Modifier.size(30.dp)) { Icon(Icons.Default.Delete, contentDescription = "Eliminar registro", tint = Color.Gray, modifier = Modifier.size(20.dp)) }
                }
            }
        }
    }
}