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
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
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

    Column(
        modifier = Modifier
            .fillMaxSize()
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
                        "Cuenta destino: ${cuentaGoogle!!.email} · Etiqueta: ${ContactosGoogleSync.NOMBRE_GRUPO_MATRIZ}"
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
                    text = "Nomenclatura: Tt1/NOMBRE · Tt2/NOMBRE · Casa/NOMBRE · Ref1/NOMBRE a Ref4/NOMBRE (sin duplicar números repetidos y sin tocar contactos personales).",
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

        // 2. Progreso en vivo si está sincronizando
        if (estado.enCurso) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = ClayGreenContainer)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "Sincronizando: ${estado.origen}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold
                    )
                    if (estado.total > 0) {
                        LinearProgressIndicator(
                            progress = (estado.procesados.toFloat() / estado.total.toFloat()).coerceIn(0f, 1f),
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text(
                            text = "${estado.procesados} de ${estado.total} cliente(s) procesados…",
                            style = MaterialTheme.typography.bodySmall
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        Text("Leyendo contactos de Google…", style = MaterialTheme.typography.bodySmall)
                    }
                    OutlinedButton(
                        onClick = { ContactosGoogleSync.cancelarManual() },
                        modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.outlinedButtonColors(contentColor = ClayRedText)
                    ) {
                        Text("Detener")
                    }
                }
            }
        }

        // 3. Automático: registros del día (2 opciones independientes)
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
                        Text("Si cambió el nombre o algún teléfono de un cliente de hoy, actualiza su contacto en Google.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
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

        // 4. Interruptor general para toda la Matriz (modo manual sin pisarse con automático)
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
                                "Activo: automático del día en pausa. Puedes sincronizar toda la cartera sin choque."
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
                            "También actualizar contactos existentes (si cambió nombre o número)",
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
                        Text("Sincronizar toda la Matriz (${todos.size})")
                    }
                }
            }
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
