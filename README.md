# Caparazón Pizza

Aplicación Android en Kotlin para gestionar clientes, pedidos, entregas y avisos de una pizzería. El personal y los clientes acceden a la misma base de datos desde sus teléfonos.

## Servidor

Requiere Python 3.10 o posterior. Para una instalación en red local, generar un certificado con OpenSSL. Sustituir `192.168.1.10` por la dirección IPv4 del equipo que alojará el servidor. Ejecutar desde la raíz del proyecto.

```sh
openssl req -x509 -newkey rsa:2048 -sha256 -days 365 -nodes -subj "/CN=Caparazon Pizza" -addext "subjectAltName=IP:192.168.1.10,IP:10.0.2.2" -out servidor/cert.pem -keyout servidor/llave.pem
python servidor/servidor.py --certificado servidor/cert.pem --llave servidor/llave.pem --base servidor/datos/eft.sqlite
```

1. Conectar los teléfonos a la red del servidor. Habilitar el puerto TCP 8443 en la red privada si el firewall lo requiere.
2. Compartir con cada usuario la dirección HTTPS y la huella SHA-256 que aparece en la consola. Mantener privada la llave del certificado.
3. En el primer inicio, usar el código de activación que muestra la consola para crear la cuenta de personal. Guardar su código de recuperación.
4. Desde el emulador de Android Studio en el equipo servidor, usar `https://10.0.2.2:8443`. En teléfonos físicos de la red local, usar la dirección IPv4 incluida en el certificado.
5. Para atender teléfonos desde redes distintas, alojar el servidor en una dirección HTTPS alcanzable por los usuarios e incluir ese dominio o dirección en el certificado.

## Android

Abrir el proyecto en Android Studio con JDK 17 y SDK 35. Se admite Android 8.0 o posterior. Ejecutar `.\gradlew.bat assembleDebug` para generar el APK en `app/build/outputs/apk/debug/`.

1. En **Conectar al servidor**, ingresar la dirección HTTPS y la huella entregadas por el personal.
2. En **Clientes**, registrar al cliente con su correo y contraseña inicial. Entregar sus credenciales y código de recuperación al titular de forma privada.
3. Crear un pedido con los datos de la pizza y la entrega. Asignar y guardar el repartidor antes de cambiar el estado a **En camino**.
4. Iniciar sesión como cliente en el segundo teléfono y conceder el permiso de notificaciones. Los pedidos y el historial se actualizan cada pocos segundos. El aviso de entrega próxima se genera cinco minutos antes del plazo estimado. Los plazos de hasta cinco minutos generan el aviso desde el despacho.
5. Publicar una promoción desde la cuenta de personal. El aviso se registra en la bandeja de las cuentas de clientes.
6. En **Olvidé mi contraseña**, ingresar el correo y el código de recuperación para cambiar la contraseña. La operación invalida el código y las sesiones previas y entrega un nuevo código.

El seguimiento en segundo plano funciona durante la sesión activa mediante el servicio de Android que aparece en las notificaciones. Si la sesión expira, el usuario cierra la aplicación a la fuerza o Android detiene el servicio, los avisos se consultan al ingresar nuevamente.

El servidor procesa los recordatorios aunque el cliente esté desconectado. En **Pedidos eliminados**, el personal puede consultar los eventos, responsables y cambios anteriores del pedido. La eliminación de la ficha del cliente también elimina sus pedidos conforme a la confirmación de esa operación. El filtro **Fecha de última actualización** se aplica al cambio más reciente de cada pedido.

## Windows ARM64

Para ejecutar el APK en Windows 11 ARM64 puede utilizarse [WSA-Next ARM64](https://github.com/wesmar/wsa-next/releases/tag/arm64-preview), una versión comunitaria experimental del subsistema Android.

1. Instalar WSA-Next ARM64 y completar los requisitos que indique su instalador.
2. Iniciar Android e instalar el APK mediante la opción de instalación de aplicaciones de WSA-Next.
3. Abrir Caparazón Pizza y conectar con la dirección HTTPS de la red local del servidor, incluida en su certificado, y su huella SHA-256.
4. Iniciar sesión con una cuenta registrada en ese servidor.

La dirección `10.0.2.2` es propia de Android Emulator. En WSA debe utilizarse una dirección alcanzable del servidor. El permiso de notificaciones y su integración con Windows deben comprobarse en la instalación utilizada.

## Arquitectura

| Componente | Responsabilidad |
| --- | --- |
| `servidor/servidor.py` | API HTTPS, autorización por rol, sesiones, recuperación, transacciones SQLite, historial y reglas de avisos. |
| `datos/Repositorio.kt` | Cliente HTTPS, validación de la huella del certificado y lectura de las entidades. |
| `modelo/Dominio.kt` | Entidades de clientes, pedidos, estados, eventos y avisos. |
| `ui/PizzaViewModel.kt` | Estado observable, operaciones de red fuera del hilo principal y manejo de errores. |
| `ui/MainActivity.kt` | Formularios, filtros, navegación y pantallas Compose. |
| `PizzaApp.kt` | Actualización periódica y publicación de notificaciones Android. |

## Verificación

```sh
python -m unittest discover -s servidor -p "test_*.py"
```

En Windows, `.\gradlew.bat assembleDebug lintDebug` compila y analiza la aplicación.
