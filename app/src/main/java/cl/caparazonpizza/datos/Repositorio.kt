package cl.caparazonpizza.datos

import android.content.Context
import cl.caparazonpizza.modelo.*
import cl.caparazonpizza.servicio.Validadores
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.net.URI
import java.io.IOException
import java.security.KeyStore
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocketFactory
import javax.net.ssl.TrustManagerFactory
import javax.net.ssl.X509TrustManager

class SesionTerminada : IllegalStateException("La sesión terminó. Vuelve a ingresar.")

class Repositorio(contexto: Context) {
    private data class Conexion(val url: String, val huella: String, val fabrica: SSLSocketFactory)
    data class Sesion(val cuenta: Cuenta, val token: String)
    private val ajustes = contexto.getSharedPreferences("servidor", Context.MODE_PRIVATE)
    private var conexion: Conexion? = ajustes.getString("url", null)?.let {
        crearConexion(it, ajustes.getString("huella", "").orEmpty())
    }

    @Volatile
    var sesion: Sesion? = null
        private set

    val configurado get() = conexion != null
    val identidadServidor get() = conexion?.let { it.url + "/" + it.huella }.orEmpty()

    @Synchronized
    fun conectar(url: String, huella: String): Boolean {
        val destino = crearConexion(url, huella)
        val activo = solicitar("/estado", JSONObject(), destino = destino).getBoolean("inicializado")
        check(ajustes.edit().putString("url", destino.url).putString("huella", destino.huella).commit()) {
            "No se pudo guardar la conexión."
        }
        conexion = destino
        return activo
    }

    @Synchronized
    fun inicializado() = solicitar("/estado").getBoolean("inicializado")

    @Synchronized
    fun configurar(correo: String, clave: String, activacion: String) =
        solicitar("/configurar", objeto("correo" to correo, "contraseña" to clave, "activación" to activacion))
            .getString("codigo")

    @Synchronized
    fun entrar(correo: String, clave: String): Cuenta {
        val respuesta = solicitar("/entrar", objeto("correo" to correo, "contraseña" to clave))
        val cuenta = Cuenta(respuesta.getLong("id"), respuesta.getString("correo"), respuesta.getBoolean("personal"))
        sesion = Sesion(cuenta, respuesta.getString("token"))
        return cuenta
    }

    @Synchronized
    fun recuperar(correo: String, codigo: String, clave: String) =
        solicitar("/recuperar", objeto("correo" to correo, "codigo" to codigo, "contraseña" to clave)).getString("codigo")

    @Synchronized
    fun salir() {
        val anterior = sesion
        sesion = null
        if (anterior != null) runCatching { solicitar("/salir", token = anterior.token) }
    }

    @Synchronized
    fun datos(): Datos {
        val resultado = operar("/datos")
        return Datos(
            resultado.getJSONArray("clientes").leer {
                Cliente(getLong("id"), getString("correo"), getString("nombre"), getString("telefono"),
                    getString("direccion"), getString("preferencias"))
            },
            resultado.getJSONArray("pedidos").leer {
                Pedido(getLong("id"), getLong("cliente"), getString("pizza"), getString("ingredientes"),
                    Tamano.valueOf(getString("tamano")), getString("entrega"), getString("repartidor"),
                    Estado.valueOf(getString("estado")), getInt("minutosEntrega"), getLong("actualizado"),
                    optInt("eliminado") != 0)
            },
            resultado.getJSONArray("historial").leer {
                Evento(getLong("pedido"), getLong("fecha"), getString("detalle"), optString("actor"))
            },
            resultado.getJSONArray("avisos").leer {
                Aviso(getLong("id"), getLong("cliente"), getString("titulo"), getString("detalle"), getLong("fecha"))
            }
        )
    }

    @Synchronized
    fun guardar(cliente: Cliente, clave: String): String? {
        val telefono = Validadores.formatearTelefono(cliente.telefono)
            ?: throw IllegalArgumentException("Ingresa el teléfono con código de país. Ejemplo: +56 9 1234 5678.")
        val respuesta = operar("/clientes", objeto("id" to cliente.id, "correo" to cliente.correo,
            "contraseña" to clave, "nombre" to cliente.nombre, "teléfono" to telefono,
            "dirección" to cliente.direccion, "preferencias" to cliente.preferencias))
        return respuesta.optString("codigo").ifEmpty { null }
    }

    @Synchronized
    fun guardar(pedido: Pedido) {
        operar("/pedidos", objeto("id" to pedido.id, "cliente" to pedido.cliente, "pizza" to pedido.pizza,
            "ingredientes" to pedido.ingredientes, "tamaño" to pedido.tamano.name, "entrega" to pedido.entrega,
            "repartidor" to pedido.repartidor, "minutosEntrega" to pedido.minutosEntrega))
    }

    @Synchronized
    fun avanzar(pedido: Pedido) { operar("/avanzar", objeto("id" to pedido.id, "estado" to pedido.estado.name)) }

    @Synchronized
    fun eliminarPedido(id: Long) { operar("/eliminarPedido", objeto("id" to id)) }

    @Synchronized
    fun eliminarCliente(id: Long) { operar("/eliminarCliente", objeto("id" to id)) }

    @Synchronized
    fun promocion(titulo: String, detalle: String) {
        operar("/promocion", objeto("título" to titulo, "detalle" to detalle))
    }

    private fun operar(ruta: String, datos: JSONObject = JSONObject()): JSONObject {
        val actual = sesion ?: throw SesionTerminada()
        return try {
            solicitar(ruta, datos, token = actual.token)
        } catch (error: SesionTerminada) {
            sesion = null
            throw error
        }
    }

    private fun solicitar(ruta: String, cuerpo: JSONObject = JSONObject(),
        destino: Conexion = checkNotNull(conexion) { "Configura el servidor." }, token: String? = null): JSONObject {
        val solicitud = URI(destino.url + ruta).toURL().openConnection() as HttpsURLConnection
        try {
            solicitud.sslSocketFactory = destino.fabrica
            solicitud.instanceFollowRedirects = false
            solicitud.connectTimeout = 5000
            solicitud.readTimeout = 7000
            solicitud.requestMethod = "POST"
            solicitud.doOutput = true
            solicitud.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            if (token != null) solicitud.setRequestProperty("Authorization", "Bearer " + token)
            val bytes = cuerpo.toString().toByteArray(Charsets.UTF_8)
            solicitud.setFixedLengthStreamingMode(bytes.size)
            solicitud.outputStream.use { it.write(bytes) }
            val estado = solicitud.responseCode
            val flujo = if (estado == 200) solicitud.inputStream else solicitud.errorStream
            val respuesta = flujo?.bufferedReader(Charsets.UTF_8)?.use { JSONObject(it.readText()) } ?: JSONObject()
            if (estado == 401 && token != null) throw SesionTerminada()
            if (estado >= 500) throw IOException("Servidor temporalmente inaccesible.")
            if (estado != 200) throw IllegalArgumentException(respuesta.optString("error", "El servidor rechazó la solicitud."))
            return respuesta
        } catch (error: JSONException) {
            throw IOException("El servidor devolvió una respuesta inválida.", error)
        } catch (error: javax.net.ssl.SSLException) {
            throw IOException("Verifica la huella, la dirección y la vigencia del certificado.", error)
        } catch (error: IOException) {
            throw IOException("No fue posible conectar con el servidor. Comprueba la red e intenta nuevamente.", error)
        } finally {
            solicitud.disconnect()
        }
    }

    @android.annotation.SuppressLint("CustomX509TrustManager")
    private fun crearConexion(direccion: String, huella: String): Conexion {
        val url = direccion.trim().trimEnd('/')
        val uri = runCatching { URI(url) }.getOrNull()
        require(uri != null && uri.scheme == "https" && uri.host != null && uri.rawPath.isNullOrEmpty() &&
            uri.rawUserInfo == null && uri.rawQuery == null && uri.rawFragment == null && uri.port in -1..65535) {
            "Ingresa una dirección HTTPS, por ejemplo https://192.168.1.10:8443."
        }
        val normal = huella.trim().replace(":", "").lowercase()
        require(normal.matches(Regex("[0-9a-f]{64}"))) { "Ingresa la huella SHA-256 del certificado." }
        val esperada = normal.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val confianza = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(cadena: Array<X509Certificate>, tipo: String) {
                throw CertificateException("Certificado de cliente no admitido.")
            }
            override fun checkServerTrusted(cadena: Array<X509Certificate>, tipo: String) {
                val certificado = cadena.firstOrNull() ?: throw CertificateException("Falta el certificado.")
                certificado.checkValidity()
                val recibida = MessageDigest.getInstance("SHA-256").digest(certificado.encoded)
                if (!MessageDigest.isEqual(recibida, esperada)) throw CertificateException("Huella incorrecta.")
                val anclas = KeyStore.getInstance(KeyStore.getDefaultType()).apply {
                    load(null, null)
                    setCertificateEntry("servidor", certificado)
                }
                val fabrica = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
                    init(anclas)
                }
                fabrica.trustManagers.filterIsInstance<X509TrustManager>().single().checkServerTrusted(cadena, tipo)
            }
        }
        val tls = SSLContext.getInstance("TLS")
        tls.init(null, arrayOf(confianza), null)
        return Conexion(url, normal, tls.socketFactory)
    }

    private fun objeto(vararg pares: Pair<String, Any>) = JSONObject().apply {
        for ((campo, valor) in pares) put(campo, valor)
    }

    private fun <T> JSONArray.leer(fila: JSONObject.() -> T): List<T> =
        List(length()) { getJSONObject(it).fila() }
}
