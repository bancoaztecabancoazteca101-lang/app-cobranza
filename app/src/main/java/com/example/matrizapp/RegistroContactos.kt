package com.example.matrizapp

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * Datos de contacto extra de un registro de Matriz (100% locales, no existen en el Sheet): segundo teléfono del titular,
 * teléfono fijo de casa y, por cada referencia, el nombre y la relación (texto libre: "Hermano", "Esposa"...).
 * La clave es el ID del registro de Matriz.
 */
@Entity(tableName = "registro_contactos_table")
data class RegistroContactosEntity(
    @PrimaryKey val id: String,
    val numTT2: String = "",
    val numCasa: String = "",
    val ref1Nombre: String = "", val ref1Relacion: String = "",
    val ref2Nombre: String = "", val ref2Relacion: String = "",
    val ref3Nombre: String = "", val ref3Relacion: String = "",
    val ref4Nombre: String = "", val ref4Relacion: String = ""
) {
    fun estaVacio(): Boolean = listOf(numTT2, numCasa, ref1Nombre, ref1Relacion, ref2Nombre, ref2Relacion, ref3Nombre, ref3Relacion, ref4Nombre, ref4Relacion).all { it.isBlank() }
    fun nombre(n: Int) = when (n) { 1 -> ref1Nombre; 2 -> ref2Nombre; 3 -> ref3Nombre; else -> ref4Nombre }
    fun relacion(n: Int) = when (n) { 1 -> ref1Relacion; 2 -> ref2Relacion; 3 -> ref3Relacion; else -> ref4Relacion }
}

@Dao
interface RegistroContactosDao {
    @Query("SELECT * FROM registro_contactos_table WHERE id = :id")
    fun observar(id: String): Flow<RegistroContactosEntity?>

    @Query("SELECT * FROM registro_contactos_table WHERE id = :id")
    suspend fun obtener(id: String): RegistroContactosEntity?

    @Query("SELECT * FROM registro_contactos_table")
    suspend fun obtenerTodos(): List<RegistroContactosEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun guardar(e: RegistroContactosEntity)

    @Query("DELETE FROM registro_contactos_table WHERE id = :id")
    suspend fun eliminar(id: String)
}

private val scopeContactos = CoroutineScope(SupervisorJob() + Dispatchers.IO)

/** Guarda los contactos extra del registro [idFinal]; si el ID cambió, borra la fila del ID anterior. Sobrevive al cierre del formulario. */
fun guardarContactosRegistro(dao: RegistroContactosDao, idAnterior: String?, idFinal: String, datos: RegistroContactosEntity) {
    scopeContactos.launch {
        if (!idAnterior.isNullOrBlank() && idAnterior != idFinal) dao.eliminar(idAnterior)
        if (datos.estaVacio()) dao.eliminar(idFinal) else dao.guardar(datos.copy(id = idFinal))
    }
}

/**
 * Sección de teléfonos y referencias de la tarjeta de detalle (Matriz, Filtro Fecha y Semana 6):
 * TT (1), TT (2), Casa (fijo, solo llamar) y cada referencia con su nombre, relación y número.
 */
@Composable
fun DetalleContactos(item: MatrizEntity) {
    val dao = (LocalContext.current.applicationContext as MainApplication).container.database.registroContactosDao()
    val flujo = remember(item.id) { dao.observar(item.id) }
    val extra by flujo.collectAsState(initial = null)
    val refs = listOf(1 to item.ref1, 2 to item.ref2, 3 to item.ref3, 4 to item.ref4)

    if (item.numTT.isNotBlank() || !extra?.numTT2.isNullOrBlank() || !extra?.numCasa.isNullOrBlank()) {
        Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.5f), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                Text("TELÉFONOS DEL TITULAR", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                ContactFieldRow("TT (1)", item.numTT)
                ContactFieldRow("TT (2)", extra?.numTT2)
                ContactFieldRow("Casa (fijo)", extra?.numCasa, soloLlamar = true)
            }
        }
    }
    if (refs.any { !it.second.isNullOrBlank() }) {
        Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.5f), shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text("REFERENCIAS", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                refs.forEach { (n, telefono) ->
                    if (telefono.isNullOrBlank()) return@forEach
                    val nombre = extra?.nombre(n).orEmpty()
                    val relacion = extra?.relacion(n).orEmpty()
                    if (nombre.isBlank() && relacion.isBlank()) {
                        ContactFieldRow("Ref $n", telefono)
                    } else {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(nombre.ifBlank { "Ref $n" }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                            if (relacion.isNotBlank()) Surface(color = Color(0xFFFFE9A8), shape = RoundedCornerShape(8.dp)) {
                                Text(relacion, modifier = Modifier.padding(horizontal = 9.dp, vertical = 3.dp), style = MaterialTheme.typography.labelMedium, color = Color(0xFF4A3500), fontWeight = FontWeight.SemiBold)
                            }
                        }
                        ContactFieldRow("", telefono, whatsAppNegocio = false)
                    }
                }
            }
        }
    }
}

/** Para pantallas que solo conocen el ID (Semana 6): busca el registro en Matriz y muestra su sección de contactos. */
@Composable
fun DetalleContactosPorId(id: String, alternativa: @Composable () -> Unit) {
    val dao = (LocalContext.current.applicationContext as MainApplication).container.database.matrizDao()
    val flujo = remember(id) { dao.observarPorId(id) }
    val registro by flujo.collectAsState(initial = null)
    registro?.let { DetalleContactos(it) } ?: alternativa()
}

/** Franja azul con el día de pago, arriba en las tarjetas de detalle. No ocupa espacio si el registro no lo tiene. */
@Composable
fun DiaPagoBanda(diaPago: String?) {
    if (diaPago.isNullOrBlank()) return
    Surface(color = MaterialTheme.colorScheme.primary, shape = RoundedCornerShape(12.dp), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text("Día de pago", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onPrimary)
            Text(diaPago, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onPrimary, fontWeight = FontWeight.Bold)
        }
    }
}
