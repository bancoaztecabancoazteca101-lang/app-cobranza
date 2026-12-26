package com.example.matrizapp
import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.speech.RecognizerIntent
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.width
import androidx.compose.ui.Alignment
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.*
import androidx.core.content.FileProvider
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import java.io.File

class MainActivity : ComponentActivity() {
    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.parseColor("#1565C0")
        val container = (application as MainApplication).container
        val factory = ViewModelFactory(container)
        val crashFile = java.io.File(filesDir, "crash_log.txt")
        val previousCrash = if (crashFile.exists()) crashFile.readText().also { crashFile.delete() } else null
        val avisoBajada = BackupManager.consumirAvisoBajada(this)
        setContent {
            val colorSchemeAzul = lightColorScheme(
                primary = Color(0xFF1565C0), onPrimary = Color.White,
                primaryContainer = Color(0xFFD2E4FF), onPrimaryContainer = Color(0xFF001D36),
                inversePrimary = Color(0xFFA0CAFD), secondary = Color(0xFF3A608F), onSecondary = Color.White,
                secondaryContainer = Color(0xFFD3E4FF), onSecondaryContainer = Color(0xFF001D36),
                tertiary = Color(0xFF2E5F6B), onTertiary = Color.White,
                tertiaryContainer = Color(0xFFD0E7F0), onTertiaryContainer = Color(0xFF001F26),
                background = Color(0xFFF3F7FD), onBackground = Color(0xFF1A1C1E),
                surface = Color(0xFFEAF1FB), onSurface = Color(0xFF1A1C1E),
                surfaceVariant = Color(0xFFDDE3EA), onSurfaceVariant = Color(0xFF41474D),
                outline = Color(0xFF71787E), outlineVariant = Color(0xFFC1C7CE),
                inverseSurface = Color(0xFF2E3133), inverseOnSurface = Color(0xFFF0F0F3), scrim = Color.Black
            )
            val modoOscuro = isSystemInDarkTheme()
            val colorSchemeActual = if (modoOscuro) {
                darkColorScheme(
                    primary = Color(0xFF90CAF9), onPrimary = Color(0xFF003258),
                    primaryContainer = Color(0xFF004A77), onPrimaryContainer = Color(0xFFD2E4FF),
                    secondary = Color(0xFFA8C7FA), onSecondary = Color(0xFF0B3155),
                    secondaryContainer = Color(0xFF244A73), onSecondaryContainer = Color(0xFFD3E4FF),
                    tertiary = Color(0xFFA5CEDB), onTertiary = Color(0xFF08363F),
                    tertiaryContainer = Color(0xFF264F59), onTertiaryContainer = Color(0xFFD0E7F0),
                    background = Color(0xFF101417), onBackground = Color(0xFFE1E2E5),
                    surface = Color(0xFF101417), onSurface = Color(0xFFE1E2E5),
                    surfaceVariant = Color(0xFF41474D), onSurfaceVariant = Color(0xFFC1C7CE),
                    outline = Color(0xFF8B9198), outlineVariant = Color(0xFF41474D),
                    inverseSurface = Color(0xFFE1E2E5), inverseOnSurface = Color(0xFF2E3133)
                )
            } else {
                colorSchemeAzul
            }
            SideEffect {
                window.statusBarColor = android.graphics.Color.parseColor(
                    if (modoOscuro) "#101417" else "#1565C0"
                )
            }
            MaterialTheme(colorScheme = colorSchemeActual) {
                val horaNotifFormato = remember { SimpleDateFormat("dd/MM HH:mm", Locale("es", "MX")) }
                val notificacionesApp = remember {
                    mutableStateListOf<NotificacionApp>().apply {
                        // Detalle del cierre (para diagnosticar): modelo/Android + el error. El banner de arriba solo dice que hubo un cierre.
                        previousCrash?.let { add(NotificacionApp("La app tuvo un cierre inesperado.\nAndroid ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT}) · ${android.os.Build.MODEL}\n\n" + it.take(3000), horaNotifFormato.format(Date()))) }
                        avisoBajada?.let { add(NotificacionApp(it, horaNotifFormato.format(Date()))) }
                    }
                }
                // El banner arriba SOLO se usa para el cierre inesperado de la app. Los errores de
                // sincronización (sin internet, etc.) van directo al área de Notificaciones (el contador
                // del menú) sin interrumpir la pantalla.
                val scopeAvisos = rememberCoroutineScope()
                var bannerCartucho by remember { mutableStateOf<AvisoCartucho?>(null) } // aviso de cartucho (con botón para cambiar)
                var bannerMensaje by remember { mutableStateOf<String?>(if (previousCrash != null) "La app tuvo un cierre inesperado. Abre Notificaciones para ver el detalle." else null) }
                fun agregarNotificacion(mensaje: String) {
                    if (notificacionesApp.firstOrNull()?.mensaje == mensaje) return // sin repetidas seguidas (auto-sync cada pocos minutos)
                    notificacionesApp.add(0, NotificacionApp(mensaje, horaNotifFormato.format(Date())))
                    while (notificacionesApp.size > 50) notificacionesApp.removeAt(notificacionesApp.lastIndex)
                }
                var signedIn by remember { mutableStateOf(hasSignedInAccount(this)) }
                if (!signedIn) { LoginScreen(onSignedIn = { signedIn = true }); return@MaterialTheme }
                val navController = rememberNavController()
                val coroutineScope = rememberCoroutineScope()
                val matrizVm: MatrizViewModel = viewModel(factory = factory)
                val paseVm: PaseCarteraViewModel = viewModel(factory = factory)
                val solicitudVm: SolicitudViewModel = viewModel(factory = factory)
                val filtroVm: FiltroFechaViewModel = viewModel(factory = factory)
                val filtroSemanalVm: FiltroSemanalViewModel = viewModel(factory = factory)
                val filtrarVm: FiltrarViewModel = viewModel(factory = factory)
                val controlVm: ControlViewModel = viewModel(factory = factory)
                val sem6Vm: Sem6ViewModel = viewModel(factory = factory)
                val smsVm: SmsViewModel = viewModel(factory = factory)
                val callVm: CallViewModel = viewModel(factory = factory)
                LaunchedEffect(Unit) {
                    matrizVm.avisoCartucho.collect { a ->
                        agregarNotificacion("Cartucho ${a.cartucho}: llevas ${a.visitas} visitas. Cambia al cartucho ${a.cartucho + 1} para no olvidarlo (Mapa → Cambiar a ${a.cartucho + 1}).")
                        bannerCartucho = a
                    }
                }
                val bloqueVm: BloqueHorarioViewModel = viewModel(factory = factory)
                val plantillaVm: PlantillaSmsViewModel = viewModel(factory = factory)
                val rutaIAVm: RutaIAViewModel = viewModel(factory = factory)
                val diagnosticoVm: DiagnosticoViewModel = viewModel(factory = factory)
                val penalizacionVm: PenalizacionViewModel = viewModel(factory = factory)
                val comisionVm: ComisionViewModel = viewModel(factory = factory)
                val bolsaGerenciaVm: BolsaGerenciaViewModel = viewModel(factory = factory)
                var searchInput by remember { mutableStateOf("") }
                var searchQuery by remember { mutableStateOf("") }
                var infoQueryPendiente by remember { mutableStateOf<String?>(null) } // búsqueda que se lleva a Información desde el aviso
                var mapaOpenId by remember { mutableStateOf<String?>(null) }
                // snapshotFlow: lee searchInput fuera de la composición. Antes cada tecla recomponía TODA la
                // pantalla (NavHost incluido) solo para reiniciar el temporizador.
                LaunchedEffect(Unit) { snapshotFlow { searchInput }.collectLatest { delay(180); searchQuery = it } }
                var buscandoPorFoto by remember { mutableStateOf(false) }
                var mostrarSelectorFotoBusqueda by remember { mutableStateOf(false) }
                var fotoBusquedaUri by remember { mutableStateOf<Uri?>(null) }
                var isRefreshing by remember { mutableStateOf(false) }
                // Última sincronización y último reporte de dispositivo (ms). Evitan repetir trabajo pesado
                // (red + Room + workers) cada vez que se cambia de app o se vuelve a abrir.
                var ultimaSync by remember { mutableStateOf(0L) }
                var ultimoReporte by remember { mutableStateOf(0L) }
                fun refreshData(minIntervaloMs: Long = 0L) {
                    if (isRefreshing) return
                    if (minIntervaloMs > 0 && System.currentTimeMillis() - ultimaSync < minIntervaloMs) return
                    isRefreshing = true
                    ultimaSync = System.currentTimeMillis()
                    coroutineScope.launch {
                        try {
                            if (System.currentTimeMillis() - container.backupManager.lastLocalTime() > 6 * 60 * 60 * 1000L) {
                                runCatching { container.backupManager.createBackup("antes_sync", uploadDrive = false) } // a Drive lo sube el respaldo periódico
                            }
                            container.repository.refreshAll()
                            runCatching { container.driveCloudSync.sincronizarTodo(silencioso = true) }
                            ContactosGoogleSync.dispararAutomaticoSiAplica(this@MainActivity)
                        } catch (e: Exception) {
                            val detalle = e.message.orEmpty()
                            val sinRed = listOf("Unable to resolve host", "No address associated", "timeout", "timed out", "Failed to connect", "Network is unreachable", "UnknownHost")
                                .any { detalle.contains(it, ignoreCase = true) }
                            agregarNotificacion(
                                if (sinRed || detalle.isBlank()) "Sin conexión: se muestran los datos guardados en el teléfono."
                                else "Error de sincronización: $detalle"
                            )
                        }
                        // Después de actualizar Room, deja programado el backfill de fotos. Si no hay red,
                        // WorkManager espera automáticamente hasta que vuelva la conectividad.
                        ClientImageSyncWorker.enqueue(this@MainActivity)
                        SmsStatusWorker.programarAhora(this@MainActivity)
                        // El reporte del dispositivo son ~5 llamadas a Sheets: una vez por hora basta.
                        if (System.currentTimeMillis() - ultimoReporte > 60 * 60 * 1000L) {
                            ultimoReporte = System.currentTimeMillis()
                            try { container.repository.reportarDispositivo(DeviceInfo.androidId(container.context), DeviceInfo.modelo(), DeviceInfo.buildId) } catch (e: Exception) { }
                        }
                        isRefreshing = false
                    }
                }
                // Primera sincronización con un respiro: la app pinta y responde primero con los datos locales
                // (Room) y la red arranca después, sin competir con la primera pantalla.
                LaunchedEffect(signedIn) { delay(1200); refreshData() }
                val lifecycleOwner = androidx.compose.ui.platform.LocalLifecycleOwner.current
                // Antes el auto-sync cada 3 minutos vivía en un LaunchedEffect(signedIn) suelto,
                // que sigue corriendo mientras el proceso de la Activity esté vivo -- incluye con
                // la pantalla apagada o la app en segundo plano, porque Compose no pausa una
                // composición solo porque la Activity pasó a background. Resultado: sincronizaba
                // con Sheets (red + CPU) cada 3 minutos sin parar, gastando batería y datos aun
                // sin estar usando la app. Ahora el mismo DisposableEffect que ya escuchaba
                // ON_RESUME también arranca/cancela ese bucle en ON_START/ON_STOP, así que se
                // pausa solo al salir de la app y se retoma al volver a primer plano.
                DisposableEffect(lifecycleOwner, signedIn) {
                    var pollingJob: kotlinx.coroutines.Job? = null
                    val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                        when (event) {
                            androidx.lifecycle.Lifecycle.Event.ON_RESUME -> if (signedIn) refreshData(minIntervaloMs = 60_000L)
                            androidx.lifecycle.Lifecycle.Event.ON_START -> {
                                if (signedIn && pollingJob == null) {
                                    pollingJob = coroutineScope.launch {
                                        while (true) { delay(3 * 60 * 1000L); refreshData() }
                                    }
                                }
                            }
                            androidx.lifecycle.Lifecycle.Event.ON_STOP -> {
                                pollingJob?.cancel(); pollingJob = null
                            }
                            else -> {}
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { pollingJob?.cancel(); lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { if (!it.values.all { p -> p }) Toast.makeText(this, "Permisos necesarios", Toast.LENGTH_SHORT).show() }
                fun procesarFotoBusqueda(uri: Uri?) {
                    if (uri == null) return
                    buscandoPorFoto = true
                    coroutineScope.launch {
                        val nombre = extraerNombreDeImagen(this@MainActivity, uri); buscandoPorFoto = false
                        if (nombre.isNullOrBlank()) Toast.makeText(this@MainActivity, "No se detectó un nombre en la foto, intenta con otra más clara", Toast.LENGTH_LONG).show()
                        else { searchInput = nombre; searchQuery = nombre }
                    }
                }
                val ocrTakePictureLauncher = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { success -> if (success) procesarFotoBusqueda(fotoBusquedaUri) }
                val ocrPickImageLauncher = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri -> procesarFotoBusqueda(uri) }
                val vozBusquedaLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
                    val texto = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
                    if (!texto.isNullOrBlank()) { searchInput = texto; searchQuery = texto }
                }
                fun iniciarBusquedaPorVoz() {
                    val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                        putExtra(RecognizerIntent.EXTRA_LANGUAGE, "es-MX"); putExtra(RecognizerIntent.EXTRA_PROMPT, "Di el nombre a buscar")
                    }
                    try { vozBusquedaLauncher.launch(intent) } catch (e: ActivityNotFoundException) { Toast.makeText(this, "Este dispositivo no tiene reconocimiento de voz instalado", Toast.LENGTH_LONG).show() }
                }
                if (mostrarSelectorFotoBusqueda) {
                    AlertDialog(onDismissRequest = { mostrarSelectorFotoBusqueda = false }, title = { Text("Buscar con foto") },
                        text = { Text("Toma una foto o elige una de la galería. Se leerá el texto para buscar por nombre.") },
                        confirmButton = { TextButton(onClick = {
                            mostrarSelectorFotoBusqueda = false
                            val photoFile = File(getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES), "busqueda_${System.currentTimeMillis()}.jpg")
                            val uri = FileProvider.getUriForFile(this@MainActivity, "com.example.matrizapp.fileprovider", photoFile); fotoBusquedaUri = uri; ocrTakePictureLauncher.launch(uri)
                        }) { Text("Cámara") } },
                        dismissButton = { TextButton(onClick = { mostrarSelectorFotoBusqueda = false; ocrPickImageLauncher.launch("image/*") }) { Text("Galería") } })
                }
                LaunchedEffect(Unit) {
                    val permisos = mutableListOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO, Manifest.permission.ACCESS_FINE_LOCATION)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) permisos.add(Manifest.permission.POST_NOTIFICATIONS)
                    permLauncher.launch(permisos.toTypedArray())
                }
                val drawerState = rememberDrawerState(DrawerValue.Closed)
                val lastSyncLabel = if (isRefreshing) "Sincronizando…" else "Lista"
                val navBackStackEntryForDrawer by navController.currentBackStackEntryAsState()
                val currentRouteForDrawer = navBackStackEntryForDrawer?.destination?.route ?: Screen.Matriz.route
                LaunchedEffect(currentRouteForDrawer) { val pend = infoQueryPendiente; infoQueryPendiente = null; searchInput = pend.orEmpty(); searchQuery = pend.orEmpty() }
                val backfillCuEnProgreso by matrizVm.backfillCuEnProgreso.collectAsState()
                val backfillCuResultado by matrizVm.backfillCuResultado.collectAsState()
                LaunchedEffect(backfillCuResultado) {
                    backfillCuResultado?.let { Toast.makeText(this@MainActivity, it, Toast.LENGTH_LONG).show(); matrizVm.limpiarBackfillCuResultado() }
                }
                val ticketPagoEnProgreso by filtroVm.ticketPagoEnProgreso.collectAsState()
                val ticketPagoResultado by filtroVm.ticketPagoResultado.collectAsState()
                val ticketPendiente by filtroVm.ticketPendiente.collectAsState()
                ticketPendiente?.let { pendiente ->
                    TicketMontoDialog(
                        pendiente = pendiente,
                        onConfirmar = { monto, nombre -> filtroVm.confirmarMontoTicket(monto, nombre) { sem6Vm.cargar() } },
                        onCancelar = { filtroVm.cancelarTicketPendiente() }
                    )
                }
                LaunchedEffect(ticketPagoResultado) {
                    ticketPagoResultado?.let { Toast.makeText(this@MainActivity, it, Toast.LENGTH_LONG).show(); filtroVm.limpiarTicketPagoResultado() }
                }
                AppNavigationDrawer(currentRoute = currentRouteForDrawer, lastSyncTime = lastSyncLabel, isSyncing = isRefreshing,
                    onNavigate = { route -> navController.navigate(route) { popUpTo(navController.graph.findStartDestination().id) { saveState = true }; launchSingleTop = true; restoreState = true } },
                    onSyncClick = { refreshData() }, drawerState = drawerState,
                    backfillCuEnProgreso = backfillCuEnProgreso,
                    onBackfillCuClick = { matrizVm.backfillCuFaltantes(this@MainActivity) },
                    ticketPagoEnProgreso = ticketPagoEnProgreso,
                    onTicketFotoSeleccionada = { uri -> filtroVm.registrarPagoDesdeTicket(this@MainActivity, uri) { sem6Vm.cargar() } },
                    notificacionesAppCount = notificacionesApp.size) {
                    Scaffold(topBar = {
                        TopAppBar(title = {
                            TextField(
                                value = searchInput,
                                onValueChange = { searchInput = it },
                                placeholder = {
                                    Text(
                                        "Buscar en ${screenTitleFor(currentRouteForDrawer)}...",
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent)
                            )
                        }, navigationIcon = {
                            IconButton(onClick = { coroutineScope.launch { drawerState.open() } }) {
                                Icon(Icons.Default.Menu, contentDescription = "Menú")
                            }
                        }, actions = {
                            if (searchInput.isNotEmpty()) IconButton(onClick = { searchInput = ""; searchQuery = "" }) { Icon(Icons.Default.Close, contentDescription = "Limpiar búsqueda") }
                            if (buscandoPorFoto) CircularProgressIndicator(modifier = Modifier.size(20.dp).padding(end = 8.dp), strokeWidth = 2.dp)
                            else { IconButton(onClick = { mostrarSelectorFotoBusqueda = true }) { Icon(Icons.Default.CameraAlt, contentDescription = "Buscar con foto") }; IconButton(onClick = { iniciarBusquedaPorVoz() }) { Icon(Icons.Default.Mic, contentDescription = "Buscar por voz") } }
                            when (currentRouteForDrawer) {
                                Screen.Matriz.route -> { val orden by matrizVm.orden.collectAsState(); OrdenSelectorButton(orden = orden, onOrdenChange = { o, loc -> matrizVm.setOrden(o, loc) }) }
                                Screen.FiltroFecha.route -> { val orden by filtroVm.orden.collectAsState(); val soloPagados by filtroVm.soloPagados.collectAsState(); FiltroFechaOrdenButton(orden = orden, onOrdenChange = { o, loc -> filtroVm.setOrden(o, loc) }, soloPagados = soloPagados, onToggleSoloPagados = { filtroVm.toggleSoloPagados() }) }
                                Screen.Sem6.route -> { val orden by sem6Vm.orden.collectAsState(); OrdenSelectorButton(orden = orden, onOrdenChange = { o, loc -> sem6Vm.setOrden(o, loc) }) }
                                Screen.Solicitud.route -> { val orden by solicitudVm.orden.collectAsState(); OrdenSelectorButton(orden = orden, onOrdenChange = { o, loc -> solicitudVm.setOrden(o, loc) }) }
                                else -> IconButton(onClick = { refreshData() }) { if (isRefreshing) CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp) else Icon(Icons.Default.Sync, contentDescription = "Sincronizar") }
                            }
                        })
                    }) { innerPadding ->
                        Column(modifier = Modifier.fillMaxSize()) {
                            // Al llegar a 20 visitas en el cartucho activo: aviso con botón para cambiar de cartucho.
                            bannerCartucho?.let { aviso ->
                                Surface(
                                    tonalElevation = 4.dp, color = MaterialTheme.colorScheme.tertiaryContainer,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), shape = MaterialTheme.shapes.small
                                ) {
                                    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.Notifications, contentDescription = null, modifier = Modifier.size(20.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text("Cartucho ${aviso.cartucho}: ${aviso.visitas} visitas. Cambia al cartucho ${aviso.cartucho + 1} para no olvidarlo.", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                        TextButton(onClick = {
                                            val dao = container.database.visitaMapaDao()
                                            scopeAvisos.launch(kotlinx.coroutines.Dispatchers.IO) { dao.asegurarCartuchoDia(aviso.dia); dao.setCartuchoActivo(aviso.dia, aviso.cartucho + 1) }
                                            androidx.core.app.NotificationManagerCompat.from(this@MainActivity).cancel(CartuchoAviso.NOTIF_ID)
                                            bannerCartucho = null
                                        }) { Text("Cambiar a ${aviso.cartucho + 1}") }
                                        IconButton(onClick = { bannerCartucho = null }, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Default.Close, contentDescription = "Cerrar aviso", modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                            // Búsqueda general: si lo que escribes en la barra también está en Información (título, texto,
                            // nombre de archivo o contenido de fotos/PDF), avisa y deja saltar a esas notas.
                            val notasInfo by remember { container.database.informacionDao().observarTodas() }.collectAsState(initial = emptyList())
                            val indiceInfo = remember(notasInfo) { construirIndiceInfo(notasInfo) }
                            val coincidenciasInfo by androidx.compose.runtime.produceState(initialValue = 0, indiceInfo, searchQuery, currentRouteForDrawer) {
                                value = if (searchQuery.length < 3 || currentRouteForDrawer == Screen.Informacion.route) 0
                                        else kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { buscarInformacion(searchQuery, indiceInfo).size }
                            }
                            if (coincidenciasInfo > 0) {
                                Surface(tonalElevation = 2.dp, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), shape = MaterialTheme.shapes.small) {
                                    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 2.dp, bottom = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Icon(Icons.Default.MenuBook, contentDescription = null, modifier = Modifier.size(20.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(if (coincidenciasInfo == 1) "Información: 1 nota coincide" else "Información: $coincidenciasInfo notas coinciden", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                        TextButton(onClick = { infoQueryPendiente = searchQuery; navController.navigate(Screen.Informacion.route) { launchSingleTop = true } }) { Text("Ver") }
                                    }
                                }
                            }
                            bannerMensaje?.let { message ->
                                Surface(
                                    tonalElevation = 2.dp,
                                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
                                    shape = MaterialTheme.shapes.small
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(Icons.Default.Notifications, contentDescription = "Notificación de la app", modifier = Modifier.size(20.dp))
                                        Spacer(Modifier.width(8.dp))
                                        Text(message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                                        IconButton(onClick = { bannerMensaje = null }, modifier = Modifier.size(32.dp)) {
                                            Icon(Icons.Default.Close, contentDescription = "Cerrar notificación", modifier = Modifier.size(18.dp))
                                        }
                                    }
                                }
                            }
                            NavHost(
                                navController, Screen.Matriz.route, Modifier.weight(1f).padding(innerPadding),
                                // Sin el fundido por defecto (700 ms): cambiar de hoja se siente inmediato.
                                enterTransition = { androidx.compose.animation.EnterTransition.None },
                                exitTransition = { androidx.compose.animation.ExitTransition.None },
                                popEnterTransition = { androidx.compose.animation.EnterTransition.None },
                                popExitTransition = { androidx.compose.animation.ExitTransition.None }
                            ) {
                            composable(Screen.Matriz.route) { MatrizScreen(matrizVm, searchQuery, initialOpenId = mapaOpenId, onInitialOpenConsumed = { mapaOpenId = null }) }
                            composable(Screen.PaseCartera.route) { PaseCarteraScreen(paseVm, searchQuery) }
                            composable(Screen.Solicitud.route) { SolicitudScreen(solicitudVm, searchQuery) }
                            composable(Screen.FiltroFecha.route) { FiltroFechaScreen(filtroVm, container.notificacionesHelper, searchQuery) }
                            composable(Screen.FiltroSemanal.route) { FiltroSemanalScreen(filtroSemanalVm, container.notificacionesHelper, searchQuery) }
                            composable(Screen.Filtrar.route) { FiltrarScreen(filtrarVm, searchQuery) }
                            composable(Screen.Control.route) {
                                ControlScreen(
                                    onNavigateToPenalizacion = { navController.navigate(Screen.Penalizacion.route) },
                                    onNavigateToComision = { navController.navigate(Screen.Comision.route) },
                                    onNavigateToAvance = { navController.navigate(Screen.Avance.route) },
                                    onNavigateToBolsaGerencia = { navController.navigate(Screen.BolsaGerencia.route) }
                                )
                            }
                            composable(Screen.Penalizacion.route) { PenalizacionScreen(penalizacionVm) }
                            composable(Screen.Comision.route) {
                                val velocidadActual by penalizacionVm.item.collectAsState()
                                ComisionScreen(comisionVm, metaPlan = velocidadActual.plan100, totalCobrado = velocidadActual.total)
                            }
                            composable(Screen.Avance.route) { AvanceScreen(controlVm) }
                            composable(Screen.BolsaGerencia.route) {
                                val velocidadActual by penalizacionVm.item.collectAsState()
                                BolsaGerenciaScreen(bolsaGerenciaVm, totalCobradoVelocidades = velocidadActual.total)
                            }
                            composable(Screen.Ubi.route) { UbiScreen(matrizVm) }
                            composable(Screen.Mapa.route) { MapaScreen(container.database.matrizDao(), container.database.visitaMapaDao(), onOpenMatriz = { id -> mapaOpenId = id; navController.navigate(Screen.Matriz.route) { launchSingleTop = true } }) }
                            composable(Screen.Sem6.route) { Sem6Screen(sem6Vm, searchQuery, onOpenMatriz = { id -> mapaOpenId = id; navController.navigate(Screen.Matriz.route) { launchSingleTop = true } }) }
                            composable(Screen.Sms.route) { SmsScreen(smsVm, onNavigateToStatus = { navController.navigate(Screen.SmsStatus.route) }) }
                            composable(Screen.SmsStatus.route) { SmsStatusScreen(onBack = { navController.popBackStack() }) }
                            composable(Screen.Llamadas.route) { CallScreen(callVm) }
                            composable(Screen.BloquesLlamada.route) { BloqueHorarioScreen(bloqueVm) }
                            composable(Screen.SeguimientoPorDia.route) { SeguimientoPorDiaScreen(onAbrirPlantillas = { navController.navigate(Screen.PlantillasSms.route) }) }
                            composable(Screen.PlantillasSms.route) { PlantillaSmsScreen(plantillaVm) }
                            composable(Screen.RutaIA.route) { RutaIAScreen(rutaIAVm, matrizVm, searchQuery) }
                            composable(Screen.Diagnostico.route) { DiagnosticoScreen(diagnosticoVm) }
                            composable(Screen.Notificaciones.route) { NotificacionesAppScreen(notificacionesApp, onLimpiar = { notificacionesApp.clear() }) }
                            composable(Screen.ExportarMatriz.route) { ExportarMatrizScreen(matrizVm) }
                            composable(Screen.Backup.route) { BackupScreen(container.backupManager) }
                            composable(Screen.Informacion.route) { InformacionScreen(container.database.informacionDao(), searchQuery) }
                            composable(Screen.ContactosGoogle.route) { ContactosGoogleScreen(matrizVm) }
                        }
                        }
                    }
                }
            }
        }
    }
}
sealed class Screen(val route: String, val title: String, val icon: ImageVector) {
    object Matriz : Screen("matriz", "Matriz", Icons.Default.TableChart)
    object PaseCartera : Screen("pase", "Planes", Icons.Default.AccountBalanceWallet)
    object Solicitud : Screen("solicitud", "Solicitud", Icons.Default.Assignment)
    object FiltroFecha : Screen("filtro", "Filtro Fecha", Icons.Default.DateRange)
    object FiltroSemanal : Screen("filtro_semanal", "Filtro Semanal", Icons.Default.CalendarViewWeek)
    object Filtrar : Screen("filtrar", "Filtrar", Icons.Default.FilterAlt)
    object Control : Screen("control", "Control", Icons.Default.BarChart)
    object Ubi : Screen("ubi", "Ubi", Icons.Default.Map)
    object Mapa : Screen("mapa", "Mapa", Icons.Default.Map)
    object ContactosGoogle : Screen("contactos_google", "Contactos Google", Icons.Default.Contacts)
    object Sem6 : Screen("sem6", "Semana 6", Icons.Default.Visibility)
    object Sms : Screen("sms", "SMS", Icons.Default.Send)
    object SmsStatus : Screen("sms_status", "SMS por Status APP", Icons.Default.Sms)
    object Llamadas : Screen("llamadas", "Llamadas", Icons.Default.Call)
    object BloquesLlamada : Screen("bloques_llamada", "Bloques de horario", Icons.Default.Schedule)
    object SeguimientoPorDia : Screen("seguimiento_por_dia", "Seguimiento Por Día", Icons.Default.CalendarToday)
    object PlantillasSms : Screen("plantillas_sms", "Plantillas de SMS", Icons.Default.Message)
    object RutaIA : Screen("ruta_ia", "Ruta IA", Icons.Default.Route)
    object Diagnostico : Screen("diagnostico", "Diagnóstico", Icons.Default.BugReport)
    object Notificaciones : Screen("notificaciones_app", "Notificaciones", Icons.Default.Notifications)
    object ExportarMatriz : Screen("exportar_matriz", "Exportar Matriz", Icons.Default.FileDownload)
    object Backup : Screen("backup", "Backup", Icons.Default.Backup)
    object Informacion : Screen("informacion", "Información", Icons.Default.MenuBook)
    // Submenú de Control (no tienen entrada propia en el drawer -- solo se llega desde las
    // tarjetas dentro de ControlScreen: Penalización, Comisión, Avance, Bolsa Gerencia).
    object Penalizacion : Screen("penalizacion", "Tabla de Velocidades", Icons.Default.BarChart)
    object Comision : Screen("comision", "Comisión Individual", Icons.Default.BarChart)
    object Avance : Screen("avance", "Requerido Pisado", Icons.Default.BarChart)
    object BolsaGerencia : Screen("bolsa_gerencia", "Bolsa Gerencial", Icons.Default.BarChart)
}

/** Nombre de la pantalla actual para mostrarlo tenue en la barra superior -- así siempre se ve
 * en cuál hoja/pantalla estás (Matriz, Filtro Fecha, Pase, etc.), cosa que antes no se mostraba. */
fun screenTitleFor(route: String): String = listOf(
    Screen.Matriz, Screen.PaseCartera, Screen.Solicitud, Screen.FiltroFecha, Screen.FiltroSemanal, Screen.Filtrar,
    Screen.Control, Screen.Ubi, Screen.Mapa, Screen.ContactosGoogle, Screen.Sem6, Screen.Sms, Screen.SmsStatus, Screen.Llamadas, Screen.BloquesLlamada, Screen.SeguimientoPorDia,
    Screen.PlantillasSms, Screen.RutaIA, Screen.Diagnostico, Screen.ExportarMatriz, Screen.Backup, Screen.Informacion, Screen.Penalizacion,
    Screen.Comision, Screen.Avance, Screen.BolsaGerencia
).find { it.route == route }?.title ?: ""
