package com.example.matrizapp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Print
import androidx.compose.material3.Divider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties

/**
 * Tarjeta de detalle de un registro en PANTALLA COMPLETA: barra de arriba (nombre, imprimir y copiar), contenido que se
 * desplaza y barra de abajo FIJA con los botones, para que ninguno se quede fuera de la pantalla aunque el contenido sea largo.
 */
@Composable
fun DetalleRegistroPantalla(
    nombre: String,
    onDismiss: () -> Unit,
    onImprimir: () -> Unit,
    onCopiarNombre: () -> Unit,
    barraInferior: @Composable RowScope.() -> Unit,
    contenido: @Composable ColumnScope.() -> Unit
) {
    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(nombre, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    IconButton(onClick = onImprimir) { Icon(Icons.Default.Print, contentDescription = "Imprimir lugares de pago") }
                    IconButton(onClick = onCopiarNombre) { Icon(Icons.Default.ContentCopy, contentDescription = "Copiar nombre") }
                }
                Column(
                    Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    content = contenido
                )
                Divider()
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    content = barraInferior
                )
            }
        }
    }
}

/** Encabezado compacto: foto chica (al tocarla se ve en grande), ID, status, Sem · Req y la franja de día de pago. */
@Composable
fun CabeceraRegistro(item: MatrizEntity, driveHelper: DriveHelper, estadoMostrado: String = item.estado) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.Top) {
        PortadaThumbnail(rawImageUrl = item.imagenUrl, driveHelper = driveHelper, size = 76.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("ID: ${item.id}", style = MaterialTheme.typography.labelSmall, color = Color.Gray, modifier = Modifier.weight(1f, fill = false))
                StatusLinea(estadoMostrado, conEtiqueta = false)
            }
            Text("Sem: ${item.semana}  ·  Req: ${formatearMontoMatriz(item.requisito)}", style = MaterialTheme.typography.bodyMedium)
            DiaPagoBanda(item.diaPago)
        }
    }
}
