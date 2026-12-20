package cl.caparazonpizza.ui

import android.app.Application
import android.content.Intent
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import cl.caparazonpizza.PizzaApp
import cl.caparazonpizza.SeguimientoService
import cl.caparazonpizza.datos.SesionTerminada
import cl.caparazonpizza.modelo.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.io.IOException

data class Pantalla(
    val conexion: Boolean = false,
    val inicializado: Boolean? = null,
    val cuenta: Cuenta? = null,
    val datos: Datos = Datos(),
    val ocupado: Boolean = false,
    val error: String? = null,
    val codigo: String? = null
)

class PizzaViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as PizzaApp
    private val repo = app.repositorio
    private val estado = MutableStateFlow(Pantalla(conexion = repo.configurado))
    val pantalla = estado.asStateFlow()
    val disponible = app.disponible

    init {
        if (repo.configurado) iniciar()
        viewModelScope.launch {
            app.datos.collect { actual ->
                if (actual != null && estado.value.cuenta == actual.sesion.cuenta &&
                    repo.sesion == actual.sesion && !estado.value.ocupado) {
                    estado.update { it.copy(datos = actual.datos) }
                }
            }
        }
        viewModelScope.launch {
            app.expirada.collect { anterior ->
                if (anterior != null && repo.sesion == null && estado.value.cuenta == anterior.cuenta) {
                    estado.value = Pantalla(conexion = true, inicializado = true, error = SesionTerminada().message)
                }
            }
        }
    }

    fun editarConexion() {
        if (estado.value.cuenta == null) estado.value = Pantalla()
    }

    fun conectar(url: String, huella: String) = ejecutar {
        it.copy(conexion = true, inicializado = repo.conectar(url, huella))
    }

    fun iniciar() = ejecutar { actual ->
        val cuenta = repo.sesion?.cuenta
        actual.copy(inicializado = repo.inicializado(), cuenta = cuenta,
            datos = if (cuenta == null) Datos() else refrescar(Datos()))
    }

    fun configurar(correo: String, clave: String, activacion: String, listo: () -> Unit) = ejecutar(listo) {
        it.copy(inicializado = true, codigo = repo.configurar(correo, clave, activacion))
    }

    fun entrar(correo: String, clave: String, listo: () -> Unit) = ejecutar(listo) {
        val cuenta = repo.entrar(correo, clave)
        it.copy(cuenta = cuenta, datos = refrescar(Datos()))
    }

    fun recuperar(correo: String, codigo: String, clave: String, listo: () -> Unit) = ejecutar(listo) {
        it.copy(codigo = repo.recuperar(correo, codigo, clave))
    }

    fun salir() = ejecutar {
        app.stopService(Intent(app, SeguimientoService::class.java))
        app.salir()
        Pantalla(conexion = true, inicializado = true)
    }

    fun guardar(cliente: Cliente, clave: String, listo: () -> Unit) = cambio(listo) { repo.guardar(cliente, clave) }

    fun guardar(pedido: Pedido, listo: () -> Unit) = cambio(listo) { repo.guardar(pedido); null }

    fun avanzar(pedido: Pedido) = cambio { repo.avanzar(pedido); null }

    fun eliminarPedido(id: Long, listo: () -> Unit) = cambio(listo) { repo.eliminarPedido(id); null }

    fun eliminarCliente(id: Long, listo: () -> Unit) = cambio(listo) { repo.eliminarCliente(id); null }

    fun promocion(titulo: String, detalle: String, listo: () -> Unit) = cambio(listo) { repo.promocion(titulo, detalle); null }

    fun seguimiento() = app.seguimiento()

    suspend fun observar() {
        if (estado.value.cuenta?.personal == false) seguimiento()
        while (currentCoroutineContext().isActive) {
            if (estado.value.cuenta != null && !estado.value.ocupado && !app.seguimientoActivo.value) {
                withContext(Dispatchers.IO) {
                    try {
                        app.actualizar()
                    } catch (_: SesionTerminada) {
                        Unit
                    } catch (_: IOException) {
                        Unit
                    } catch (error: IllegalArgumentException) {
                        estado.update { it.copy(error = error.message) }
                    }
                }
            }
            delay(3_000)
        }
    }

    fun limpiarError() { estado.update { it.copy(error = null) } }

    fun limpiar() { estado.update { it.copy(error = null, codigo = null) } }

    private fun refrescar(anterior: Datos): Datos = try {
        app.actualizar()
    } catch (_: IOException) {
        anterior
    }

    private fun cambio(listo: () -> Unit = {}, accion: () -> String?) = ejecutar(listo) {
        val codigo = accion()
        it.copy(datos = refrescar(it.datos), codigo = codigo)
    }

    private fun ejecutar(listo: () -> Unit = {}, accion: (Pantalla) -> Pantalla) {
        if (estado.value.ocupado) return
        val anterior = estado.value.copy(error = null)
        estado.value = anterior.copy(ocupado = true)
        viewModelScope.launch {
            try {
                estado.value = withContext(Dispatchers.IO) { accion(anterior) }
                listo()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (error is SesionTerminada) {
                    estado.value = Pantalla(conexion = true, inicializado = true, error = error.message)
                    return@launch
                }
                val mensaje = when (error) {
                    is IllegalArgumentException, is IllegalStateException, is IOException -> error.message
                    else -> null
                }
                estado.update { it.copy(ocupado = false, error = mensaje ?: "No se pudo completar la acción. Intenta nuevamente.") }
            }
        }
    }
}
