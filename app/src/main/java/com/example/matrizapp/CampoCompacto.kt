package com.example.matrizapp

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

/**
 * Campo de texto COMPACTO para los formularios: la etiqueta va arriba (chica) y el campo mide ~40 dp en vez de 56 dp
 * del OutlinedTextField. Acepta los mismos parámetros que se usan en la app, así se cambia solo el nombre.
 */
@Composable
fun CampoCompacto(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    readOnly: Boolean = false,
    label: (@Composable () -> Unit)? = null,
    placeholder: (@Composable () -> Unit)? = null,
    leadingIcon: (@Composable () -> Unit)? = null,
    trailingIcon: (@Composable () -> Unit)? = null,
    prefix: (@Composable () -> Unit)? = null,
    suffix: (@Composable () -> Unit)? = null,
    supportingText: (@Composable () -> Unit)? = null,
    isError: Boolean = false,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    singleLine: Boolean = false,
    maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
    minLines: Int = 1
) {
    val interaccion = remember { MutableInteractionSource() }
    val enfocado by interaccion.collectIsFocusedAsState()
    val forma = RoundedCornerShape(8.dp)
    val colores = MaterialTheme.colorScheme
    val colorBorde = when {
        isError -> colores.error
        enfocado -> colores.primary
        else -> colores.outline
    }
    Column(modifier) {
        if (label != null) {
            Box(Modifier.padding(start = 2.dp, bottom = 1.dp)) {
                ProvideTextStyle(MaterialTheme.typography.labelSmall.copy(color = if (enfocado) colores.primary else colores.onSurfaceVariant)) { label() }
            }
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            readOnly = readOnly,
            textStyle = MaterialTheme.typography.bodyMedium.copy(color = colores.onSurface),
            cursorBrush = SolidColor(colores.primary),
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            singleLine = singleLine,
            maxLines = maxLines,
            minLines = minLines,
            visualTransformation = visualTransformation,
            interactionSource = interaccion,
            modifier = Modifier.fillMaxWidth().heightIn(min = 34.dp)
                .background(colores.surface, forma)
                .border(if (enfocado) 2.dp else 1.dp, colorBorde, forma),
            decorationBox = { campo ->
                Row(Modifier.padding(horizontal = 10.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (leadingIcon != null) Box(Modifier.padding(end = 6.dp)) { leadingIcon() }
                    if (prefix != null) ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(color = colores.onSurfaceVariant)) { prefix() }
                    Box(Modifier.weight(1f).padding(vertical = 3.dp)) {
                        if (value.isEmpty() && placeholder != null) {
                            ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(color = colores.onSurfaceVariant.copy(alpha = 0.6f))) { placeholder() }
                        }
                        campo()
                    }
                    if (suffix != null) ProvideTextStyle(MaterialTheme.typography.bodyMedium.copy(color = colores.onSurfaceVariant)) { suffix() }
                    // El área de íconos de la derecha se ajusta a su contenido (puede haber 2: GPS y lupa); solo se limita la altura.
                    if (trailingIcon != null) Box(Modifier.padding(start = 6.dp).height(32.dp), contentAlignment = Alignment.CenterEnd) { trailingIcon() }
                }
            }
        )
        if (supportingText != null) {
            Box(Modifier.padding(start = 2.dp, top = 2.dp)) {
                ProvideTextStyle(MaterialTheme.typography.labelSmall.copy(color = if (isError) colores.error else colores.onSurfaceVariant)) { supportingText() }
            }
        }
    }
}
