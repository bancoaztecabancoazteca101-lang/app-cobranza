package com.example.matrizapp

import android.content.Context
import android.net.Uri
import com.google.mlkit.vision.text.Text
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/** Lo que se lee de la pantalla "Contacto con ..." de la app del banco. Móvil = TT (1); las referencias personales van en orden. */
data class DatosContactosOcr(
    val nombre: String? = null,
    val diasAtraso: String? = null,
    val tt1: String? = null,
    val tt2: String? = null,
    val casa: String? = null,
    val referencias: List<Pair<String, String>> = emptyList() // (nombre, teléfono)
) {
    fun estaVacio() = nombre == null && diasAtraso == null && tt1 == null && tt2 == null && casa == null && referencias.isEmpty()
}

private val ETIQUETA_TEL = Regex("(?i)(m[óo]vil|celular|casa|fijo|trabajo|oficina|otro)")
private val REGEX_ATRASO = Regex("(?i)(\\d+)\\s*d[ií]as?\\s+de\\s+atraso")
private val REGEX_SOLO_LETRAS = Regex("[^A-Za-zÁÉÍÓÚÜÑáéíóúüñ .'-]")

/** Teléfono de 10 dígitos de un renglón (acepta +52 / 52 / 521 al inicio). Los CU de 12-13 dígitos no cuentan. */
private fun telefonoDe(l: String): String? {
    val d = l.filter { it.isDigit() }
    return when {
        d.length == 10 -> d
        d.length == 12 && d.startsWith("52") -> d.substring(2)
        d.length == 13 && d.startsWith("521") -> d.substring(3)
        else -> null
    }
}

private fun esRuido(s: String): Boolean {
    val m = s.lowercase()
    return m == "llamar" || m.contains("ver todos") || m.contains("ver expediente") || m.contains("documentos")
}

/** Interpreta los renglones del OCR (de arriba hacia abajo). Se separa del OCR para poder probarla sola. */
fun parsearContactosDeLineas(lineas: List<String>): DatosContactosOcr {
    val ls = lineas.map { it.trim() }.filter { it.isNotEmpty() }
    val bajo = ls.map { it.lowercase() }
    val idxTel = bajo.indexOfFirst { it.contains("teléfonos") || it.contains("telefonos") }
    val idxRef = bajo.indexOfFirst { it.contains("referencias") }
    val idxDoc = bajo.indexOfFirst { it.contains("documentos") }.let { if (it > idxRef) it else -1 }

    // "Sus teléfonos": Móvil -> TT (1) (el segundo móvil -> TT (2)); Casa / Fijo -> Num Casa.
    var tt1: String? = null
    var tt2: String? = null
    var casa: String? = null
    if (idxTel >= 0) {
        val fin = if (idxRef > idxTel) idxRef else ls.size
        var etiqueta = ""
        for (l in ls.subList(idxTel + 1, fin)) {
            ETIQUETA_TEL.find(l)?.let { etiqueta = it.value.lowercase() }
            val tel = telefonoDe(l) ?: continue
            if (etiqueta == "casa" || etiqueta == "fijo") { if (casa == null) casa = tel }
            else if (tt1 == null) tt1 = tel
            else if (tt2 == null) tt2 = tel
        }
    }

    // "Referencias personales": nombre (puede ocupar 2 renglones) y su teléfono; en orden = Ref 1, Ref 2...
    val refs = mutableListOf<Pair<String, String>>()
    if (idxRef >= 0) {
        val fin = if (idxDoc > idxRef) idxDoc else ls.size
        var nombreRef = ""
        for (l in ls.subList(idxRef + 1, fin)) {
            if (esRuido(l)) continue
            val tel = telefonoDe(l)
            val letras = REGEX_SOLO_LETRAS.replace(l, " ").replace(Regex("\\s+"), " ").trim()
            if (tel != null) {
                refs.add(Pair("$nombreRef $letras".replace(Regex("\\s+"), " ").trim(), tel))
                nombreRef = ""
            } else if (letras.length >= 3) {
                nombreRef = "$nombreRef $letras".trim()
            }
        }
    }

    // Cliente: el nombre queda entre la barra de pasos ("... Cobra") y "N días de atraso".
    var atraso: String? = null
    val idxAtraso = ls.indexOfFirst { REGEX_ATRASO.containsMatchIn(it) }
    if (idxAtraso >= 0) atraso = REGEX_ATRASO.find(ls[idxAtraso])?.groupValues?.get(1)
    val limite = listOf(idxTel, idxAtraso).filter { it >= 0 }.minOrNull() ?: -1
    var nombre: String? = null
    if (limite > 0) {
        val idxCobra = bajo.indexOfFirst { it == "cobra" }
        val idxCon = bajo.indexOfFirst { it.startsWith("contacto con") }
        val inicio = (if (idxCobra in 0 until limite) idxCobra else idxCon) + 1
        if (inicio in 1 until limite) {
            nombre = ls.subList(inicio, limite)
                .map { Regex("(?i)ver expediente").replace(it, " ").trim() }
                .filter { it.length >= 2 && it == it.uppercase() && it.none { c -> c.isDigit() } && !REGEX_SOLO_LETRAS.containsMatchIn(it) }
                .joinToString(" ").replace(Regex("\\s+"), " ").trim().ifBlank { null }
        }
    }
    return DatosContactosOcr(nombre, atraso, tt1, tt2, casa, refs.take(4))
}

/** Lee la foto con OCR (la misma imagen ya corregida de rotación y tamaño que usa el resto de la app) y la interpreta. */
suspend fun extraerContactosDeImagen(context: Context, uri: Uri): DatosContactosOcr = try {
    val imagen = OcrImagen.cargar(context, uri)
    val texto: Text? = suspendCancellableCoroutine { cont ->
        OcrImagen.reconocedor.process(imagen)
            .addOnSuccessListener { if (cont.isActive) cont.resume(it) }
            .addOnFailureListener { if (cont.isActive) cont.resume(null) }
    }
    if (texto == null) DatosContactosOcr()
    else parsearContactosDeLineas(
        texto.textBlocks.flatMap { it.lines }
            .sortedWith(compareBy({ it.boundingBox?.top ?: 0 }, { it.boundingBox?.left ?: 0 }))
            .map { it.text }
    )
} catch (e: Exception) {
    DatosContactosOcr()
}
