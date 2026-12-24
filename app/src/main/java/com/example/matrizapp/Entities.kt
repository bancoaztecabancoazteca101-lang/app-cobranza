package com.example.matrizapp
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "matriz_table")
data class MatrizEntity(
    @PrimaryKey val id: String,
    val nombre: String, val semana: String, val requisito: String, val numTT: String,
    val ref1: String, val ref2: String, var observaciones: String?, var estado: String,
    val ubicacion: String?, var imagenUrl: String?, var imagenUrl2: String?, val fecha: Long?, val hora: String?,
    val ruta: String?, val folioP: String?,
    val descuentoPago: String? = null, val descuentoAhorro: String? = null,
    // Campos 100% locales (no existen en el Sheet): ver MatrizDao.actualizarDesdeSheet().
    val ref3: String? = null, val ref4: String? = null, val diaPago: String? = null, val domicilioLaboral: String? = null,
    // Días de atraso (OCR/manual) y días de apertura (calculados contra el lunes de la semana): 100% locales, no existen en el Sheet.
    val diasAtraso: String? = null, val diasApertura: String? = null,
    // Monto cobrado leído del ticket de cobranza (foto), 100% local -- ver FiltroFechaViewModel.registrarPagoDesdeTicket.
    val montoCobrado: Double? = null,
    val isDirty: Boolean = false, val lastSync: Long = System.currentTimeMillis(),
    val descuentoPendiente: Boolean = false
)

/** Registro local de cada ticket leído por OCR desde Filtro Fecha. 100% local. */
@Entity(tableName = "ticket_pago_table")
data class TicketPagoEntity(
    @PrimaryKey val id: String,
    val fecha: Long,
    val nombre: String?,
    val cu: String?,
    val monto: Double
)

/** Copia independiente de un registro de Matriz cuando su status pasa a "PASE" -- MISMOS
 * campos que MatrizEntity para tener paridad total de UI/funciones, pero es una tabla
 * completamente aparte: una vez copiado, editar aquí NUNCA toca matriz_table y viceversa.
 * `origenMatrizId` guarda de qué registro de Matriz vino, solo para no duplicar la copia (no
 * se usa para sincronizar cambios de vuelta). */
@Entity(tableName = "pase_cartera_table")
data class PaseEntity(
    @PrimaryKey val id: String,
    val nombre: String, val semana: String, val requisito: String, val numTT: String,
    val ref1: String, val ref2: String, var observaciones: String?, var estado: String,
    val ubicacion: String?, var imagenUrl: String?, var imagenUrl2: String?, val fecha: Long?, val hora: String?,
    val ruta: String?, val folioP: String?, val origenMatrizId: String,
    val contiene: String? = null, val capitales: String? = null,
    val isDirty: Boolean = false, val lastSync: Long = System.currentTimeMillis()
)

@Entity(tableName = "solicitud_table")
data class SolicitudEntity(
    @PrimaryKey val id: String,
    val nombre: String, val numero: String?, val sucursal: String?,
    val ubicacionRaw: String?, val imageUrl: String?, val imageUrl2: String?,
    val nombreRef1: String?, val ref1: String?, val nombreRef2: String?, val ref2: String?,
    var observaciones: String?, var audioUrl: String?, var estado: String,
    val imageUrl3: String? = null, val imageUrl4: String? = null,
    val gestorAsignado: String = "Flores", val fechaHora: Long? = null,
    val isDirty: Boolean = false, val lastSync: Long = System.currentTimeMillis()
)

@Entity(tableName = "filtro_fecha_table")
data class FiltroFechaEntity(
    @PrimaryKey val id: String,
    val nombre: String, var estado: String, val observaciones: String?,
    val numTT: String, val fecha: Long, val hora: String?,
    val imagenUrl: String? = null,
    val ref1: String? = null, val ref2: String? = null, val ubicacion: String? = null,
    val req: String? = null,
    val isDirty: Boolean = false, val lastSync: Long = System.currentTimeMillis()
)

@Entity(tableName = "filtrar_table")
data class FiltrarEntity(
    @PrimaryKey val id: String,
    val nombre: String, val semana: String, val requerido: String, val numTT: String,
    /** Bloque de texto pre-formateado con los 7 pares Nombre/Referencia, uno por linea. */
    val referencias: String?,
    var observaciones: String?, var estado: String, val ubicacion: String?,
    val imagen: String?, val fecha: Long?, val hora: String?,
    val isDirty: Boolean = false, val lastSync: Long = System.currentTimeMillis()
)

@Entity(tableName = "control_table")
data class ControlEntity(
    @PrimaryKey val semana: String,
    val requerido: String,
    val lastSync: Long = System.currentTimeMillis()
)

/** Catálogo local de sucursales/lugares de pago (Elektra, Banco Azteca, OXXO, etc.) para la
 * zona de trabajo -- se llena por sync desde la hoja "Catálogo Canales Pago" (poblada por un
 * script de Apps Script que sí puede hablarle a Overpass sin el problema de red del teléfono
 * en campo, ver AppsScript/SincronizarCanalesPago.gs). Guarda los datos crudos (nombre/empresa
 * como posible brand/operator, dirección ya armada como texto) -- la clasificación
 * (Elektra/OXXO/etc, Principal/Afiliado) se hace en PaymentChannels.kt con classifyChannel(),
 * igual que antes con los datos que venían directo de Overpass, para no duplicar esa lógica. */
@Entity(tableName = "canal_pago_table")
data class CanalPagoEntity(
    @PrimaryKey val id: String,
    val nombre: String,
    val empresa: String?,
    val direccion: String?,
    val lat: Double,
    val lng: Double,
    val lastSync: Long = System.currentTimeMillis()
)

/** Datos que Diego captura A MANO cada semana para su reporte "Penalización" (Tabla
 * Velocidades) -- 100% local, no viene de ningún Google Sheet ni depende de su cuenta de
 * Google. Fila única (id fijo = 1): no hay una fila por gestor, solo la suya. Guarda los
 * valores crudos que él teclea; las fórmulas (%3-6, $ Arriba, Reque a favor, Pérdida, Me
 * faltan $, Meta diaria, Déficit o exceden) se calculan en Kotlin -- ver
 * VelocidadEntity.calcular() en PenalizacionViewModel.kt para el mapeo exacto, confirmado
 * por Diego con capturas de pantalla de las fórmulas reales de Sheets (sesión 16/09/2026). */
@Entity(tableName = "velocidad_table")
data class VelocidadEntity(
    @PrimaryKey val id: Int = 1,
    val rk: String = "",
    val plan100: Double = 0.0,
    val total: Double = 0.0,
    val reque36: Double = 0.0, val monto36: Double = 0.0,
    val cuPase: Int = 0, val capital: Double = 0.0,
    val diasOp: Int = 6,
    val lastUpdate: Long = System.currentTimeMillis()
)

/** Datos que Diego captura A MANO para el reporte "Comisión" (submenú de Control) -- 100%
 * local, sin fórmula de negocio: por cada segmento de semana de atraso (1-2, 3, 4-6, 7-9)
 * teclea lo cobrado "al momento" (directo) y lo cobrado "indirecta", más la meta del periodo.
 * Fila única (id fijo = 1), mismo patrón que VelocidadEntity/Penalización. Ver
 * ComisionEntity.calcular() en ComisionViewModel.kt para el Total por fila y el % de avance. */
@Entity(tableName = "comision_table")
data class ComisionEntity(
    @PrimaryKey val id: Int = 1,
    val momento12: Double = 0.0, val indirecta12: Double = 0.0,
    val momento3: Double = 0.0, val indirecta3: Double = 0.0,
    val momento46: Double = 0.0, val indirecta46: Double = 0.0,
    val momento79: Double = 0.0, val indirecta79: Double = 0.0,
    val meta: Double = 0.0,
    val lastUpdate: Long = System.currentTimeMillis()
)

/** Datos que Diego captura A MANO para el reporte "Bolsa Gerencia" (4to submenú de Control,
 * 18/09/2026) -- 100% local, nada se extrae de Sheets ni de ningún lado. Fila única (id fijo =
 * 1), mismo patrón que ComisionEntity/VelocidadEntity. Ver BolsaGerenciaEntity.calcular() en
 * BolsaGerenciaViewModel.kt para las fórmulas (Bolsa de la Gerencia, Bolsa a Repartir, %
 * Cumplimiento 1 a 9, Comisión) y la condición de liberación (85% mínimo de cumplimiento del
 * plan, si no la comisión es $0). */
@Entity(tableName = "bolsa_gerencia_table")
data class BolsaGerenciaEntity(
    @PrimaryKey val id: Int = 1,
    val cobranzaGerencia: Double = 0.0,
    val cumplimientoPlan: Double = 0.0,
    val montoBase: Double = 0.0,
    val numeroGestores: Int = 0,
    val cobranza1a9Gestor: Double = 0.0,
    val cobranza1a9Gerencia: Double = 0.0,
    val lastUpdate: Long = System.currentTimeMillis()
)

/** Visita registrada en el día para el Mapa. Una visita = el colaborador cambió el status u observaciones
 * de un cliente, o se registró su pago (ticket). Un cliente cuenta UNA vez por día. Guarda nombre y
 * coordenadas en la propia fila (no depende de que el registro siga existiendo). 100% local: no se sincroniza
 * con Google Sheets. [clave] = "M:<id>" (Matriz) o "S6:<id>" (Semana 6). */
@Entity(tableName = "visita_mapa_table", primaryKeys = ["clave", "fechaDia"])
data class VisitaMapaEntity(
    val clave: String,
    val fechaDia: Long,
    val nombre: String,
    val ubicacion: String,
    val matrizId: String?,
    // Cartucho de trabajo del día. Empieza en 1 y solo cambia cuando el gestor confirma el cambio.
    val cartucho: Int = 1,
    val timestamp: Long = System.currentTimeMillis()
)

/** Estado local del cartucho activo para cada día. Se guarda en Room para que también quede protegido
 * por Backup y sobreviva a actualizaciones/restauraciones. */
@Entity(tableName = "cartucho_dia_table")
data class CartuchoDiaEntity(
    @PrimaryKey val fechaDia: Long,
    val cartuchoActivo: Int = 1
)

/** Registro de Semana 6, 100% dentro de la app (reemplaza la hoja "Cont-Sem-NN" que llenaba el script de Apps Script
 * `guardarRegistroSemana6`). Una fila por cliente y por semana: [hoja] = "Cont-Sem-NN" (semana ISO). */
@Entity(tableName = "sem6_registro_table", primaryKeys = ["hoja", "id"])
data class Sem6RegistroEntity(
    val hoja: String,
    val id: String,
    val nombre: String,
    val sem: String = "6",
    val req: String = "",
    val cu: String = "",
    val ubicacion: String = "",
    val imagenUrl: String? = null,
    val colonia: String = "",
    val visitas: Int = 0,
    val ultimaFechaVisita: String = "",
    val numTT: String = "",
    val seContiene: String = "",
    val susceptible: String = "",
    val observaciones: String = "",
    val capital: String = "",
    val abono: String = "",
    val planes: String = "",
    val imagenUrl2: String? = null,
    val imagenUrl3: String? = null,
    val diaPago: String = "",
    val fotoTitular: String? = null,
    val tienePlan: String = "",
    val compromiso: String = ""
)

fun Sem6RegistroEntity.toItem() = Sem6Item(
    nombre = nombre, sem = sem, req = req, id = id, cu = cu, imagenUrl = imagenUrl, colonia = colonia, visitas = visitas,
    ultimaFechaVisita = ultimaFechaVisita, numTT = numTT, ubicacion = ubicacion, seContiene = seContiene,
    susceptible = susceptible, observaciones = observaciones, capital = capital, abono = abono,
    planes = planes, imagenUrl2 = imagenUrl2, imagenUrl3 = imagenUrl3, diaPago = diaPago, fotoTitular = fotoTitular, tienePlan = tienePlan, compromiso = compromiso
)

fun Sem6Item.toEntity(hoja: String) = Sem6RegistroEntity(
    hoja = hoja, id = id, nombre = nombre, sem = sem, req = req, cu = cu, ubicacion = ubicacion, imagenUrl = imagenUrl,
    colonia = colonia, visitas = visitas, ultimaFechaVisita = ultimaFechaVisita, numTT = numTT, seContiene = seContiene,
    susceptible = susceptible, observaciones = observaciones, capital = capital, abono = abono,
    planes = planes, imagenUrl2 = imagenUrl2, imagenUrl3 = imagenUrl3, diaPago = diaPago, fotoTitular = fotoTitular, tienePlan = tienePlan, compromiso = compromiso
)

/** Nota de la hoja Información (cursos, capacitaciones, información de la empresa). [adjuntos] es un JSON de AdjuntoInfo. */
@Entity(tableName = "informacion_table")
data class InformacionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val titulo: String,
    val texto: String,
    val adjuntos: String,
    val creado: Long,
    val actualizado: Long
)
