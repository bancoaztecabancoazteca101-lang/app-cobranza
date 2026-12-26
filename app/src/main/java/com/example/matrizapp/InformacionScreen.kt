package com.example.matrizapp

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.latin.TextRecognizerOptions
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.resume

// ============================================================
// HOJA "INFORMACIÓN": libreta de notas para cursos, capacitaciones e información de la empresa.
// Cada nota tiene título, texto libre y archivos adjuntos (fotos / PDF / otros). Todo se guarda en ESTE
// teléfono (Room + carpeta de la app). Para poder buscar por palabra clave dentro de las fotos y los PDF,
// al guardar se lee su contenido con OCR en segundo plano y ese texto se usa solo para la búsqueda.
// ============================================================

/** Un archivo adjunto a una nota. [ocr] = texto leído del archivo (null = todavía sin leer). [driveUrl] = copia en Drive para otros teléfonos. */
data class AdjuntoInfo(val nombre: String, val ruta: String, val mime: String, val ocr: String? = null, val driveUrl: String? = null)

fun parseAdjuntos(json: String): List<AdjuntoInfo> = try {
    val arr = JSONArray(json)
    (0 until arr.length()).map { i ->
        val o = arr.getJSONObject(i)
        AdjuntoInfo(
            nombre = o.optString("nombre"),
            ruta = o.optString("ruta"),
            mime = o.optString("mime"),
            ocr = if (o.has("ocr") && !o.isNull("ocr")) o.optString("ocr") else null,
            driveUrl = if (o.has("driveUrl") && !o.isNull("driveUrl")) o.optString("driveUrl").takeIf { it.isNotBlank() } else null
        )
    }
} catch (e: Exception) { emptyList() }

fun adjuntosAJson(lista: List<AdjuntoInfo>): String {
    val arr = JSONArray()
    lista.forEach { a ->
        arr.put(JSONObject().apply {
            put("nombre", a.nombre); put("ruta", a.ruta); put("mime", a.mime)
            if (a.ocr != null) put("ocr", a.ocr)
            if (!a.driveUrl.isNullOrBlank()) put("driveUrl", a.driveUrl)
        })
    }
    return arr.toString()
}

// ───────── Búsqueda por palabra clave (sin acentos, sin importar mayúsculas, con palabras parecidas) ─────────

/** Nota ya preparada para buscar: palabras de su título, texto, nombres de archivo y contenido leído. */
class IndiceInfo(val nota: InformacionEntity, val tokens: Set<String>, val tokensTitulo: Set<String>)

private val REGEX_ACENTOS = Regex("\\p{InCombiningDiacriticalMarks}+")
private val REGEX_SEPARADOR = Regex("[^a-z0-9]+")

private fun normalizarInfo(s: String): String = REGEX_ACENTOS.replace(Normalizer.normalize(s.lowercase(Locale.ROOT), Normalizer.Form.NFD), "")
private fun palabrasInfo(s: String): List<String> = normalizarInfo(s).split(REGEX_SEPARADOR).filter { it.length >= 2 }

fun construirIndiceInfo(notas: List<InformacionEntity>): List<IndiceInfo> = notas.map { n ->
    val adj = parseAdjuntos(n.adjuntos)
    val nombres = adj.joinToString(" ") { it.nombre }
    val contenido = adj.joinToString(" ") { it.ocr.orEmpty() }
    IndiceInfo(
        nota = n,
        tokens = palabrasInfo("${n.titulo} ${n.texto} $nombres $contenido").toSet(),
        tokensTitulo = palabrasInfo("${n.titulo} $nombres").toSet()
    )
}

/** Distancia de edición con tope: devuelve > [max] en cuanto se sabe que no alcanza. */
private fun distanciaInfo(a: String, b: String, max: Int): Int {
    if (kotlin.math.abs(a.length - b.length) > max) return max + 1
    var prev = IntArray(b.length + 1) { it }
    for (i in 1..a.length) {
        val cur = IntArray(b.length + 1)
        cur[0] = i
        var minFila = cur[0]
        for (j in 1..b.length) {
            cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            if (cur[j] < minFila) minFila = cur[j]
        }
        if (minFila > max) return max + 1
        prev = cur
    }
    return prev[b.length]
}

/** Qué tan parecida es la palabra buscada [q] a la palabra [t] de una nota (0 = nada). */
private fun puntajePalabra(q: String, t: String): Double = when {
    t == q -> 1.0
    q.length >= 3 && t.startsWith(q) -> 0.85                       // "capacita" -> "capacitacion"
    q.length >= 4 && t.length >= 4 && q.startsWith(t) -> 0.7       // "capacitaciones" -> "capacitacion"
    q.length >= 4 && t.contains(q) -> 0.6
    q.length >= 5 && distanciaInfo(q, t, if (q.length >= 8) 2 else 1) <= (if (q.length >= 8) 2 else 1) -> 0.5   // errores de dedo
    else -> 0.0
}

/** Notas que contienen TODAS las palabras buscadas (o parecidas), las mejores primero. */
fun buscarInformacion(consulta: String, indice: List<IndiceInfo>): List<IndiceInfo> {
    val q = palabrasInfo(consulta)
    if (q.isEmpty()) return emptyList()
    return indice.mapNotNull { ind ->
        var total = 0.0
        for (palabra in q) {
            var mejor = 0.0
            for (t in ind.tokens) { val s = puntajePalabra(palabra, t); if (s > mejor) mejor = s; if (mejor == 1.0) break }
            if (mejor == 0.0) return@mapNotNull null
            if (ind.tokensTitulo.any { puntajePalabra(palabra, it) > 0.0 }) mejor += 0.5 // coincidir en el título pesa más
            total += mejor
        }
        ind to total
    }.sortedWith(compareByDescending<Pair<IndiceInfo, Double>> { it.second }.thenByDescending { it.first.nota.actualizado }).map { it.first }
}

// ───────── Lectura del contenido de los archivos (OCR) en segundo plano ─────────

private const val MAX_TEXTO_POR_ARCHIVO = 60_000
private const val MAX_PAGINAS_PDF = 40
private val archivosEnLectura = java.util.Collections.synchronizedSet(HashSet<String>())
private val scopeLectura = CoroutineScope(SupervisorJob() + Dispatchers.IO)

private suspend fun ocrBitmap(bmp: Bitmap): String = suspendCancellableCoroutine { cont ->
    TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS).process(InputImage.fromBitmap(bmp, 0))
        .addOnSuccessListener { if (cont.isActive) cont.resume(it.text) }
        .addOnFailureListener { if (cont.isActive) cont.resume("") }
}

private suspend fun leerTextoDeArchivo(archivo: File, mime: String): String {
    val nombre = archivo.name.lowercase(Locale.ROOT)
    return when {
        mime.startsWith("image/") -> {
            val opciones = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(archivo.absolutePath, opciones)
            var muestra = 1
            while (opciones.outWidth / muestra > 2400) muestra *= 2
            val bmp = BitmapFactory.decodeFile(archivo.absolutePath, BitmapFactory.Options().apply { inSampleSize = muestra }) ?: return ""
            try { ocrBitmap(bmp) } finally { bmp.recycle() }
        }
        mime == "application/pdf" || nombre.endsWith(".pdf") -> {
            val pfd = ParcelFileDescriptor.open(archivo, ParcelFileDescriptor.MODE_READ_ONLY)
            val renderer = PdfRenderer(pfd)
            val sb = StringBuilder()
            try {
                for (i in 0 until minOf(renderer.pageCount, MAX_PAGINAS_PDF)) {
                    val pagina = renderer.openPage(i)
                    try {
                        val ancho = 1400
                        val alto = (pagina.height * (ancho.toFloat() / pagina.width)).toInt().coerceAtLeast(1)
                        val bmp = Bitmap.createBitmap(ancho, alto, Bitmap.Config.ARGB_8888)
                        bmp.eraseColor(android.graphics.Color.WHITE)
                        pagina.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                        sb.append(ocrBitmap(bmp)).append('\n')
                        bmp.recycle()
                    } finally { pagina.close() }
                    if (sb.length >= MAX_TEXTO_POR_ARCHIVO) break
                }
            } finally { renderer.close(); pfd.close() }
            sb.toString()
        }
        mime.startsWith("text/") || nombre.endsWith(".txt") || nombre.endsWith(".md") || nombre.endsWith(".csv") ->
            archivo.readText().take(MAX_TEXTO_POR_ARCHIVO)
        else -> "" // otros formatos (Word, Excel...) solo se buscan por su nombre
    }
}

/** Lee el contenido de los adjuntos que aún no se han leído y lo guarda en la nota (sin bloquear la pantalla). */
fun indexarAdjuntosPendientes(dao: InformacionDao, notaId: Long) {
    scopeLectura.launch {
        val nota = dao.obtener(notaId) ?: return@launch
        for (adj in parseAdjuntos(nota.adjuntos).filter { it.ocr == null }) {
            if (!archivosEnLectura.add(adj.ruta)) continue
            try {
                val texto = try { leerTextoDeArchivo(File(adj.ruta), adj.mime).take(MAX_TEXTO_POR_ARCHIVO) }
                            catch (e: CancellationException) { throw e }
                            catch (e: Exception) { "" } // si no se pudo leer, se marca como leído sin texto
                val actual = dao.obtener(notaId) ?: break
                val nueva = parseAdjuntos(actual.adjuntos).map { if (it.ruta == adj.ruta) it.copy(ocr = texto) else it }
                dao.actualizarAdjuntos(notaId, adjuntosAJson(nueva))
            } finally { archivosEnLectura.remove(adj.ruta) }
        }
    }
}

// ───────── Archivos adjuntos ─────────

private const val AUTORIDAD_ARCHIVOS = "com.example.matrizapp.fileprovider"

private fun carpetaInformacion(context: Context): File = File(context.filesDir, "informacion").apply { mkdirs() }

/** Copia el archivo elegido a la carpeta de la app (así sigue existiendo aunque el original se borre). */
private fun copiarAdjunto(context: Context, uri: Uri): AdjuntoInfo? = try {
    var nombre = "archivo"
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
        if (c.moveToFirst()) c.getString(0)?.let { nombre = it }
    }
    val mime = context.contentResolver.getType(uri)
        ?: android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(nombre.substringAfterLast('.', "").lowercase(Locale.ROOT))
        ?: "application/octet-stream"
    val destino = File(carpetaInformacion(context), "${System.currentTimeMillis()}_${nombre.replace(Regex("[^A-Za-z0-9._-]"), "_")}")
    context.contentResolver.openInputStream(uri)?.use { entrada -> destino.outputStream().use { salida -> entrada.copyTo(salida) } }
    if (destino.exists() && destino.length() > 0) AdjuntoInfo(nombre, destino.absolutePath, mime) else null
} catch (e: Exception) { null }

private fun abrirAdjunto(context: Context, adj: AdjuntoInfo) {
    val archivo = File(adj.ruta)
    if (!archivo.exists()) { Toast.makeText(context, "El archivo ya no existe.", Toast.LENGTH_SHORT).show(); return }
    val uri = androidx.core.content.FileProvider.getUriForFile(context, AUTORIDAD_ARCHIVOS, archivo)
    val intent = Intent(Intent.ACTION_VIEW).apply { setDataAndType(uri, adj.mime.ifBlank { "*/*" }); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
    try { context.startActivity(Intent.createChooser(intent, "Abrir")) }
    catch (e: Exception) { Toast.makeText(context, "No hay una app para abrir este archivo.", Toast.LENGTH_SHORT).show() }
}

// ───────── Pantalla ─────────

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InformacionScreen(dao: InformacionDao, searchQuery: String) {
    val flujo = remember(dao) { dao.observarTodas() }
    val notas by flujo.collectAsState(initial = emptyList())
    val indice = remember(notas) { construirIndiceInfo(notas) }
    val visibles by produceState(initialValue = notas, notas, indice, searchQuery) {
        value = if (searchQuery.isBlank()) notas
                else withContext(Dispatchers.Default) { buscarInformacion(searchQuery, indice).map { it.nota } }
    }
    var editando by remember { mutableStateOf<InformacionEntity?>(null) }
    var creando by remember { mutableStateOf(false) }
    val fecha = remember { SimpleDateFormat("dd/MM/yyyy", Locale.US) }

    Box(Modifier.fillMaxSize()) {
        if (visibles.isEmpty()) {
            Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                Icon(Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(48.dp))
                Spacer(Modifier.height(8.dp))
                Text(if (notas.isEmpty()) "Aún no hay notas." else "Sin resultados para \"$searchQuery\".", style = MaterialTheme.typography.titleMedium)
                if (notas.isEmpty()) Text("Toca + para crear una: título, texto, fotos o PDF de cursos y capacitaciones.", style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 8.dp, bottom = 88.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (searchQuery.isNotBlank()) item { Text("${visibles.size} nota(s) con \"$searchQuery\"", style = MaterialTheme.typography.labelMedium) }
                items(visibles, key = { it.id }) { nota ->
                    val adjuntos = remember(nota.adjuntos) { parseAdjuntos(nota.adjuntos) }
                    Card(Modifier.fillMaxWidth().clickable { editando = nota }) {
                        Column(Modifier.fillMaxWidth().padding(14.dp)) {
                            Text(nota.titulo, style = MaterialTheme.typography.titleMedium)
                            if (nota.texto.isNotBlank()) Text(nota.texto, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Spacer(Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                if (adjuntos.isNotEmpty()) {
                                    Icon(Icons.Default.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Text(" ${adjuntos.size} archivo(s)  ·  ", style = MaterialTheme.typography.labelSmall)
                                }
                                Text(fecha.format(Date(nota.actualizado)), style = MaterialTheme.typography.labelSmall)
                                if (adjuntos.any { it.ocr == null }) Text("  ·  leyendo contenido…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                            }
                        }
                    }
                }
            }
        }
        FloatingActionButton(onClick = { creando = true }, modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp)) {
            Icon(Icons.Default.Add, contentDescription = "Nueva nota")
        }
    }
    if (creando || editando != null) {
        EditorInformacion(nota = editando, dao = dao) { creando = false; editando = null }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun EditorInformacion(nota: InformacionEntity?, dao: InformacionDao, onCerrar: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val originales = remember { parseAdjuntos(nota?.adjuntos ?: "[]") }
    var titulo by remember { mutableStateOf(nota?.titulo ?: "") }
    var texto by remember { mutableStateOf(nota?.texto ?: "") }
    val adjuntos = remember { mutableStateListOf<AdjuntoInfo>().also { it.addAll(originales) } }
    var fotoPendiente by remember { mutableStateOf<File?>(null) }
    var confirmarBorrar by remember { mutableStateOf(false) }
    var copiando by remember { mutableStateOf(false) }

    /** Copia a la carpeta de la app los archivos elegidos (de la galería o del selector de archivos). */
    fun agregarDesdeUris(uris: List<Uri>) {
        if (uris.isEmpty()) return
        copiando = true
        scope.launch {
            val copiados = withContext(Dispatchers.IO) { uris.mapNotNull { copiarAdjunto(context, it) } }
            adjuntos.addAll(copiados)
            copiando = false
            if (copiados.size < uris.size) Toast.makeText(context, "Algún archivo no se pudo copiar.", Toast.LENGTH_SHORT).show()
        }
    }
    val selectorArchivos = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> agregarDesdeUris(uris) }
    // Galería de imágenes (varias a la vez); "Cámara" sigue abriendo la cámara.
    val galeria = rememberLauncherForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris -> agregarDesdeUris(uris) }
    val camara = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { ok ->
        val archivo = fotoPendiente
        if (ok && archivo != null && archivo.exists() && archivo.length() > 0) adjuntos.add(AdjuntoInfo(archivo.name, archivo.absolutePath, "image/jpeg"))
        else archivo?.delete()
        fotoPendiente = null
    }

    /** Sale sin guardar: borra los archivos que se copiaron en esta edición. */
    fun cancelar() {
        adjuntos.filter { n -> originales.none { it.ruta == n.ruta } }.forEach { File(it.ruta).delete() }
        onCerrar()
    }

    fun guardar() {
        val t = titulo.trim()
        if (t.isEmpty()) { Toast.makeText(context, "Ponle un título a la nota.", Toast.LENGTH_SHORT).show(); return }
        val ahora = System.currentTimeMillis()
        val finales = adjuntos.toList()
        scope.launch {
            val id = withContext(Dispatchers.IO) {
                dao.guardar(InformacionEntity(id = nota?.id ?: 0L, titulo = t, texto = texto, adjuntos = adjuntosAJson(finales), creado = nota?.creado ?: ahora, actualizado = ahora))
            }
            originales.filter { o -> finales.none { it.ruta == o.ruta } }.forEach { File(it.ruta).delete() } // archivos que se quitaron
            indexarAdjuntosPendientes(dao, nota?.id ?: id)
            DriveCloudSync.programarSyncRapida(context)
            onCerrar()
        }
    }

    Dialog(onDismissRequest = { cancelar() }, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { cancelar() }) { Icon(Icons.Default.Close, contentDescription = "Cerrar sin guardar") }
                    Text(if (nota == null) "Nueva nota" else "Editar nota", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    if (nota != null) IconButton(onClick = { confirmarBorrar = true }) { Icon(Icons.Default.Delete, contentDescription = "Eliminar nota") }
                    Button(onClick = { guardar() }, enabled = !copiando) { Text("Guardar") }
                }
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(value = titulo, onValueChange = { titulo = it }, label = { Text("Título") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = texto, onValueChange = { texto = it }, label = { Text("Texto") }, minLines = 8, modifier = Modifier.fillMaxWidth())
                    Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = {
                            val archivo = File(carpetaInformacion(context), "foto_${System.currentTimeMillis()}.jpg")
                            fotoPendiente = archivo
                            camara.launch(androidx.core.content.FileProvider.getUriForFile(context, AUTORIDAD_ARCHIVOS, archivo))
                        }) { Icon(Icons.Default.PhotoCamera, contentDescription = null); Spacer(Modifier.width(6.dp)); Text("Cámara") }
                        OutlinedButton(onClick = { galeria.launch("image/*") }, enabled = !copiando) {
                            Icon(Icons.Default.PhotoLibrary, contentDescription = null); Spacer(Modifier.width(6.dp)); Text("Galería")
                        }
                        OutlinedButton(onClick = { selectorArchivos.launch(arrayOf("*/*")) }, enabled = !copiando) {
                            Icon(Icons.Default.AttachFile, contentDescription = null); Spacer(Modifier.width(6.dp)); Text(if (copiando) "Copiando…" else "Archivo / PDF")
                        }
                    }
                    adjuntos.forEach { adj ->
                        Card(Modifier.fillMaxWidth().clickable { abrirAdjunto(context, adj) }) {
                            Row(Modifier.fillMaxWidth().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
                                if (adj.mime.startsWith("image/")) {
                                    AsyncImage(model = File(adj.ruta), contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.size(56.dp))
                                } else {
                                    Icon(if (adj.mime == "application/pdf") Icons.Default.PictureAsPdf else Icons.Default.Description, contentDescription = null, modifier = Modifier.size(40.dp))
                                }
                                Spacer(Modifier.width(10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(adj.nombre, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        if (adj.ocr == null) "Se leerá su contenido al guardar" else if (adj.ocr.isBlank()) "Sin texto para buscar" else "Contenido listo para buscar",
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                }
                                IconButton(onClick = { adjuntos.remove(adj) }) { Icon(Icons.Default.Close, contentDescription = "Quitar archivo") }
                            }
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
    if (confirmarBorrar && nota != null) {
        AlertDialog(
            onDismissRequest = { confirmarBorrar = false },
            title = { Text("Eliminar nota") },
            text = { Text("Se borrará \"${nota.titulo}\" y sus archivos de este teléfono. No se puede deshacer.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmarBorrar = false
                    scope.launch {
                        withContext(Dispatchers.IO) { dao.eliminar(nota.id) }
                        originales.forEach { File(it.ruta).delete() }
                        onCerrar()
                    }
                }) { Text("Eliminar") }
            },
            dismissButton = { TextButton(onClick = { confirmarBorrar = false }) { Text("Cancelar") } }
        )
    }
}
