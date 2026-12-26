package com.example.matrizapp

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Contacts
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ContactosGoogleScreen(matrizViewModel: MatrizViewModel) {
    val context = LocalContext.current
    val todos by matrizViewModel.matrizList.collectAsState()
    val estado by ContactosGoogleSync.estado.collectAsState()

    var permisosOk by remember { mutableStateOf(ContactosGoogleSync.tienePermisos(context)) }
    var cuentaGoogle by remember { mutableStateOf(ContactosGoogleSync.detectarCuentaGoogle(context)) }

    var autoNuevosHoy by remember { mutableStateOf(ContactosGooglePrefs.autoNuevosHoy(context)) }
    var autoActualizarHoy by remember { mutableStateOf(ContactosGooglePrefs.autoActualizarHoy(context)) }
    var modoGeneralMatriz by remember { mutableStateOf(ContactosGooglePrefs.modoGeneralMatriz(context)) }
    var generalActualizar by remember { mutableStateOf(ContactosGooglePrefs.generalActualizarExistentes(context)) }

    val totalHoy = remember(todos) {
        val inicio = inicioDelDia()
        val fin = inicio + 24L * 60 * 60 * 1000L
        todos.count { val f = it.fecha; f != null && f >= inicio && f < fin }
    }

    LaunchedEffect(Unit) {
        ContactosGoogleSync.inicializarEstado(context)
        permisosOk = ContactosGoogleSync.tienePermisos(context)
        cuentaGoogle = ContactosGoogleSync.detectarCuentaGoogle(context)
    }

    val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
            if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                permisosOk = ContactosGoogleSync.tienePermisos(context)
                cuentaGoogle = ContactosGoogleSync.detectarCuentaGoogle(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val permisoLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        permisosOk = ContactosGoogleSync.tienePermisos(context)
        cuentaGoogle = ContactosGoogleSync.detectarCuentaGoogle(context)
    }

    fun pedirPermisos() {
        permisoLauncher.launch(
            arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS)
        )
    }

    val formatoFecha = remember { SimpleDateFormat("dd/MM/yyyy HH:mm", Locale("es", "MX")) }

    Column(modifier = Modifier.fillMaxSize()) {
        // Barra de progreso FIJA arriba: siempre visible sin importar cuánto haya bajado la pantalla.
        if (estado.enCurso) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                colors = CardDefaults.cardColors(containerColor = ClayGreenContainer)
            ) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "Sincronizando: ${estado.origen}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedButton(
                            onClick = { ContactosGoogleSync.cancelarManual(context) },
                            colors = ButtonDefaults.outlinedButtonColors(contentColor = ClayRedText)
                        ) {
                            Text("Detener")
                        }
                    }
                    if (estado.total > 0) {
                        LinearProgressIndicator(
                            progress = (estado.procesados.toFloat() / estado.total.toFloat()).coerceIn(0f, 1f),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "${estado.procesados} de ${estado.total} clientes · Creados: ${estado.creados} · Act.: ${estado.actualizados} · Al día: ${estado.sinCambios}" +
                                if (estado.errores > 0) " · Err: ${estado.errores}" else "",
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text("Leyendo contactos de la cuenta de Google…", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. Estado de cuenta Google y permisos
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (permisosOk && cuentaGoogle != null) ClayBlueContainer else ClayYellowContainer
                )
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (permisosOk && cuentaGoogle != null) Icons.Default.Contacts else Icons.Default.Warning,
                            contentDescription = null,
                            tint = if (permisosOk && cuentaGoogle != null) ClayPrimary else Color(0xFFB26A00)
                        )
                        Spacer(Modifier.width(8.dp))
                        Text("Contactos de Google (directo)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = if (cuentaGoogle != null)
                            "Cuenta destino: ${cuentaGoogle!!.email} (lista general, sin etiquetas)"
                        else
                            "No se detectó una cuenta de Google activa.",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = "Registros en Matriz: ${todos.size} total · $totalHoy de hoy",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "Nomenclatura: Tt1/NOMBRE · Tt2/NOMBRE · Casa/NOMBRE · Ref1/NOMBRE a Ref4/NOMBRE. Actualiza contactos existentes en Google tal cual están en la app.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (!permisosOk) {
                        Spacer(Modifier.height(4.dp))
                        Button(onClick = { pedirPermisos() }, modifier = Modifier.fillMaxWidth()) {
                            Text("Conceder permiso de Contactos")
                        }
                    }
                }
            }

            // 2. Automático: registros del día (2 opciones independientes)
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (!modoGeneralMatriz && (autoNuevosHoy || autoActualizarHoy)) ClayBlueContainer else ClayNeutralContainer
                )
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        "Automático — Registros del día",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        if (modoGeneralMatriz)
                            "En pausa mientras el interruptor general (Toda la Matriz) está encendido, para que nunca se pisen automático y manual."
                        else
                            "Se ejecuta solo al guardar/editar un cliente o al sincronizar Matriz. Solo procesa registros con fecha de hoy.",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (modoGeneralMatriz) Color(0xFFB26A00) else MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("1. Guardar registros nuevos del día", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text("Crea los contactos de clientes nuevos de hoy que aún no existen.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = autoNuevosHoy,
                            enabled = !modoGeneralMatriz,
                            onCheckedChange = { checked ->
                                if (checked && !permisosOk) pedirPermisos()
                                autoNuevosHoy = checked
                                ContactosGooglePrefs.setAutoNuevosHoy(context, checked)
                                if (checked && !modoGeneralMatriz && permisosOk) {
                                    ContactosGoogleSync.dispararAutomaticoSiAplica(context)
                                }
                            }
                        )
                    }

                    Divider()

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text("2. Actualizar existentes del día", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                            Text("Actualiza los contactos de hoy en Google tal cual están en la app.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        Switch(
                            checked = autoActualizarHoy,
                            enabled = !modoGeneralMatriz,
                            onCheckedChange = { checked ->
                                if (checked && !permisosOk) pedirPermisos()
                                autoActualizarHoy = checked
                                ContactosGooglePrefs.setAutoActualizarHoy(context, checked)
                                if (checked && !modoGeneralMatriz && permisosOk) {
                                    ContactosGoogleSync.dispararAutomaticoSiAplica(context)
                                }
                            }
                        )
                    }

                    OutlinedButton(
                        modifier = Modifier.fillMaxWidth(),
                        enabled = !estado.enCurso && permisosOk && !modoGeneralMatriz && (autoNuevosHoy || autoActualizarHoy),
                        onClick = {
                            ContactosGoogleSync.ejecutarManual(
                                context = context,
                                soloHoy = true,
                                crearNuevos = autoNuevosHoy,
                                actualizarExistentes = autoActualizarHoy,
                                origen = "Manual (hoy)"
                            )
                        }
                    ) {
                        Icon(Icons.Default.Sync, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("Ejecutar ahora para los de hoy ($totalHoy)")
                    }
                }
            }

            // 3. Interruptor general para toda la Matriz (modo manual sin pisarse con automático)
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(
                    containerColor = if (modoGeneralMatriz) ClayBlueContainer else ClayNeutralContainer
                )
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f).padding(end = 8.dp)) {
                            Text(
                                "Interruptor general — Toda la Matriz",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                if (modoGeneralMatriz)
                                    "Activo: automático del día en pausa. Puedes sincronizar toda la cartera sin choque (sigue corriendo aunque apagues la pantalla)."
                                else
                                    "Apagado: préndelo cuando quieras sincronizar manualmente toda la Matriz sin que el automático interfiera.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Switch(
                            checked = modoGeneralMatriz,
                            enabled = !estado.enCurso,
                            onCheckedChange = { checked ->
                                if (checked && !permisosOk) pedirPermisos()
                                modoGeneralMatriz = checked
                                ContactosGooglePrefs.setModoGeneralMatriz(context, checked)
                            }
                        )
                    }

                    if (modoGeneralMatriz) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = generalActualizar,
                                enabled = !estado.enCurso,
                                onCheckedChange = { checked ->
                                    generalActualizar = checked
                                    ContactosGooglePrefs.setGeneralActualizarExistentes(context, checked)
                                }
                            )
                            Text(
                                "Actualizar también contactos existentes tal cual están en la app",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !estado.enCurso && permisosOk && cuentaGoogle != null,
                            onClick = {
                                ContactosGoogleSync.ejecutarManual(
                                    context = context,
                                    soloHoy = false,
                                    crearNuevos = true,
                                    actualizarExistentes = generalActualizar,
                                    origen = "Manual (Toda Matriz)"
                                )
                            }
                        ) {
                            Icon(Icons.Default.Contacts, contentDescription = null)
                            Spacer(Modifier.width(8.dp))
                            Text(
                                if (estado.enCurso) "Sincronizando (${estado.procesados}/${estado.total})…"
                                else "Sincronizar toda la Matriz (${todos.size})"
                            )
                        }
                    }
                }
            }

            // 4. Probar 1 cliente (diagnóstico exacto de Tt1, Tt2, Casa y Ref1..Ref4)
            val scopePrueba = rememberCoroutineScope()
            var filtroPrueba by remember { mutableStateOf("") }
            var probandoCliente by remember { mutableStateOf(false) }
            var resultadoPrueba by remember { mutableStateOf<String?>(null) }
            val coincidenciasPrueba = remember(todos, filtroPrueba) {
                val q = normalizarBusqueda(filtroPrueba.trim())
                if (q.length < 2) emptyList()
                else todos.filter {
                    normalizarBusqueda(it.nombre).contains(q) || it.id.equals(q, ignoreCase = true)
                }.sortedByDescending { it.fecha ?: 0L }.take(5)
            }
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = ClayNeutralContainer)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Probar 1 cliente (Tt1, Tt2, Casa, Ref1–Ref4)", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    Text(
                        "Escribe parte del nombre o el ID del cliente para sincronizar solo ese registro y ver exactamente qué pasó con cada número.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    OutlinedTextField(
                        value = filtroPrueba,
                        onValueChange = { filtroPrueba = it },
                        label = { Text("Nombre o ID (ej. PRUEBA o 0b5f9e23)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    coincidenciasPrueba.forEach { cliente ->
                        OutlinedButton(
                            modifier = Modifier.fillMaxWidth(),
                            enabled = !estado.enCurso && !probandoCliente && permisosOk && cuentaGoogle != null,
                            onClick = {
                                probandoCliente = true
                                scopePrueba.launch {
                                    resultadoPrueba = ContactosGoogleSync.probarCliente(context, cliente.id)
                                    probandoCliente = false
                                }
                            }
                        ) {
                            Text("Probar: ${cliente.nombre} (${cliente.id})")
                        }
                    }
                    if (probandoCliente) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
            }

            resultadoPrueba?.let { detalle ->
                AlertDialog(
                    onDismissRequest = { resultadoPrueba = null },
                    title = { Text("Resultado por número") },
                    text = {
                        Column(Modifier.verticalScroll(rememberScrollState())) {
                            Text(detalle, style = MaterialTheme.typography.bodySmall)
                        }
                    },
                    confirmButton = {
                        TextButton(onClick = { resultadoPrueba = null }) { Text("Cerrar") }
                    }
                )
            }

            // 5. Último resultado o error
            estado.ultimoError?.let { err ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = ClayRedContainer)
                ) {
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = ClayRedText,
                        modifier = Modifier.padding(14.dp)
                    )
                }
            }

            estado.ultimoResumen?.let { resumen ->
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = ClayNeutralContainer)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Default.CheckCircle, contentDescription = null, tint = ClayGreenSuccess)
                            Spacer(Modifier.width(8.dp))
                            Text("Última sincronización", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                        }
                        if (estado.ultimaFechaMs > 0L) {
                            Text(
                                text = formatoFecha.format(Date(estado.ultimaFechaMs)),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Text(resumen, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }
}
