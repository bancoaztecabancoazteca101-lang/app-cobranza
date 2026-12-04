package com.example.matrizapp

import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext

/**
 * Menú de status con selección de HASTA [MAX_ESTADOS] opciones (se quedan marcadas con palomita; el menú no se cierra al
 * elegir). El valor se guarda en un solo texto: "Plan + Mal Zonificada" (ver [unirEstados] / [estadosDe]).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SelectorEstados(
    valor: String,
    opciones: List<String>,
    etiqueta: String = "Status",
    sinDefinir: String = "(Sin status)",
    onCambio: (String) -> Unit
) {
    val context = LocalContext.current
    var abierto by remember { mutableStateOf(false) }
    val seleccion = estadosDe(valor)
    ExposedDropdownMenuBox(expanded = abierto, onExpandedChange = { abierto = it }) {
        OutlinedTextField(
            value = valor, onValueChange = {}, readOnly = true,
            label = { Text("$etiqueta (hasta $MAX_ESTADOS)") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = abierto) },
            modifier = Modifier.fillMaxWidth().menuAnchor()
        )
        ExposedDropdownMenu(expanded = abierto, onDismissRequest = { abierto = false }) {
            DropdownMenuItem(text = { Text(sinDefinir) }, onClick = { onCambio(""); abierto = false })
            opciones.forEach { opcion ->
                val marcado = seleccion.any { it.equals(opcion, ignoreCase = true) }
                DropdownMenuItem(
                    text = { Text(opcion) },
                    leadingIcon = { Checkbox(checked = marcado, onCheckedChange = null) },
                    onClick = {
                        when {
                            marcado -> onCambio(unirEstados(seleccion.filterNot { it.equals(opcion, ignoreCase = true) }))
                            seleccion.size >= MAX_ESTADOS ->
                                Toast.makeText(context, "Máximo $MAX_ESTADOS status por registro. Quita uno primero.", Toast.LENGTH_SHORT).show()
                            else -> onCambio(unirEstados(seleccion + opcion))
                        }
                    }
                )
            }
        }
    }
}
