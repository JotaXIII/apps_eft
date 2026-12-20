package cl.caparazonpizza.servicio

object Validadores {
    private val patronCorreo = Regex("^[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}$")
    private val patronTelefono = Regex("^\\+(\\d{2})\\s?\\(?(\\d{3})\\)?\\s?(\\d{3})[- ]?(\\d{4})$")
    private val movilChileno = Regex("^\\+56[ -]?(9)[ -]?(\\d{4})[ -]?(\\d{4})$")

    fun correoValido(correo: String): Boolean = patronCorreo.matches(correo.trim())

    fun formatearTelefono(telefono: String): String? {
        val numero = telefono.trim()
        movilChileno.matchEntire(numero)?.let { coincidencia ->
            val (movil, central, linea) = coincidencia.destructured
            return "+56 $movil $central $linea"
        }
        val coincidencia = patronTelefono.matchEntire(numero) ?: return null
        val (pais, area, central, linea) = coincidencia.destructured
        return "+$pais ($area) $central-$linea"
    }

    fun cantidadValida(cantidad: Int): Boolean = cantidad in 1..100
}
