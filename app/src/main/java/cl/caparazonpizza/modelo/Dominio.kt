package cl.caparazonpizza.modelo

enum class Estado(val titulo: String) {
    PREPARACION("En preparación"), CAMINO("En camino"), ENTREGADO("Entregado");

    val siguiente get() = entries.getOrNull(ordinal + 1)
}

enum class Tamano(val titulo: String) {
    INDIVIDUAL("Individual"), MEDIANA("Mediana"), FAMILIAR("Familiar")
}

data class Cuenta(val id: Long, val correo: String, val personal: Boolean)

data class Cliente(
    val id: Long = 0,
    val correo: String = "",
    val nombre: String = "",
    val telefono: String = "",
    val direccion: String = "",
    val preferencias: String = ""
)

data class Pedido(
    val id: Long = 0,
    val cliente: Long = 0,
    val pizza: String = "",
    val ingredientes: String = "",
    val tamano: Tamano = Tamano.MEDIANA,
    val entrega: String = "",
    val repartidor: String = "",
    val estado: Estado = Estado.PREPARACION,
    val minutosEntrega: Int = 15,
    val actualizado: Long = 0,
    val eliminado: Boolean = false
)

data class Evento(val pedido: Long, val fecha: Long, val detalle: String, val actor: String)
data class Aviso(val id: Long, val cliente: Long, val titulo: String, val detalle: String, val fecha: Long)
data class Datos(
    val clientes: List<Cliente> = emptyList(),
    val pedidos: List<Pedido> = emptyList(),
    val historial: List<Evento> = emptyList(),
    val avisos: List<Aviso> = emptyList()
)
