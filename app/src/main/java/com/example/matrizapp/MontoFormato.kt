package com.example.matrizapp

import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation

/**
 * Formato moneda al escribir: el campo guarda solo dígitos y un punto ("12000.5") y se ve "12,000.5".
 * Las comas son solo visuales; el cursor se mantiene en su lugar.
 */
class MontoVisualTransformation : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val orig = text.text
        val punto = orig.indexOf('.')
        val entera = if (punto >= 0) orig.substring(0, punto) else orig
        val resto = if (punto >= 0) orig.substring(punto) else ""
        val sb = StringBuilder()
        for (i in entera.indices) {
            if (i > 0 && (entera.length - i) % 3 == 0) sb.append(',')
            sb.append(entera[i])
        }
        sb.append(resto)
        val visible = sb.toString()

        // Mapas de posiciones entre el texto real (sin comas) y el visible (con comas).
        val t2o = IntArray(visible.length + 1)
        var contados = 0
        for (t in 0..visible.length) {
            t2o[t] = contados
            if (t < visible.length && visible[t] != ',') contados++
        }
        val o2t = IntArray(orig.length + 1)
        for (o in 0..orig.length) {
            var t = 0
            while (t < visible.length && (t2o[t] != o || (visible[t] == ',' ))) t++
            o2t[o] = t
        }
        return TransformedText(AnnotatedString(visible), object : OffsetMapping {
            override fun originalToTransformed(offset: Int): Int = o2t[offset.coerceIn(0, orig.length)]
            override fun transformedToOriginal(offset: Int): Int = t2o[offset.coerceIn(0, visible.length)]
        })
    }
}
