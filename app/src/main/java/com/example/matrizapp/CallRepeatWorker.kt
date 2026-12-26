package com.example.matrizapp

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit

/** Corre un bloque de llamadas de un solo tipo (Titular, Ref1 o Ref2 — igual que SmsRepeatWorker
 * corre una sola fuente por ronda), marca, espera a que termine o la cuelga a la fuerza tras la
 * duración máxima, manda SMS si aplica, pausa, siguiente, y si quedan repeticiones se vuelve a
 * encolar con el intervalo de horas configurado. Vía WorkManager para sobrevivir a que la app
 * se cierre. */
class CallRepeatWorker(appContext: Context, workerParams: WorkerParameters) : CoroutineWorker(appContext, workerParams) {

    override suspend fun doWork(): Result {
        val tipo = TipoLlamada.valueOf(inputData.getString(KEY_TIPO) ?: TipoLlamada.TT.name)
        val ids = (inputData.getString(KEY_IDS) ?: "").split(",").filter { it.isNotBlank() }.toSet()
        val subId = inputData.getInt(KEY_SUBID, -1).let { if (it == -1) null else it }
        val segundosEntreLlamadas = inputData.getInt(KEY_SEGUNDOS, 5)
        val duracionMaximaSegundos = inputData.getInt(KEY_DURACION_MAX, 45)
        val horasEntreBloques = inputData.getInt(KEY_HORAS, 1)
        val repeticionesRestantes = inputData.getInt(KEY_REPETICIONES, 1)
        val enviarSmsAlColgar = inputData.getBoolean(KEY_ENVIAR_SMS, false)
        val ocultarNumero = inputData.getBoolean(KEY_OCULTAR_NUMERO, false)
        val plantillaSms = inputData.getString(KEY_PLANTILLA) ?: ""
        val agenteSms = inputData.getString(KEY_AGENTE) ?: ""
        val contactoSms = inputData.getString(KEY_CONTACTO) ?: ""

        if (ids.isEmpty()) return Result.failure()

        val container = (applicationContext as MainApplication).container
        // Vuelve a leer Matriz en el momento de marcar (no datos guardados de cuando se
        // programó), y reconstruye la cola en el mismo orden de ids.
        val registros = container.database.matrizDao().getAllMatriz().first()
        val porId = registros.associateBy { it.id }

        val vistos = mutableSetOf<String>() // mismo número (últimos 10 dígitos) una sola vez por corrida
        for ((i, contactoId) in ids.withIndex()) {
            val registro = porId[contactoId] ?: continue
            // La cola se armó al programar; si desde entonces se marcó Pagado (o en una repetición
            // posterior del bloque), ya no se le llama.
            if (esPagado(registro.estado)) continue
            val telefono = when (tipo) {
                TipoLlamada.TT -> registro.numTT
                TipoLlamada.REF1 -> registro.ref1
                TipoLlamada.REF2 -> registro.ref2
                TipoLlamada.REF3 -> registro.ref3
                TipoLlamada.REF4 -> registro.ref4
            }
            if (telefono.isNullOrBlank()) continue
            if (!vistos.add(ultimos10Digitos(telefono))) continue
            CallHelper.realizarLlamada(applicationContext, subId, telefono, ocultarNumero = ocultarNumero)
            delay(2000)
            // Espera a que termine sola; si sigue activa al llegar a la duración máxima
            // (nadie contestó ni colgó), la cuelga a la fuerza para no quedarse atorado.
            CallHelper.esperarFinOForzarColgar(applicationContext, duracionMaximaMs = duracionMaximaSegundos * 1000L)

            // Flujo tipo Tasker: en cuanto cuelga, manda el SMS a ese mismo número.
            if (enviarSmsAlColgar && plantillaSms.isNotBlank()) {
                val mensaje = SmsHelper.armarMensaje(plantillaSms, registro.nombre, registro.requisito, agenteSms, contactoSms)
                SmsHelper.enviarSms(applicationContext, subId, telefono, mensaje)
                if (tipo == TipoLlamada.TT) {
                    val oferta = MensajesCobranza.ofertaDescuento(registro.descuentoPago, registro.descuentoAhorro)
                    if (oferta != null) {
                        delay(4_000L)
                        SmsHelper.enviarSms(applicationContext, subId, telefono, oferta)
                    }
                }
            }

            if (i < ids.size - 1) delay(segundosEntreLlamadas * 1000L)
        }

        if (repeticionesRestantes > 1) {
            val siguiente = OneTimeWorkRequestBuilder<CallRepeatWorker>()
                .setInitialDelay(horasEntreBloques.toLong(), TimeUnit.HOURS)
                .setInputData(construirInputData(tipo, ids.toList(), subId, segundosEntreLlamadas, duracionMaximaSegundos, horasEntreBloques, repeticionesRestantes - 1, enviarSmsAlColgar, plantillaSms, agenteSms, contactoSms, ocultarNumero))
                .build()
            WorkManager.getInstance(applicationContext).enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, siguiente)
        }

        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "call_repeat_bloques"
        private const val KEY_TIPO = "tipo"
        private const val KEY_IDS = "ids"
        private const val KEY_SUBID = "subId"
        private const val KEY_SEGUNDOS = "segundosEntreLlamadas"
        private const val KEY_DURACION_MAX = "duracionMaximaSegundos"
        private const val KEY_HORAS = "horasEntreBloques"
        private const val KEY_REPETICIONES = "repeticionesRestantes"
        private const val KEY_ENVIAR_SMS = "enviarSmsAlColgar"
        private const val KEY_PLANTILLA = "plantillaSms"
        private const val KEY_AGENTE = "agenteSms"
        private const val KEY_CONTACTO = "contactoSms"
        private const val KEY_OCULTAR_NUMERO = "ocultarNumero"

        private fun construirInputData(
            tipo: TipoLlamada, ids: List<String>, subscriptionId: Int?, segundosEntreLlamadas: Int, duracionMaximaSegundos: Int, horasEntreBloques: Int, repeticionesRestantes: Int,
            enviarSmsAlColgar: Boolean, plantillaSms: String, agenteSms: String, contactoSms: String, ocultarNumero: Boolean = false
        ): Data = workDataOf(
            KEY_TIPO to tipo.name,
            KEY_IDS to ids.joinToString(","),
            KEY_SUBID to (subscriptionId ?: -1),
            KEY_SEGUNDOS to segundosEntreLlamadas,
            KEY_DURACION_MAX to duracionMaximaSegundos,
            KEY_HORAS to horasEntreBloques,
            KEY_REPETICIONES to repeticionesRestantes,
            KEY_ENVIAR_SMS to enviarSmsAlColgar,
            KEY_PLANTILLA to plantillaSms,
            KEY_AGENTE to agenteSms,
            KEY_CONTACTO to contactoSms,
            KEY_OCULTAR_NUMERO to ocultarNumero
        )

        /** Encola el primer bloque para que arranque en iniciarEnMillis (ya calculado como la
         * próxima ocurrencia de la hora elegida); las rondas siguientes se autoprograman desde doWork(). */
        fun programar(
            workManager: WorkManager, tipo: TipoLlamada, idsSeleccionados: List<String>, subscriptionId: Int?,
            segundosEntreLlamadas: Int, duracionMaximaSegundos: Int, iniciarEnMillis: Long, horasEntreBloques: Int, repeticionesRestantes: Int,
            enviarSmsAlColgar: Boolean = false, plantillaSms: String = "",
            agenteSms: String = "", contactoSms: String = "", ocultarNumero: Boolean = false
        ) {
            val delayInicialMs = (iniciarEnMillis - System.currentTimeMillis()).coerceAtLeast(0)
            val solicitud = OneTimeWorkRequestBuilder<CallRepeatWorker>()
                .setInitialDelay(delayInicialMs, TimeUnit.MILLISECONDS)
                .setInputData(construirInputData(tipo, idsSeleccionados, subscriptionId, segundosEntreLlamadas, duracionMaximaSegundos, horasEntreBloques, repeticionesRestantes, enviarSmsAlColgar, plantillaSms, agenteSms, contactoSms, ocultarNumero))
                .build()
            workManager.enqueueUniqueWork(WORK_NAME, ExistingWorkPolicy.REPLACE, solicitud)
        }

        fun cancelar(workManager: WorkManager) { workManager.cancelUniqueWork(WORK_NAME) }

        /** true mientras quede algún bloque encolado o corriendo; permite mostrar en la UI si
         * el flujo sigue activo y habilitar el botón de detener. */
        fun estaProgramado(workManager: WorkManager): Flow<Boolean> =
            workManager.getWorkInfosForUniqueWorkFlow(WORK_NAME).map { infos ->
                infos.any { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }
            }
    }
}
