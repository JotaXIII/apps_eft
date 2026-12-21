package cl.caparazonpizza.ui

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import cl.caparazonpizza.R
import cl.caparazonpizza.modelo.*
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent { TemaPizza { Aplicacion(viewModel()) } }
    }
}

private enum class Seccion { PEDIDOS, CLIENTES, AVISOS, PROMOCION, PEDIDO, CLIENTE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Aplicacion(vm: PizzaViewModel) {
    val estado by vm.pantalla.collectAsStateWithLifecycle()
    val disponible by vm.disponible.collectAsStateWithLifecycle()
    val cuenta = estado.cuenta
    val permiso = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.seguimiento() }
    val ciclo = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(ciclo, vm) {
        ciclo.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.observar() }
    }
    LaunchedEffect(cuenta?.id) {
        if (cuenta?.personal == false) {
            if (Build.VERSION.SDK_INT >= 33) permiso.launch(Manifest.permission.POST_NOTIFICATIONS)
            else vm.seguimiento()
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("Caparazón Pizza") }, actions = {
                if (cuenta != null) TextButton(onClick = vm::salir, enabled = !estado.ocupado) { Text("Cerrar sesión") }
            })
        }
    ) { margen ->
        Column(Modifier.fillMaxSize().padding(margen).imePadding()) {
            if (estado.ocupado) LinearProgressIndicator(Modifier.fillMaxWidth())
            AnimatedVisibility(visible = cuenta != null && !disponible, enter = fadeIn(), exit = fadeOut()) {
                Text("Sin conexión. Mostrando los últimos datos recibidos.", Modifier.fillMaxWidth().padding(16.dp))
            }
            AnimatedVisibility(visible = estado.error != null, enter = fadeIn(), exit = fadeOut()) {
                Surface(color = MaterialTheme.colorScheme.errorContainer) {
                    Text(estado.error.orEmpty(), Modifier.fillMaxWidth().padding(16.dp),
                        color = MaterialTheme.colorScheme.onErrorContainer)
                }
            }
            when {
                !estado.conexion -> ConexionForm(estado.ocupado, vm)
                estado.inicializado == null -> if (!estado.ocupado) {
                    Button(vm::iniciar, Modifier.padding(16.dp)) { Text("Reintentar") }
                    TextButton(vm::editarConexion, Modifier.padding(horizontal = 16.dp)) { Text("Cambiar servidor") }
                }
                cuenta == null -> Acceso(estado, vm)
                else -> key(cuenta.id) { Operacion(estado, cuenta, vm) }
            }
        }
    }
    estado.codigo?.let { codigo ->
        val contexto = LocalContext.current
        var copiado by remember(codigo) { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = {},
            title = { Text("Código de recuperación") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Guarda este código en un lugar seguro. Se muestra una sola vez.")
                    Text(codigo, style = MaterialTheme.typography.titleMedium)
                }
            },
            confirmButton = { TextButton(vm::limpiar) { Text("Código guardado") } },
            dismissButton = {
                TextButton({
                    val contenido = ClipData.newPlainText("Código de recuperación", codigo)
                    if (Build.VERSION.SDK_INT >= 33) {
                        contenido.description.extras = android.os.PersistableBundle().apply {
                            putBoolean(android.content.ClipDescription.EXTRA_IS_SENSITIVE, true)
                        }
                    }
                    (contexto.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                        .setPrimaryClip(contenido)
                    copiado = true
                }) { Text(if (copiado) "Código copiado" else "Copiar código") }
            }
        )
    }
}

@Composable
private fun ConexionForm(ocupado: Boolean, vm: PizzaViewModel) {
    var url by rememberSaveable { mutableStateOf("") }
    var huella by rememberSaveable { mutableStateOf("") }
    Formulario {
        Text("Conectar al servidor", style = MaterialTheme.typography.headlineMedium)
        Campo("Dirección HTTPS", url, { url = it }, teclado = KeyboardType.Uri)
        Campo("Huella SHA-256", huella, { huella = it })
        Button({ vm.conectar(url, huella) }, enabled = !ocupado) { Text("Conectar") }
    }
}

@Composable
private fun Acceso(estado: Pantalla, vm: PizzaViewModel) {
    var recuperar by rememberSaveable { mutableStateOf(false) }
    var correo by rememberSaveable { mutableStateOf("") }
    var clave by remember { mutableStateOf("") }
    var codigo by remember { mutableStateOf("") }
    var activacion by remember { mutableStateOf("") }
    val configurar = estado.inicializado == false

    Formulario {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            Image(painterResource(R.drawable.logo), null, Modifier.size(56.dp))
            Text(
                when {
                    configurar -> "Configurar personal"
                    recuperar -> "Recuperar acceso"
                    else -> "Iniciar sesión"
                },
                style = MaterialTheme.typography.headlineMedium
            )
        }
        Campo("Correo", correo, { correo = it }, teclado = KeyboardType.Email)
        if (configurar) Campo("Código de activación", activacion, { activacion = it }, secreto = true)
        if (recuperar) Campo("Código de recuperación", codigo, { codigo = it }, secreto = true)
        Campo(if (recuperar) "Nueva contraseña" else "Contraseña", clave, { clave = it }, secreto = true)
        val limpiarClave = { clave = ""; codigo = ""; activacion = ""; recuperar = false }
        Button(
            onClick = {
                when {
                    configurar -> vm.configurar(correo, clave, activacion.trim(), limpiarClave)
                    recuperar -> vm.recuperar(correo, codigo.trim(), clave, limpiarClave)
                    else -> vm.entrar(correo, clave, limpiarClave)
                }
            }, enabled = !estado.ocupado, modifier = Modifier.fillMaxWidth()
        ) { Text(if (configurar) "Crear cuenta" else if (recuperar) "Restablecer contraseña" else "Ingresar") }
        if (!configurar) TextButton(
            onClick = { recuperar = !recuperar; clave = ""; codigo = ""; vm.limpiar() },
            enabled = !estado.ocupado
        ) { Text(if (recuperar) "Volver al inicio de sesión" else "Olvidé mi contraseña") }
        TextButton(vm::editarConexion, enabled = !estado.ocupado) { Text("Cambiar servidor") }
    }
}

@Composable
private fun Operacion(estado: Pantalla, cuenta: Cuenta, vm: PizzaViewModel) {
    val datos = estado.datos
    var seccion by rememberSaveable { mutableStateOf(Seccion.PEDIDOS) }
    var seleccion by rememberSaveable { mutableLongStateOf(0) }
    val elegir: (Seccion, Long) -> Unit = { destino, id ->
        vm.limpiarError()
        seleccion = id
        seccion = destino
    }
    val volver = {
        elegir(if (seccion == Seccion.CLIENTE) Seccion.CLIENTES else Seccion.PEDIDOS, 0)
    }
    BackHandler(seccion != Seccion.PEDIDOS && !estado.ocupado, volver)
    if (seccion in listOf(Seccion.PEDIDO, Seccion.CLIENTE)) {
        TextButton(volver, enabled = !estado.ocupado, modifier = Modifier.padding(start = 8.dp)) { Text("Volver") }
    } else {
        TabRow(
            selectedTabIndex = if (seccion == Seccion.PEDIDOS) 0 else if (seccion == Seccion.PROMOCION) 2 else 1
        ) {
            Tab(seccion == Seccion.PEDIDOS, { elegir(Seccion.PEDIDOS, 0) }, enabled = !estado.ocupado, text = { Text("Pedidos") })
            if (cuenta.personal) {
                Tab(seccion == Seccion.CLIENTES, { elegir(Seccion.CLIENTES, 0) }, enabled = !estado.ocupado, text = { Text("Clientes") })
                Tab(seccion == Seccion.PROMOCION, { elegir(Seccion.PROMOCION, 0) }, enabled = !estado.ocupado, text = { Text("Promociones") })
            } else {
                Tab(seccion == Seccion.AVISOS, { elegir(Seccion.AVISOS, 0) }, enabled = !estado.ocupado, text = { Text("Avisos") })
            }
        }
    }

    when (seccion) {
        Seccion.PEDIDOS -> ListaPedidos(datos, cuenta.personal, estado.ocupado) { elegir(Seccion.PEDIDO, it) }
        Seccion.CLIENTES -> ListaClientes(datos.clientes, estado.ocupado) { elegir(Seccion.CLIENTE, it) }
        Seccion.PEDIDO -> {
            val pedido = datos.pedidos.firstOrNull { it.id == seleccion }
            if (pedido != null || (seleccion == 0L && cuenta.personal)) {
                key(seleccion) {
                    PedidoForm(pedido ?: Pedido(), datos, cuenta.personal, estado.ocupado, vm, volver)
                }
            }
        }
        Seccion.CLIENTE -> {
            val cliente = datos.clientes.firstOrNull { it.id == seleccion }
            if (cliente != null || seleccion == 0L) key(seleccion) {
                ClienteForm(cliente ?: Cliente(), estado.ocupado, vm, volver)
            }
        }
        Seccion.PROMOCION -> PromocionForm(estado.ocupado, vm, volver)
        Seccion.AVISOS -> LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (datos.avisos.isEmpty()) item { Text("Todavía no tienes avisos.") }
            items(datos.avisos, key = { it.id }) { aviso ->
                Tarjeta(aviso.titulo, aviso.detalle, momento(aviso.fecha))
            }
        }
    }
}

@Composable
private fun ListaPedidos(datos: Datos, personal: Boolean, ocupado: Boolean, abrir: (Long) -> Unit) {
    var busqueda by rememberSaveable { mutableStateOf("") }
    var estado by rememberSaveable { mutableStateOf("Todos los estados") }
    var repartidor by rememberSaveable { mutableStateOf("Todos los repartidores") }
    var fecha by rememberSaveable { mutableStateOf("Cualquier fecha") }
    var orden by rememberSaveable { mutableStateOf("Más recientes") }
    var eliminados by rememberSaveable { mutableStateOf(false) }
    var filtros by rememberSaveable { mutableStateOf(false) }
    val clientes = remember(datos.clientes) { datos.clientes.associateBy { it.id } }
    val equipos = remember(datos.pedidos) { datos.pedidos.map { it.repartidor }.filter { it.isNotBlank() }.distinct().sorted() }
    val hoy = LocalDate.now()
    val lista = remember(datos.pedidos, clientes, busqueda, estado, repartidor, fecha, orden, eliminados, hoy) {
        val seleccion = datos.pedidos.filter {
            val dia = Instant.ofEpochMilli(it.actualizado).atZone(ZoneId.systemDefault()).toLocalDate()
            it.eliminado == eliminados &&
                (estado == "Todos los estados" || it.estado.titulo == estado) &&
                (repartidor == "Todos los repartidores" || it.repartidor == repartidor) &&
                (fecha == "Cualquier fecha" || dia == hoy ||
                    (fecha == "Últimos 7 días" && dia in hoy.minusDays(6)..hoy)) &&
                listOf(it.id.toString(), it.pizza, clientes[it.cliente]?.nombre.orEmpty()).any { texto ->
                    texto.contains(busqueda.trim(), ignoreCase = true)
                }
        }
        if (orden == "Más recientes") seleccion.sortedByDescending { it.actualizado } else seleccion.sortedBy { it.actualizado }
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            if (personal) Button({ abrir(0) }, enabled = !ocupado) { Text("Nuevo pedido") }
            if (personal) Selector(
                if (eliminados) "Pedidos eliminados" else "Pedidos activos",
                listOf("Pedidos activos", "Pedidos eliminados")
            ) {
                eliminados = it == "Pedidos eliminados"
                estado = "Todos los estados"
                repartidor = "Todos los repartidores"
                fecha = "Cualquier fecha"
                busqueda = ""
            }
            Campo("Buscar pedido", busqueda, { busqueda = it })
            TextButton({ filtros = !filtros }) { Text(if (filtros) "Ocultar filtros" else "Filtrar y ordenar") }
            AnimatedVisibility(filtros, enter = fadeIn(), exit = fadeOut()) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Selector(estado, listOf("Todos los estados") + Estado.entries.map { it.titulo }) { estado = it }
                    if (personal) Selector(repartidor, listOf("Todos los repartidores") + equipos) { repartidor = it }
                    Text("Fecha de última actualización")
                    Selector(fecha, listOf("Cualquier fecha", "Hoy", "Últimos 7 días")) { fecha = it }
                    Selector(orden, listOf("Más recientes", "Más antiguos")) { orden = it }
                }
            }
        }
        if (lista.isEmpty()) item { Text("Sin pedidos para mostrar.") }
        items(lista, key = { it.id }) { pedido ->
            Card(onClick = { abrir(pedido.id) }, enabled = !ocupado, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("#" + pedido.id + " · " + pedido.pizza, style = MaterialTheme.typography.titleMedium)
                    Text(if (pedido.eliminado) "Eliminado" else pedido.estado.titulo, color = MaterialTheme.colorScheme.primary)
                    if (personal) Text(clientes[pedido.cliente]?.nombre.orEmpty() + " · " + pedido.repartidor.ifBlank { "Sin asignar" })
                    Text(momento(pedido.actualizado), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun ListaClientes(clientes: List<Cliente>, ocupado: Boolean, abrir: (Long) -> Unit) {
    var buscar by rememberSaveable { mutableStateOf("") }
    var orden by rememberSaveable { mutableStateOf("Nombre A–Z") }
    val lista = remember(clientes, buscar, orden) {
        val encontrados = clientes.filter {
            listOf(it.nombre, it.correo, it.telefono).any { texto -> texto.contains(buscar.trim(), ignoreCase = true) }
        }.sortedBy { it.nombre.lowercase() }
        if (orden == "Nombre A–Z") encontrados else encontrados.asReversed()
    }
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Button({ abrir(0) }, enabled = !ocupado) { Text("Nuevo cliente") }
            Campo("Buscar cliente", buscar, { buscar = it })
            Selector(orden, listOf("Nombre A–Z", "Nombre Z–A")) { orden = it }
        }
        if (lista.isEmpty()) item { Text("Sin clientes para mostrar.") }
        items(lista, key = { it.id }) { cliente ->
            Card(onClick = { abrir(cliente.id) }, enabled = !ocupado, modifier = Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(cliente.nombre, style = MaterialTheme.typography.titleMedium)
                    Text(cliente.correo)
                    Text(cliente.telefono)
                }
            }
        }
    }
}

@Composable
private fun ClienteForm(cliente: Cliente, ocupado: Boolean, vm: PizzaViewModel, volver: () -> Unit) {
    var nombre by rememberSaveable { mutableStateOf(cliente.nombre) }
    var correo by rememberSaveable { mutableStateOf(cliente.correo) }
    var telefono by rememberSaveable { mutableStateOf(cliente.telefono) }
    var direccion by rememberSaveable { mutableStateOf(cliente.direccion) }
    var preferencias by rememberSaveable { mutableStateOf(cliente.preferencias) }
    var clave by remember { mutableStateOf("") }
    var borrar by rememberSaveable { mutableStateOf(false) }
    Formulario {
        Text(if (cliente.id == 0L) "Nuevo cliente" else "Editar cliente", style = MaterialTheme.typography.headlineMedium)
        Campo("Nombre", nombre, { nombre = it })
        Campo("Correo", correo, { correo = it }, teclado = KeyboardType.Email, editable = cliente.id == 0L)
        Campo("Teléfono con código de país", telefono, { telefono = it }, teclado = KeyboardType.Phone)
        Campo("Dirección", direccion, { direccion = it })
        Campo("Preferencias de compra", preferencias, { preferencias = it })
        if (cliente.id == 0L) Campo("Contraseña inicial", clave, { clave = it }, secreto = true)
        Button({
            vm.guardar(cliente.copy(correo = correo, nombre = nombre, telefono = telefono,
                direccion = direccion, preferencias = preferencias), clave, volver)
        }, enabled = !ocupado) { Text("Guardar cliente") }
        if (cliente.id != 0L) TextButton({ borrar = true }, enabled = !ocupado) { Text("Eliminar cliente") }
    }
    if (borrar) Confirmar("Eliminar cliente", "Se eliminarán su cuenta y sus pedidos.", { borrar = false }) {
        borrar = false
        vm.eliminarCliente(cliente.id, volver)
    }
}

@Composable
private fun PedidoForm(pedido: Pedido, datos: Datos, personal: Boolean, ocupado: Boolean, vm: PizzaViewModel, volver: () -> Unit) {
    var cliente by rememberSaveable { mutableLongStateOf(pedido.cliente) }
    var pizza by rememberSaveable { mutableStateOf(pedido.pizza) }
    var ingredientes by rememberSaveable { mutableStateOf(pedido.ingredientes) }
    var tamano by rememberSaveable { mutableStateOf(pedido.tamano) }
    var entrega by rememberSaveable { mutableStateOf(pedido.entrega) }
    var repartidor by rememberSaveable { mutableStateOf(pedido.repartidor) }
    var minutos by rememberSaveable { mutableStateOf(pedido.minutosEntrega.toString()) }
    var borrar by rememberSaveable { mutableStateOf(false) }
    Formulario {
        Text(if (pedido.id == 0L) "Nuevo pedido" else "Pedido #" + pedido.id, style = MaterialTheme.typography.headlineMedium)
        if (pedido.id != 0L) Text(if (pedido.eliminado) "Eliminado" else pedido.estado.titulo,
            color = MaterialTheme.colorScheme.primary)
        if (personal && !pedido.eliminado) {
            val nombres = datos.clientes.associateBy { it.nombre + " · " + it.correo }
            val elegido = nombres.entries.firstOrNull { it.value.id == cliente }?.key
            if (pedido.id == 0L && nombres.isNotEmpty()) {
                Selector(elegido ?: "Seleccionar cliente", nombres.keys.sorted()) { cliente = nombres.getValue(it).id }
            } else Text(elegido ?: "Registra un cliente antes de crear un pedido.")
            Campo("Tipo de pizza", pizza, { pizza = it })
            Campo("Ingredientes", ingredientes, { ingredientes = it })
            Selector(tamano.titulo, Tamano.entries.map { it.titulo }) { valor ->
                tamano = Tamano.entries.first { it.titulo == valor }
            }
            Campo("Preferencias de entrega", entrega, { entrega = it })
            Campo("Repartidor", repartidor, { repartidor = it })
            Campo("Minutos estimados desde el despacho", minutos, { minutos = it }, teclado = KeyboardType.Number,
                editable = pedido.estado == Estado.PREPARACION)
            Button({
                vm.guardar(pedido.copy(cliente = cliente, pizza = pizza, ingredientes = ingredientes,
                    tamano = tamano, entrega = entrega, repartidor = repartidor, minutosEntrega = minutos.toIntOrNull() ?: 0), volver)
            }, enabled = !ocupado && cliente > 0) { Text("Guardar pedido") }
            pedido.estado.siguiente?.let { siguiente ->
                if (pedido.id != 0L) OutlinedButton({ vm.avanzar(pedido) }, enabled = !ocupado) {
                    Text("Cambiar a " + siguiente.titulo.lowercase())
                }
            }
            if (pedido.id != 0L) TextButton({ borrar = true }, enabled = !ocupado) { Text("Eliminar pedido") }
        } else {
            Tarjeta(pedido.pizza, pedido.ingredientes, pedido.tamano.titulo)
            Text("Entrega · " + pedido.entrega)
        }
        if (pedido.id != 0L) {
            HorizontalDivider()
            Text("Historial", style = MaterialTheme.typography.titleLarge)
            for (evento in datos.historial.filter { it.pedido == pedido.id }) {
                Tarjeta(evento.detalle, momento(evento.fecha), evento.actor.ifBlank { null })
            }
        }
    }
    if (borrar) Confirmar("Eliminar pedido", "El pedido saldrá de la lista activa. Su historial quedará disponible para el personal.", { borrar = false }) {
        borrar = false
        vm.eliminarPedido(pedido.id, volver)
    }
}

@Composable
private fun PromocionForm(ocupado: Boolean, vm: PizzaViewModel, volver: () -> Unit) {
    var titulo by rememberSaveable { mutableStateOf("") }
    var detalle by rememberSaveable { mutableStateOf("") }
    Formulario {
        Text("Publicar promoción", style = MaterialTheme.typography.headlineMedium)
        Campo("Título", titulo, { titulo = it })
        Campo("Detalle", detalle, { detalle = it })
        Button({ vm.promocion(titulo, detalle, volver) }, enabled = !ocupado) { Text("Publicar") }
    }
}

@Composable
private fun Formulario(contenido: @Composable ColumnScope.() -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp), content = contenido)
}

@Composable
private fun Campo(etiqueta: String, valor: String, cambio: (String) -> Unit, secreto: Boolean = false,
    teclado: KeyboardType = KeyboardType.Text, editable: Boolean = true) {
    OutlinedTextField(valor, { if (it.length <= 500) cambio(it) }, Modifier.fillMaxWidth(),
        label = { Text(etiqueta) }, singleLine = true, readOnly = !editable,
        visualTransformation = if (secreto) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secreto) KeyboardType.Password else teclado))
}

@Composable
private fun Selector(valor: String, opciones: List<String>, cambio: (String) -> Unit) {
    var abierto by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ abierto = true }, modifier = Modifier.fillMaxWidth()) {
            Text(valor, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text("▾")
        }
        DropdownMenu(abierto, { abierto = false }, modifier = Modifier.heightIn(max = 360.dp)) {
            for (opcion in opciones) DropdownMenuItem(
                text = { Text(opcion) }, onClick = { abierto = false; cambio(opcion) }
            )
        }
    }
}

@Composable
private fun Tarjeta(titulo: String, detalle: String, pie: String? = null) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(titulo, style = MaterialTheme.typography.titleMedium)
            Text(detalle)
            if (pie != null) Text(pie, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun Confirmar(titulo: String, mensaje: String, cerrar: () -> Unit, confirmar: () -> Unit) {
    AlertDialog(onDismissRequest = cerrar, title = { Text(titulo) }, text = { Text(mensaje) },
        confirmButton = { TextButton(confirmar) { Text("Eliminar") } },
        dismissButton = { TextButton(cerrar) { Text("Cancelar") } })
}

private val formato = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")
private fun momento(fecha: Long) = Instant.ofEpochMilli(fecha).atZone(ZoneId.systemDefault()).format(formato)

