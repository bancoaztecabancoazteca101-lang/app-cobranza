package com.example.matrizapp
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Un renglón de la tabla fotografiada (CU, NAME, ..., CAPITAL): su texto completo y el capital leído. */
data class FilaCapitalFoto(val cuClave: String?, val texto: String, val capital: Long, val pago: Long? = null)

/** Un cambio propuesto: el capital que trae la foto para un registro de Semana 6. */
data class CambioCapital(
    val item: Sem6Item, val nuevoCapital: String, val capitalActual: String, val porCu: Boolean,
    /** Pago de la foto (columna "Pago"): va al campo Abono. null = la tabla no trae esa columna (no se toca el Abono). */
    val nuevoPago: String? = null, val pagoActual: String = ""
) {
    val cambiaCapital: Boolean get() = capitalActual.replace(Regex("[^0-9.]"), "").toDoubleOrNull()?.toLong() != nuevoCapital.toLongOrNull()
    val cambiaPago: Boolean get() = nuevoPago != null && pagoActual.replace(Regex("[^0-9.]"), "").toDoubleOrNull()?.toLong() != nuevoPago.toLongOrNull()
    val cambia: Boolean get() = cambiaCapital || cambiaPago
}

/** Un monto "$1,500" leído en un renglón y la posición (izquierda) donde empieza. */
private data class MontoPos(val valor: Long, val izq: Float)

private fun montosDeLinea(l: com.google.mlkit.vision.text.Text.Line): List<MontoPos> {
    val texto = l.text
    val caja = l.boundingBox ?: return emptyList()
    return patronMonto.findAll(texto).mapNotNull { m ->
        val v = m.groupValues[1].replace(",", "").toLongOrNull() ?: return@mapNotNull null
        // Una línea de ML Kit puede traer "$89,279 $0" junta: la posición de cada monto se estima dentro de la línea.
        MontoPos(v, caja.left + caja.width() * (m.range.first.toFloat() / texto.length.coerceAtLeast(1)))
    }.toList()
}

private val patronCuTabla = Regex("""\b\d{1,2}\s?[-_]\s?\d{1,2}\s?[-_]\s?\d{1,5}\s?[-_]\s?\d{3,8}\b""")
private val patronMonto = Regex("""\$\s?(\d{1,3}(?:,\d{3})+|\d+)""")

/** "01-01-06142-24483" y "1-1-6142-24483" (o con guiones bajos) dan la misma clave. */
fun claveCu(cu: String): String =
    cu.split(Regex("[-_\\s]+")).filter { it.isNotBlank() }.joinToString("-") { it.trimStart('0').ifEmpty { "0" } }

/** Lee con OCR una foto/captura de la tabla de cartera y regresa, por renglón, su CU y el monto de la
 * columna más a la derecha (CAPITAL). Los renglones se arman por altura (Y) de cada línea que detecta
 * ML Kit, porque el OCR no entiende tablas. */
suspend fun leerCapitalesDeFoto(context: Context, uri: Uri): List<FilaCapitalFoto> = suspendCancellableCoroutine { cont ->
    try {
        // La letra de una tabla fotografiada es chica: se escala x2 (máx. 4000 px) para que el OCR la lea mejor.
        val original = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
        if (original == null) { cont.resume(emptyList()); return@suspendCancellableCoroutine }
        val escala = minOf(2f, 4000f / maxOf(original.width, original.height)).coerceAtLeast(1f)
        val bmp: Bitmap = if (escala > 1.1f) Bitmap.createScaledBitmap(original, (original.width * escala).toInt(), (original.height * escala).toInt(), true) else original
        val image = com.google.mlkit.vision.common.InputImage.fromBitmap(bmp, 0)
        val recognizer = OcrImagen.reconocedor
        recognizer.process(image)
            .addOnSuccessListener { vt ->
                val lineas = vt.textBlocks.flatMap { it.lines }.filter { it.boundingBox != null }
                if (lineas.isEmpty()) { cont.resume(emptyList()); return@addOnSuccessListener }
                val alturas = lineas.map { it.boundingBox!!.height() }.sorted()
                val tol = (alturas[alturas.size / 2] * 0.6f).coerceAtLeast(4f)
                // Agrupa por centro vertical.
                val ordenadas = lineas.sortedBy { it.boundingBox!!.centerY() }
                val renglones = mutableListOf<MutableList<com.google.mlkit.vision.text.Text.Line>>()
                for (l in ordenadas) {
                    val ultimo = renglones.lastOrNull()
                    if (ultimo != null && kotlin.math.abs(l.boundingBox!!.centerY() - ultimo.map { it.boundingBox!!.centerY() }.average()) <= tol) ultimo.add(l)
                    else renglones.add(mutableListOf(l))
                }
                // Tabla "Detalle de pedidos": trae las columnas "Capital" y "Pago" una junto a la otra. Se detectan por su
                // encabezado y cada monto se asigna a la columna cuyo encabezado le queda más cerca.
                val palabras = lineas.flatMap { it.elements }.filter { it.boundingBox != null }
                val hCapital = palabras.filter { it.text.trim().equals("capital", ignoreCase = true) }.minByOrNull { it.boundingBox!!.top }
                val hPago = hCapital?.let { hc ->
                    palabras.filter {
                        it.text.trim().equals("pago", ignoreCase = true) && it.boundingBox!!.left > hc.boundingBox!!.left &&
                            kotlin.math.abs(it.boundingBox!!.top - hc.boundingBox!!.top) <= hc.boundingBox!!.height() * 2
                    }.minByOrNull { it.boundingBox!!.left }
                }
                val modoPago = hCapital != null && hPago != null
                val ancCap = hCapital?.boundingBox?.left?.toFloat() ?: 0f
                val ancPago = hPago?.boundingBox?.left?.toFloat() ?: 0f
                // Borde derecho de la columna de montos (tablas de una sola columna): el capital debe estar pegado a él.
                val derechoMax = lineas.filter { it.text.contains('$') }.maxOfOrNull { it.boundingBox!!.right } ?: 0
                val filas = renglones.mapNotNull { r ->
                    val ord = r.sortedBy { it.boundingBox!!.left }
                    val texto = ord.joinToString(" ") { it.text }.replace(Regex("\\s+"), " ")
                    val cu = patronCuTabla.find(texto)?.value?.let { claveCu(it.replace(" ", "")) }
                    if (modoPago) {
                        val montos = ord.flatMap { montosDeLinea(it) }
                        if (montos.isEmpty()) return@mapNotNull null
                        val mitad = (ancPago - ancCap) / 2f
                        val capital = montos.filter { kotlin.math.abs(it.izq - ancCap) <= kotlin.math.abs(it.izq - ancPago) && kotlin.math.abs(it.izq - ancCap) <= mitad }
                            .minByOrNull { kotlin.math.abs(it.izq - ancCap) }?.valor ?: return@mapNotNull null
                        val pago = montos.filter { kotlin.math.abs(it.izq - ancPago) < kotlin.math.abs(it.izq - ancCap) && kotlin.math.abs(it.izq - ancPago) <= mitad * 1.5f }
                            .minByOrNull { kotlin.math.abs(it.izq - ancPago) }?.valor
                        FilaCapitalFoto(cu, texto, capital, pago)
                    } else {
                        val ultimaConMonto = ord.lastOrNull { patronMonto.containsMatchIn(it.text) } ?: return@mapNotNull null
                        if (derechoMax > 0 && ultimaConMonto.boundingBox!!.right < derechoMax * 0.85f) return@mapNotNull null // no se leyó la columna CAPITAL
                        val monto = patronMonto.findAll(ultimaConMonto.text).last().groupValues[1].replace(",", "").toLongOrNull() ?: return@mapNotNull null
                        FilaCapitalFoto(cu, texto, monto)
                    }
                }
                cont.resume(filas)
            }
            .addOnFailureListener { cont.resume(emptyList()) }
    } catch (e: Exception) {
        cont.resume(emptyList())
    }
}

/** Empata cada registro de Semana 6 con su renglón de la foto: primero por CU y, si no, por nombre
 * (todas las palabras del nombre del registro deben aparecer en el renglón). */
fun emparejarCapitales(items: List<Sem6Item>, filas: List<FilaCapitalFoto>): List<CambioCapital> =
    items.mapNotNull { item ->
        val clave = claveCu(item.cu)
        val porCu = if (clave.isNotBlank()) filas.firstOrNull { it.cuClave == clave } else null
        if (porCu != null) return@mapNotNull CambioCapital(item, porCu.capital.toString(), item.capital, true, porCu.pago?.toString(), item.abono)
        val tokens = tokensNombre(item.nombre)
        if (tokens.size < 2) return@mapNotNull null
        val porNombre = filas.filter { f ->
            val tf = tokensNombre(f.texto)
            tokens.all { t -> tf.any { x -> tokenParecido(t, x) } }
        }
        if (porNombre.size == 1) CambioCapital(item, porNombre[0].capital.toString(), item.capital, false, porNombre[0].pago?.toString(), item.abono) else null
    }
