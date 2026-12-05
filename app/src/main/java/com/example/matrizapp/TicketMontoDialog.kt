package com.example.matrizapp

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp

/** Ticket cuyo monto no se pudo leer con el OCR: se pide a mano para que SIEMPRE quede contado. */
class TicketPendiente(val datos: DatosTicketOcr, val candidatos: List<Double>)

/** Montos que parecen dinero en el texto leído del ticket (con centavos o con $), de mayor a menor. */
fun candidatosDeMonto(texto: String): List<Double> =
    Regex("""\$?\s*([0-9]{1,3}(?:,[0-9]{3})*(?:\.[0-9]{2})|[0-9]+\.[0-9]{2})""").findAll(texto)
        .mapNotNull { it.groupValues[1].replace(",", "").toDoubleOrNull() }
        .filter { it > 0.0 }
        .distinct().sortedDescending().take(6).toList()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TicketMontoDialog(pendiente: TicketPendiente, onConfirmar: (Double, String) -> Unit, onCancelar: () -> Unit) {
    val context = LocalContext.current
    var texto by remember { mutableStateOf(pendiente.datos.monto?.let { "%.2f".format(java.util.Locale.US, it) }.orEmpty()) }
    var nombre by remember { mutableStateOf(pendiente.datos.nombre.orEmpty()) }
    var verTexto by remember { mutableStateOf(false) }
    val monto = texto.toDoubleOrNull()?.takeIf { it > 0.0 }
    val leyoMonto = pendiente.datos.monto != null
    AlertDialog(
        onDismissRequest = onCancelar,
        title = { Text(if (leyoMonto) "Confirma el ticket" else "No pude leer el monto del ticket") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (leyoMonto) "Revisa que el monto y el nombre estén bien; si no, corrígelos. Se sumará en TICKETS y en el TOTAL." else "Escribe cuánto pagó y se sumará en TICKETS y en el TOTAL.", style = MaterialTheme.typography.bodySmall)
                OutlinedTextField(value = nombre, onValueChange = { nombre = it }, label = { Text("Cliente (como salió en el ticket)") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    value = texto,
                    onValueChange = { input -> texto = input.filter { it.isDigit() || it == '.' } },
                    label = { Text("Monto pagado") },
                    leadingIcon = { Text("$") },
                    visualTransformation = MontoVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                if (pendiente.candidatos.isNotEmpty()) {
                    Text("Montos que vi en el ticket (toca uno):", style = MaterialTheme.typography.labelMedium)
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        pendiente.candidatos.take(3).forEach { c ->
                            AssistChip(onClick = { texto = "%.2f".format(java.util.Locale.US, c) }, label = { Text("$" + "%,.2f".format(java.util.Locale.US, c)) })
                        }
                    }
                    if (pendiente.candidatos.size > 3) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        pendiente.candidatos.drop(3).forEach { c ->
                            AssistChip(onClick = { texto = "%.2f".format(java.util.Locale.US, c) }, label = { Text("$" + "%,.2f".format(java.util.Locale.US, c)) })
                        }
                    }
                }
                TextButton(onClick = { verTexto = !verTexto }) { Text(if (verTexto) "Ocultar texto leído" else "Ver texto leído") }
                if (verTexto) {
                    Text(pendiente.datos.textoCompleto.ifBlank { "(el OCR no leyó texto)" }, style = MaterialTheme.typography.bodySmall, modifier = Modifier.heightIn(max = 200.dp).verticalScroll(rememberScrollState()))
                    TextButton(onClick = {
                        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        cm.setPrimaryClip(ClipData.newPlainText("ticket", pendiente.datos.textoCompleto))
                        Toast.makeText(context, "Texto copiado", Toast.LENGTH_SHORT).show()
                    }) { Text("Copiar texto del ticket") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { monto?.let { onConfirmar(it, nombre) } }, enabled = monto != null) { Text("Sumar ticket") } },
        dismissButton = { TextButton(onClick = onCancelar) { Text("Cancelar") } }
    )
}
