package cl.caparazonpizza

import android.Manifest
import android.app.*
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import cl.caparazonpizza.datos.Repositorio
import cl.caparazonpizza.datos.SesionTerminada
import cl.caparazonpizza.modelo.Datos
import cl.caparazonpizza.ui.MainActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.IOException

data class Actualizacion(val sesion: Repositorio.Sesion, val datos: Datos)

class PizzaApp : Application() {
    val repositorio by lazy { Repositorio(this) }
    val datos = MutableStateFlow<Actualizacion?>(null)
    val expirada = MutableStateFlow<Repositorio.Sesion?>(null)
    val disponible = MutableStateFlow(true)
    val seguimientoActivo = MutableStateFlow(false)
    private val mostrados by lazy { getSharedPreferences("avisos", MODE_PRIVATE) }
    private val gestor get() = getSystemService(NotificationManager::class.java)

    override fun onCreate() {
        super.onCreate()
        gestor.createNotificationChannels(listOf(
            NotificationChannel("clientes", "Pedidos y promociones", NotificationManager.IMPORTANCE_DEFAULT),
            NotificationChannel("seguimiento", "Seguimiento de pedidos", NotificationManager.IMPORTANCE_LOW)
        ))
    }

    @Synchronized
    fun actualizar(): Datos {
        val sesion = repositorio.sesion ?: throw SesionTerminada()
        return try {
            val nuevos = repositorio.datos()
            if (!sesion.cuenta.personal) publicar(nuevos, sesion)
            datos.value = Actualizacion(sesion, nuevos)
            disponible.value = true
            nuevos
        } catch (error: SesionTerminada) {
            datos.value = null
            expirada.value = sesion
            gestor.cancelAll()
            throw error
        } catch (error: IOException) {
            disponible.value = false
            throw error
        }
    }

    @Synchronized
    fun salir() {
        repositorio.salir()
        datos.value = null
        disponible.value = true
        gestor.cancelAll()
    }

    fun seguimiento() {
        if (repositorio.sesion?.cuenta?.personal != false) return
        val permiso = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (permiso && gestor.areNotificationsEnabled()) {
            try {
                ContextCompat.startForegroundService(this, Intent(this, SeguimientoService::class.java))
            } catch (_: IllegalStateException) {
                android.util.Log.w("CaparazonPizza", "Seguimiento en segundo plano no disponible")
            }
        }
    }

    private fun publicar(datos: Datos, sesion: Repositorio.Sesion) {
        if (!gestor.areNotificationsEnabled() || gestor.getNotificationChannel("clientes").importance == NotificationManager.IMPORTANCE_NONE) return
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val clave = repositorio.identidadServidor + "/" + sesion.cuenta.id
        val ultimo = mostrados.getLong(clave, 0L)
        val nuevos = datos.avisos.filter { it.id > ultimo }.take(5).asReversed()
        for (aviso in nuevos) {
            val notificacion = NotificationCompat.Builder(this, "clientes")
                .setSmallIcon(R.drawable.ic_aviso)
                .setContentTitle(aviso.titulo)
                .setContentText(aviso.detalle)
                .setStyle(NotificationCompat.BigTextStyle().bigText(aviso.detalle))
                .setContentIntent(abrir())
                .setAutoCancel(true)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .build()
            gestor.notify(aviso.id.toString(), 1, notificacion)
        }
        nuevos.lastOrNull()?.let { mostrados.edit().putLong(clave, it.id).apply() }
    }

    fun abrir(): PendingIntent = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE
    )
}

class SeguimientoService : Service() {
    private val app get() = application as PizzaApp
    private val trabajo = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var consulta: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val notificacion = NotificationCompat.Builder(this, "seguimiento")
            .setSmallIcon(R.drawable.ic_aviso)
            .setContentTitle("Seguimiento de pedidos")
            .setContentText("Recibiendo cambios de tus pedidos y promociones.")
            .setContentIntent(app.abrir())
            .setOngoing(true)
            .build()
        startForeground(20, notificacion)
        app.seguimientoActivo.value = true
        if (consulta?.isActive != true) {
            consulta = trabajo.launch {
                while (isActive && app.repositorio.sesion?.cuenta?.personal == false) {
                    try {
                        app.actualizar()
                    } catch (_: SesionTerminada) {
                        break
                    } catch (_: IOException) {
                        delay(8_000)
                    } catch (error: Exception) {
                        if (error is CancellationException) throw error
                        android.util.Log.e("CaparazonPizza", "No fue posible actualizar pedidos", error)
                    }
                    delay(3_000)
                }
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        stopSelf()
    }

    override fun onDestroy() {
        trabajo.cancel()
        app.seguimientoActivo.value = false
        super.onDestroy()
    }
}
