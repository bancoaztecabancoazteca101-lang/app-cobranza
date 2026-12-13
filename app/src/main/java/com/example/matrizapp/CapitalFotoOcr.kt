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
/** Realza el texto de color: toma el canal MÁS OSCURO de cada pixel, así el rojo, el verde y el azul sobre fondo claro
 * (por ejemplo los capitales en rojo sobre rosa) quedan casi negros y el OCR los lee bien. */
private fun realzarContraste(origen: Bitmap): Bitmap {
    val w = origen.width
    val h = origen.height
    val salida = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val bloque = 200
    val px = IntArray(w * bloque)
    var y = 0
    while (y < h) {
        val filas = minOf(bloque, h - y)
        origen.getPixels(px, 0, w, 0, y, w, filas)
        for (i in 0 until w * filas) {
            val c = px[i]
            val r = (c shr 16) and 0xFF
            val g = (c shr 8) and 0xFF
            val b = c and 0xFF
            var m = minOf(r, minOf(g, b))
            m = if (m < 120) (m * 0.7f).toInt() else minOf(255, (m * 1.15f).toInt())
            px[i] = (0xFF shl 24) or (m shl 16) or (m shl 8) or m
        }
        salida.setPixels(px, 0, w, 0, y, w, filas)
        y += filas
    }
    return salida
}

private suspend fun reconocerTexto(bmp: Bitmap): com.google.mlkit.vision.text.Text? = suspendCancellableCoroutine { cont ->
    try {
        OcrImagen.reconocedor.process(com.google.mlkit.vision.common.InputImage.fromBitmap(bmp, 0))
            .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
            .addOnFailureListener { if (cont.isActive) cont.resume(null) }
    } catch (e: Exception) {
        if (cont.isActive) cont.resume(null)
    }
}

/** Monto suelto de una palabra: "$93,699", "S93,699" (el $ en rojo a veces se lee como S) o "93,699" sin el signo. */
private val patronMontoSuelto = Regex("""^[S§\$]?\s?(\d{1,3}(?:,\d{3})+(?:\.\d{1,2})?|\d{1,7}(?:\.\d{1,2})?)$""")

/** Montos de un renglón, palabra por palabra (posición exacta de cada cifra). Cuenta como monto lo que lleva signo ($ o S, el $ en
 * rojo a veces se lee como S) o comas de miles: así no se confunden las visitas, los códigos postales ni el día de pago. */
private fun montosDeRenglon(lineas: List<com.google.mlkit.vision.text.Text.Line>): List<MontoPos> {
    val elementos = lineas.flatMap { it.elements }.filter { it.boundingBox != null }.sortedBy { it.boundingBox!!.left }
    val salida = mutableListOf<MontoPos>()
    var i = 0
    while (i < elementos.size) {
        val izq = elementos[i].boundingBox!!.left.toFloat()
        var texto = elementos[i].text.trim()
        var conSigno = texto.firstOrNull()?.let { it == '$' || it == 'S' || it == '§' } == true
        // "$" suelto seguido de la cifra: se usa la posición del signo.
        if ((texto == "$" || texto == "S" || texto == "§") && i + 1 < elementos.size) { i++; texto = elementos[i].text.trim(); conSigno = true }
        val m = patronMontoSuelto.matchEntire(texto)
        if (m != null && (conSigno || texto.contains(','))) {
            var cifra = m.groupValues[1]
            // El "$" rojo a veces se lee como "5": "593,699" -> 93,699 (ningún capital llega a 500 mil).
            if (!conSigno && Regex("^5\\d{2},\\d{3}").containsMatchIn(cifra)) cifra = cifra.substring(1)
            cifra.replace(",", "").toDoubleOrNull()?.toLong()?.let { salida.add(MontoPos(it, izq)) }
        }
        i++
    }
    return salida
}

private fun medianaF(v: List<Float>): Float = v.sorted()[v.size / 2]

/**
 * De un resultado del OCR a renglones con su CU, capital y pago.
 * Tabla "Detalle de pedidos": en cada renglón, DESPUÉS del status (RIESGO, PASE...) vienen dos montos con $: el primero es el
 * CAPITAL (columna 7) y el segundo el PAGO (columna 8). Se toman los dos últimos montos del renglón; no se usan los encabezados
 * (la descripción de arriba también dice "capital" y desacomodaba las columnas).
 */
private fun filasDeTexto(vt: com.google.mlkit.vision.text.Text): List<FilaCapitalFoto> {
    val lineas = vt.textBlocks.flatMap { it.lines }.filter { it.boundingBox != null }
    if (lineas.isEmpty()) return emptyList()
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
    class Renglon(val ord: List<com.google.mlkit.vision.text.Text.Line>, val texto: String, val cu: String?, val montos: List<MontoPos>)
    val datos = renglones.map { r ->
        val ord = r.sortedBy { it.boundingBox!!.left }
        val texto = ord.joinToString(" ") { it.text }.replace(Regex("\\s+"), " ")
        val cu = patronCuTabla.find(texto)?.value?.let { claveCu(it.replace(" ", "")) }
        Renglon(ord, texto, cu, montosDeRenglon(ord))
    }
    val conMonto = datos.filter { it.montos.isNotEmpty() }
    val dosColumnas = conMonto.count { it.montos.size >= 2 } >= maxOf(3, conMonto.size / 4)
    if (dosColumnas) {
        // Posición típica de cada columna, para decidir los renglones donde solo se leyó un monto.
        val dobles = conMonto.filter { it.montos.size >= 2 }
        val capX = medianaF(dobles.map { it.montos[it.montos.size - 2].izq })
        val pagoX = medianaF(dobles.map { it.montos.last().izq })
        return conMonto.mapNotNull { r ->
            val n = r.montos.size
            if (n >= 2) FilaCapitalFoto(r.cu, r.texto, r.montos[n - 2].valor, r.montos[n - 1].valor)
            else {
                val m = r.montos[0]
                // Un solo monto: si queda en la columna de Capital es el capital (sin pago); si queda en Pago se descarta.
                if (kotlin.math.abs(m.izq - capX) <= kotlin.math.abs(m.izq - pagoX)) FilaCapitalFoto(r.cu, r.texto, m.valor, null) else null
            }
        }
    }
    // Tablas de una sola columna de montos (CAPITAL a la derecha): lógica de siempre.
    val derechoMax = lineas.filter { it.text.contains('$') }.maxOfOrNull { it.boundingBox!!.right } ?: 0
    return datos.mapNotNull { r ->
        val ultimaConMonto = r.ord.lastOrNull { patronMonto.containsMatchIn(it.text) } ?: return@mapNotNull null
        if (derechoMax > 0 && ultimaConMonto.boundingBox!!.right < derechoMax * 0.85f) return@mapNotNull null // no se leyó la columna CAPITAL
        val monto = patronMonto.findAll(ultimaConMonto.text).last().groupValues[1].replace(",", "").toLongOrNull() ?: return@mapNotNull null
        FilaCapitalFoto(r.cu, r.texto, monto)
    }
}

suspend fun leerCapitalesDeFoto(context: Context, uri: Uri): List<FilaCapitalFoto> {
    // La letra de una tabla fotografiada es chica: se escala x2 (máx. 4000 px) para que el OCR la lea mejor.
    val original = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        try { context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } } catch (e: Exception) { null }
    } ?: return emptyList()
    return try {
        val escala = minOf(2f, 4000f / maxOf(original.width, original.height)).coerceAtLeast(1f)
        val bmp: Bitmap = if (escala > 1.1f) Bitmap.createScaledBitmap(original, (original.width * escala).toInt(), (original.height * escala).toInt(), true) else original
        // Pasada 1: imagen con el texto de color realzado (los capitales en ROJO se leían mal).
        val realzada = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { realzarContraste(bmp) }
        val filasA = reconocerTexto(realzada)?.let { filasDeTexto(it) }.orEmpty()
        realzada.recycle()
        // Pasada 2: imagen original. Sirve de respaldo para renglones que la primera no encontró.
        val filasB = reconocerTexto(bmp)?.let { filasDeTexto(it) }.orEmpty()
        val mapa = LinkedHashMap<String, FilaCapitalFoto>()
        filasA.forEach { f -> mapa[f.cuClave ?: f.texto.take(40)] = f }
        filasB.forEach { f ->
            val clave = f.cuClave ?: f.texto.take(40)
            val actual = mapa[clave]
            if (actual == null) mapa[clave] = f
            else if (actual.pago == null && f.pago != null && f.capital == actual.capital) mapa[clave] = actual.copy(pago = f.pago)
        }
        mapa.values.toList()
    } catch (e: Exception) {
        emptyList()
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
