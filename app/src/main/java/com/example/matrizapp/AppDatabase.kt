package com.example.matrizapp
import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

/** Versión del esquema de Room. ÚNICO lugar donde se cambia: la usa @Database y el respaldo previo a abrir la base. */
const val DB_VERSION = 43

@Database(entities = [MatrizEntity::class, TicketPagoEntity::class, VisitaMapaEntity::class, PaseEntity::class, SolicitudEntity::class, FiltroFechaEntity::class, FiltrarEntity::class, ControlEntity::class, BloqueHorarioEntity::class, ContactoLogEntity::class, PlantillaSmsEntity::class, ConfiguracionAutomatizacionEntity::class, ReglaSemanaEntity::class, RutaIAEntity::class, RutaIAFiltroEntity::class, CanalPagoEntity::class, ContactoExtraEntity::class, VelocidadEntity::class, ComisionEntity::class, BolsaGerenciaEntity::class, CartuchoDiaEntity::class, Sem6RegistroEntity::class, InformacionEntity::class, RegistroContactosEntity::class], version = DB_VERSION, exportSchema = false)
abstract class AppDatabase : RoomDatabase() {
    abstract fun matrizDao(): MatrizDao
    abstract fun ticketPagoDao(): TicketPagoDao
    abstract fun sem6Dao(): Sem6Dao
    abstract fun visitaMapaDao(): VisitaMapaDao
    abstract fun paseDao(): PaseCarteraDao
    abstract fun solicitudDao(): SolicitudDao
    abstract fun filtroDao(): FiltroFechaDao
    abstract fun filtrarDao(): FiltrarDao
    abstract fun controlDao(): ControlDao
    abstract fun bloqueHorarioDao(): BloqueHorarioDao
    abstract fun contactoLogDao(): ContactoLogDao
    abstract fun plantillaSmsDao(): PlantillaSmsDao
    abstract fun configuracionAutomatizacionDao(): ConfiguracionAutomatizacionDao
    abstract fun reglaSemanaDao(): ReglaSemanaDao
    abstract fun rutaIADao(): RutaIADao
    abstract fun rutaIAFiltroDao(): RutaIAFiltroDao
    abstract fun canalPagoDao(): CanalPagoDao
    abstract fun contactoExtraDao(): ContactoExtraDao
    abstract fun velocidadDao(): VelocidadDao
    abstract fun comisionDao(): ComisionDao
    abstract fun bolsaGerenciaDao(): BolsaGerenciaDao
    abstract fun informacionDao(): InformacionDao
    abstract fun registroContactosDao(): RegistroContactosDao

    companion object {
        @Volatile private var INSTANCE: AppDatabase? = null
        private val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val tables = listOf("matriz_table", "pase_cartera_table", "solicitud_table", "filtro_fecha_table")
                tables.forEach { table ->
                    addColumnSafely(db, table, "isDirty", "INTEGER NOT NULL DEFAULT 0")
                    addColumnSafely(db, table, "lastSync", "INTEGER NOT NULL DEFAULT 0")
                }
            }
            private fun addColumnSafely(db: SupportSQLiteDatabase, table: String, col: String, type: String) {
                try { db.execSQL("ALTER TABLE $table ADD COLUMN $col $type") }
                catch (e: Exception) { if (!(e.message?.contains("duplicate column name", true) ?: false)) throw e }
            }
        }
        private val MIGRATION_4_5 = object : Migration(4, 5) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE solicitud_table ADD COLUMN numero TEXT"); db.execSQL("ALTER TABLE solicitud_table ADD COLUMN sucursal TEXT"); db.execSQL("ALTER TABLE solicitud_table ADD COLUMN imageUrl2 TEXT"); db.execSQL("ALTER TABLE solicitud_table ADD COLUMN observaciones TEXT") } }
        private val MIGRATION_5_6 = object : Migration(5, 6) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE solicitud_table ADD COLUMN nombreRef1 TEXT"); db.execSQL("ALTER TABLE solicitud_table ADD COLUMN ref1 TEXT"); db.execSQL("ALTER TABLE solicitud_table ADD COLUMN nombreRef2 TEXT"); db.execSQL("ALTER TABLE solicitud_table ADD COLUMN ref2 TEXT") } }
        private val MIGRATION_6_7 = object : Migration(6, 7) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE solicitud_table ADD COLUMN imageUrl3 TEXT"); db.execSQL("ALTER TABLE solicitud_table ADD COLUMN imageUrl4 TEXT") } }
        private val MIGRATION_7_8 = object : Migration(7, 8) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE filtro_fecha_table ADD COLUMN imagenUrl TEXT") } }
        private val MIGRATION_8_9 = object : Migration(8, 9) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE filtro_fecha_table ADD COLUMN ref1 TEXT"); db.execSQL("ALTER TABLE filtro_fecha_table ADD COLUMN ref2 TEXT"); db.execSQL("ALTER TABLE filtro_fecha_table ADD COLUMN ubicacion TEXT") } }
        private val MIGRATION_9_10 = object : Migration(9, 10) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE solicitud_table ADD COLUMN gestorAsignado TEXT NOT NULL DEFAULT 'Flores'"); db.execSQL("ALTER TABLE solicitud_table ADD COLUMN fechaHora INTEGER") } }
        private val MIGRATION_10_11 = object : Migration(10, 11) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE filtro_fecha_table ADD COLUMN req TEXT") } }
        private val MIGRATION_11_12 = object : Migration(11, 12) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("""CREATE TABLE IF NOT EXISTS bloques_horario_table (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, hora INTEGER NOT NULL, minuto INTEGER NOT NULL, activo INTEGER NOT NULL DEFAULT 1)""") } }
        private val MIGRATION_12_13 = object : Migration(12, 13) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("""CREATE TABLE IF NOT EXISTS contacto_log_table (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, clienteId TEXT NOT NULL, fechaDia INTEGER NOT NULL, bloqueIndex INTEGER NOT NULL, timestamp INTEGER NOT NULL)"""); db.execSQL("CREATE INDEX IF NOT EXISTS index_contacto_log_table_clienteId_fechaDia ON contacto_log_table(clienteId, fechaDia)") } }
        private val MIGRATION_13_14 = object : Migration(13, 14) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("""CREATE TABLE IF NOT EXISTS plantilla_sms_table (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, tipo TEXT NOT NULL, semana INTEGER NOT NULL, slot INTEGER NOT NULL, texto TEXT NOT NULL)"""); db.execSQL("CREATE UNIQUE INDEX IF NOT EXISTS index_plantilla_sms_table_tipo_semana_slot ON plantilla_sms_table(tipo, semana, slot)") } }
        private val MIGRATION_14_15 = object : Migration(14, 15) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("""CREATE TABLE IF NOT EXISTS config_automatizacion_table (id INTEGER PRIMARY KEY NOT NULL, simSeleccionada INTEGER, ocultarNumero INTEGER NOT NULL DEFAULT 0, segundosPausaEntreLlamadas INTEGER NOT NULL DEFAULT 5, duracionMaximaLlamada INTEGER NOT NULL DEFAULT 45)"""); db.execSQL("INSERT OR IGNORE INTO config_automatizacion_table (id, simSeleccionada, ocultarNumero, segundosPausaEntreLlamadas, duracionMaximaLlamada) VALUES (1, NULL, 0, 5, 45)") } }
        private val MIGRATION_15_16 = object : Migration(15, 16) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("""CREATE TABLE IF NOT EXISTS regla_semana_table (semana INTEGER PRIMARY KEY NOT NULL, offsets TEXT NOT NULL)"""); val defaults = mapOf(1 to "0,5", 2 to "0,4,8", 3 to "0,2,4,6,8", 4 to "0,1,3,4,6,7,9", 5 to "0,1,2,3,4,5,6,7,8,9"); defaults.forEach { (sem, offsets) -> db.execSQL("INSERT OR IGNORE INTO regla_semana_table (semana, offsets) VALUES ($sem, '$offsets')") } } }
        private val MIGRATION_16_17 = object : Migration(16, 17) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE config_automatizacion_table ADD COLUMN simSms INTEGER") } }
        private val MIGRATION_17_18 = object : Migration(17, 18) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("DROP TABLE IF EXISTS pase_cartera_table"); db.execSQL("""CREATE TABLE IF NOT EXISTS pase_cartera_table (id TEXT PRIMARY KEY NOT NULL, nombre TEXT NOT NULL, semana TEXT NOT NULL, requisito TEXT NOT NULL, numTT TEXT NOT NULL, ref1 TEXT NOT NULL, ref2 TEXT NOT NULL, observaciones TEXT, estado TEXT NOT NULL, ubicacion TEXT, imagenUrl TEXT, imagenUrl2 TEXT, fecha INTEGER, hora TEXT, ruta TEXT, folioP TEXT, origenMatrizId TEXT NOT NULL, isDirty INTEGER NOT NULL DEFAULT 0, lastSync INTEGER NOT NULL DEFAULT 0)""") } }
        private val MIGRATION_18_19 = object : Migration(18, 19) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("ALTER TABLE regla_semana_table ADD COLUMN catchupActivo INTEGER NOT NULL DEFAULT 1") } }
        private val MIGRATION_19_20 = object : Migration(19, 20) { override fun migrate(db: SupportSQLiteDatabase) { db.execSQL("""CREATE TABLE IF NOT EXISTS ruta_ia_table (id TEXT PRIMARY KEY NOT NULL, nombre TEXT NOT NULL, cu TEXT, direccion TEXT NOT NULL, coloniaCp TEXT, diasAtraso INTEGER, pagoRequerido REAL, lat REAL, lng REAL, orden INTEGER NOT NULL DEFAULT 0, esNuevo INTEGER NOT NULL DEFAULT 1, cuMatrizMatch TEXT, fechaDia INTEGER NOT NULL, estado TEXT NOT NULL DEFAULT 'Pendiente', fotoOrigenUrl TEXT, isDirty INTEGER NOT NULL DEFAULT 0, lastSync INTEGER NOT NULL DEFAULT 0)"""); db.execSQL("""CREATE TABLE IF NOT EXISTS ruta_ia_filtro_table (id INTEGER PRIMARY KEY NOT NULL, criteriosOrden TEXT NOT NULL DEFAULT 'DISTANCIA:ASC')"""); db.execSQL("INSERT OR IGNORE INTO ruta_ia_filtro_table (id, criteriosOrden) VALUES (1, 'DISTANCIA:ASC')") } }
        private val MIGRATION_20_21 = object : Migration(20, 21) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE pase_cartera_table ADD COLUMN contiene TEXT")
                db.execSQL("ALTER TABLE pase_cartera_table ADD COLUMN capitales TEXT")
            }
        }
        private val MIGRATION_21_22 = object : Migration(21, 22) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE ruta_ia_table ADD COLUMN saldoAtraso REAL")
            }
        }
        private val MIGRATION_22_23 = object : Migration(22, 23) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE TABLE IF NOT EXISTS canal_pago_table (id TEXT NOT NULL PRIMARY KEY, nombre TEXT NOT NULL, empresa TEXT, direccion TEXT, lat REAL NOT NULL, lng REAL NOT NULL, lastSync INTEGER NOT NULL)")
            }
        }
        private val MIGRATION_23_24 = object : Migration(23, 24) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS contacto_extra_table (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, clienteId TEXT NOT NULL, telefono TEXT NOT NULL, nombreOrigen TEXT NOT NULL, fechaAgregado INTEGER NOT NULL)""")
                db.execSQL("CREATE INDEX IF NOT EXISTS index_contacto_extra_table_clienteId ON contacto_extra_table(clienteId)")
            }
        }
        private val MIGRATION_24_25 = object : Migration(24, 25) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS velocidad_table (gic TEXT NOT NULL PRIMARY KEY, rk TEXT, plan100 TEXT, lunes TEXT, martes TEXT, miercoles TEXT, jueves TEXT, viernes TEXT, sabado TEXT, domingo TEXT, total TEXT, planAvance TEXT, reque36 TEXT, monto36 TEXT, porcentaje36 TEXT, arriba TEXT, requeFavor TEXT, cuPase TEXT, capital TEXT, perdida TEXT, planMeta TEXT, monto TEXT, meFaltan TEXT, metaDiaria TEXT, diasOp TEXT, deficit TEXT, lastSync INTEGER NOT NULL)""")
            }
        }
        private val MIGRATION_25_26 = object : Migration(25, 26) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Cambia de "copia de solo lectura de Sheets" a "captura manual local" -- el
                // esquema es incompatible (antes texto por columna de Sheets, ahora números que
                // Diego teclea) y la tabla nunca llegó a tener datos reales (siempre fallaba el
                // fetch a Sheets), así que se recrea sin intentar preservar nada.
                db.execSQL("DROP TABLE IF EXISTS velocidad_table")
                db.execSQL("""CREATE TABLE IF NOT EXISTS velocidad_table (id INTEGER NOT NULL PRIMARY KEY, rk TEXT NOT NULL, plan100 REAL NOT NULL, lunes REAL NOT NULL, martes REAL NOT NULL, miercoles REAL NOT NULL, jueves REAL NOT NULL, viernes REAL NOT NULL, sabado REAL NOT NULL, domingo REAL NOT NULL, reque36 REAL NOT NULL, monto36 REAL NOT NULL, cuPase INTEGER NOT NULL, capital REAL NOT NULL, diasOp INTEGER NOT NULL, lastUpdate INTEGER NOT NULL)""")
            }
        }
        private val MIGRATION_26_27 = object : Migration(26, 27) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Diego pidió quitar la captura por día (Lunes-Domingo) y dejar un solo campo
                // Total que él teclea directo -- se recrea la tabla, ya que solo tenía como
                // mucho una fila de prueba.
                db.execSQL("DROP TABLE IF EXISTS velocidad_table")
                db.execSQL("""CREATE TABLE IF NOT EXISTS velocidad_table (id INTEGER NOT NULL PRIMARY KEY, rk TEXT NOT NULL, plan100 REAL NOT NULL, total REAL NOT NULL, reque36 REAL NOT NULL, monto36 REAL NOT NULL, cuPase INTEGER NOT NULL, capital REAL NOT NULL, diasOp INTEGER NOT NULL, lastUpdate INTEGER NOT NULL)""")
            }
        }
        private val MIGRATION_27_28 = object : Migration(27, 28) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Nueva tabla para el reporte "Comisión" (submenú de Control) -- captura manual,
                // mismo patrón de fila única que velocidad_table.
                db.execSQL("""CREATE TABLE IF NOT EXISTS comision_table (id INTEGER NOT NULL PRIMARY KEY, momento12 REAL NOT NULL, indirecta12 REAL NOT NULL, momento3 REAL NOT NULL, indirecta3 REAL NOT NULL, momento46 REAL NOT NULL, indirecta46 REAL NOT NULL, momento79 REAL NOT NULL, indirecta79 REAL NOT NULL, meta REAL NOT NULL, lastUpdate INTEGER NOT NULL)""")
            }
        }
        private val MIGRATION_28_29 = object : Migration(28, 29) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Nueva tabla para el reporte "Bolsa Gerencia" (4to submenú de Control) --
                // captura manual, mismo patrón de fila única que comision_table.
                db.execSQL("""CREATE TABLE IF NOT EXISTS bolsa_gerencia_table (id INTEGER NOT NULL PRIMARY KEY, cobranzaGerencia REAL NOT NULL, cumplimientoPlan REAL NOT NULL, montoBase REAL NOT NULL, numeroGestores INTEGER NOT NULL, cobranza1a9Gestor REAL NOT NULL, cobranza1a9Gerencia REAL NOT NULL, lastUpdate INTEGER NOT NULL)""")
            }
        }
        private val MIGRATION_29_30 = object : Migration(29, 30) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Oferta de descuento del día (solo TT, nunca Ref1/Ref2) para el SMS
                // automático — se limpia sola cada medianoche, ver DescuentoLimpieza.kt.
                db.execSQL("ALTER TABLE matriz_table ADD COLUMN descuentoPago TEXT")
                db.execSQL("ALTER TABLE matriz_table ADD COLUMN descuentoAhorro TEXT")
            }
        }
        private val MIGRATION_30_31 = object : Migration(30, 31) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Ref 3, Ref 4, Día de pago y Domicilio Laboral: campos 100% locales de Matriz
                // (no existen en el Sheet, la hoja "Matriz " no se toca).
                db.execSQL("ALTER TABLE matriz_table ADD COLUMN ref3 TEXT")
                db.execSQL("ALTER TABLE matriz_table ADD COLUMN ref4 TEXT")
                db.execSQL("ALTER TABLE matriz_table ADD COLUMN diaPago TEXT")
                db.execSQL("ALTER TABLE matriz_table ADD COLUMN domicilioLaboral TEXT")
            }
        }
        private val MIGRATION_31_32 = object : Migration(31, 32) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Monto cobrado leído del ticket de cobranza (foto): campo 100% local de
                // Matriz (no existe en el Sheet, la hoja "Matriz " no se toca). Se llena junto
                // con estado="Pagado" al escanear el ticket en Filtro Fecha.
                db.execSQL("ALTER TABLE matriz_table ADD COLUMN montoCobrado REAL")
            }
        }
        private val MIGRATION_32_33 = object : Migration(32, 33) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Días de atraso y días de apertura: campos 100% locales de Matriz
                // (no existen en el Sheet, la hoja "Matriz " no se toca).
                db.execSQL("ALTER TABLE matriz_table ADD COLUMN diasAtraso TEXT")
                db.execSQL("ALTER TABLE matriz_table ADD COLUMN diasApertura TEXT")
            }
        }
        private val MIGRATION_33_34 = object : Migration(33, 34) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Mapa: visitas del día (100% local, no existe en el Sheet). Tabla nueva, no toca datos existentes.
                db.execSQL("CREATE TABLE IF NOT EXISTS visita_mapa_table (clave TEXT NOT NULL, fechaDia INTEGER NOT NULL, nombre TEXT NOT NULL, ubicacion TEXT NOT NULL, matrizId TEXT, timestamp INTEGER NOT NULL, PRIMARY KEY(clave, fechaDia))")
            }
        }
        private val MIGRATION_34_35 = object : Migration(34, 35) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Cartuchos: cada visita conserva el número de cartucho que estaba activo cuando se registró.
                db.execSQL("ALTER TABLE visita_mapa_table ADD COLUMN cartucho INTEGER NOT NULL DEFAULT 1")
                // Estado del cartucho activo por día. Se conserva en Room para que Backup lo incluya.
                db.execSQL("CREATE TABLE IF NOT EXISTS cartucho_dia_table (fechaDia INTEGER NOT NULL PRIMARY KEY, cartuchoActivo INTEGER NOT NULL DEFAULT 1)")
            }
        }
        private val MIGRATION_35_36 = object : Migration(35, 36) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""CREATE TABLE IF NOT EXISTS ticket_pago_table (id TEXT NOT NULL PRIMARY KEY, fecha INTEGER NOT NULL, nombre TEXT, cu TEXT, monto REAL NOT NULL)""")
            }
        }
        private val MIGRATION_36_37 = object : Migration(36, 37) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Semana 6 interna (reemplaza la hoja Cont-Sem-NN del script de Apps Script). Tabla nueva: no toca datos existentes.
                db.execSQL("""CREATE TABLE IF NOT EXISTS sem6_registro_table (hoja TEXT NOT NULL, id TEXT NOT NULL, nombre TEXT NOT NULL, sem TEXT NOT NULL, req TEXT NOT NULL, cu TEXT NOT NULL, ubicacion TEXT NOT NULL, imagenUrl TEXT, colonia TEXT NOT NULL, visitas INTEGER NOT NULL, ultimaFechaVisita TEXT NOT NULL, numTT TEXT NOT NULL, seContiene TEXT NOT NULL, susceptible TEXT NOT NULL, observaciones TEXT NOT NULL, capital TEXT NOT NULL, abono TEXT NOT NULL, PRIMARY KEY(hoja, id))""")
            }
        }
        private val MIGRATION_37_38 = object : Migration(37, 38) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Hoja Información (notas con adjuntos). Tabla nueva: no toca datos existentes.
                db.execSQL("""CREATE TABLE IF NOT EXISTS informacion_table (id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, titulo TEXT NOT NULL, texto TEXT NOT NULL, adjuntos TEXT NOT NULL, creado INTEGER NOT NULL, actualizado INTEGER NOT NULL)""")
            }
        }
        private val MIGRATION_38_39 = object : Migration(38, 39) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Semana 6: campo Planes y 2 fotos más. Solo agrega columnas; no toca datos existentes.
                db.execSQL("ALTER TABLE sem6_registro_table ADD COLUMN planes TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE sem6_registro_table ADD COLUMN imagenUrl2 TEXT")
                db.execSQL("ALTER TABLE sem6_registro_table ADD COLUMN imagenUrl3 TEXT")
            }
        }
        private val MIGRATION_39_40 = object : Migration(39, 40) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Semana 6: día de pago editable y foto del titular. Solo agrega columnas.
                db.execSQL("ALTER TABLE sem6_registro_table ADD COLUMN diaPago TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE sem6_registro_table ADD COLUMN fotoTitular TEXT")
            }
        }
        private val MIGRATION_40_41 = object : Migration(40, 41) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Semana 6: ¿tiene plan? (Sí/No) y fecha-hora del compromiso. Solo agrega columnas.
                db.execSQL("ALTER TABLE sem6_registro_table ADD COLUMN tienePlan TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE sem6_registro_table ADD COLUMN compromiso TEXT NOT NULL DEFAULT ''")
            }
        }
        private val MIGRATION_41_42 = object : Migration(41, 42) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Contactos extra por registro (TT 2, casa, nombre y relación de cada referencia). Tabla nueva: no toca datos existentes.
                db.execSQL("""CREATE TABLE IF NOT EXISTS registro_contactos_table (id TEXT NOT NULL, numTT2 TEXT NOT NULL, numCasa TEXT NOT NULL, ref1Nombre TEXT NOT NULL, ref1Relacion TEXT NOT NULL, ref2Nombre TEXT NOT NULL, ref2Relacion TEXT NOT NULL, ref3Nombre TEXT NOT NULL, ref3Relacion TEXT NOT NULL, ref4Nombre TEXT NOT NULL, ref4Relacion TEXT NOT NULL, PRIMARY KEY(id))""")
            }
        }
        private val MIGRATION_42_43 = object : Migration(42, 43) {
            override fun migrate(db: SupportSQLiteDatabase) {
                // Oferta de descuento compartida entre teléfonos: bandera "pendiente de subir a la hoja". Solo agrega una columna.
                db.execSQL("ALTER TABLE matriz_table ADD COLUMN descuentoPendiente INTEGER NOT NULL DEFAULT 0")
            }
        }
        fun getDatabase(context: Context): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "matriz_database")
                    .addMigrations(MIGRATION_1_2, MIGRATION_4_5, MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11, MIGRATION_11_12, MIGRATION_12_13, MIGRATION_13_14, MIGRATION_14_15, MIGRATION_15_16, MIGRATION_16_17, MIGRATION_17_18, MIGRATION_18_19, MIGRATION_19_20, MIGRATION_20_21, MIGRATION_21_22, MIGRATION_22_23, MIGRATION_23_24, MIGRATION_24_25, MIGRATION_25_26, MIGRATION_26_27, MIGRATION_27_28, MIGRATION_28_29, MIGRATION_29_30, MIGRATION_30_31, MIGRATION_31_32, MIGRATION_32_33, MIGRATION_33_34, MIGRATION_34_35, MIGRATION_35_36, MIGRATION_36_37, MIGRATION_37_38, MIGRATION_38_39, MIGRATION_39_40, MIGRATION_40_41, MIGRATION_41_42, MIGRATION_42_43)
                    .build()
                INSTANCE = instance
                instance
            }
        }
    }
}
