import argparse
import hashlib
import hmac
import json
import logging
import os
import re
import secrets
import sqlite3
import ssl
import time
from threading import Event, Thread
from contextlib import contextmanager
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path


ESTADOS = ("PREPARACION", "CAMINO", "ENTREGADO")
TITULOS = ("En preparación", "En camino", "Entregado")
TAMANOS = ("INDIVIDUAL", "MEDIANA", "FAMILIAR")


class Rechazo(Exception):
    def __init__(self, mensaje, estado=400):
        super().__init__(mensaje)
        self.estado = estado


def exigir(condicion, mensaje, estado=400):
    if not condicion:
        raise Rechazo(mensaje, estado)


def campo(datos, nombre, obligatorio=True, limite=500, recortar=True):
    valor = datos.get(nombre, "")
    exigir(isinstance(valor, str), "Campo inválido: " + nombre)
    valor = valor.strip() if recortar else valor
    exigir(len(valor) <= limite and (not obligatorio or valor.strip()), "Revisa el campo " + nombre + ".")
    return valor


def numero(datos, nombre, minimo=0, maximo=2**53):
    valor = datos.get(nombre)
    exigir(type(valor) is int and minimo <= valor <= maximo, "Valor inválido: " + nombre)
    return valor


def proteger(secreto, sal=None):
    sal = secrets.token_bytes(16) if sal is None else sal
    return sal + hashlib.pbkdf2_hmac("sha256", secreto.encode(), sal, 600_000)


def coincide(secreto, registro):
    return hmac.compare_digest(proteger(secreto, registro[:16]), registro)


def clave(datos):
    valor = campo(datos, "contraseña", limite=128, recortar=False)
    exigir(len(valor) >= 10, "La contraseña debe tener entre 10 y 128 caracteres.")
    return valor


def correo(datos):
    valor = campo(datos, "correo", limite=254).lower()
    exigir(re.fullmatch(r"[a-z0-9._%+-]+@[a-z0-9.-]+\.[a-z]{2,}", valor), "Ingresa un correo válido.")
    return valor


def instante():
    return time.time_ns() // 1_000_000


class Servicio:
    def __init__(self, archivo, configuracion):
        self.archivo = archivo
        self.configuracion = configuracion
        with self.conexion() as db:
            db.executescript("""
                PRAGMA journal_mode=WAL;
                CREATE TABLE IF NOT EXISTS cuentas (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, correo TEXT UNIQUE NOT NULL,
                    clave BLOB NOT NULL, recuperacion BLOB NOT NULL, personal INTEGER NOT NULL
                );
                CREATE TABLE IF NOT EXISTS accesos (
                    token TEXT PRIMARY KEY, cuenta INTEGER NOT NULL REFERENCES cuentas(id) ON DELETE CASCADE,
                    vence INTEGER NOT NULL
                );
                CREATE TABLE IF NOT EXISTS intentos (
                    origen TEXT PRIMARY KEY, siguiente INTEGER NOT NULL
                );
                CREATE TABLE IF NOT EXISTS clientes (
                    id INTEGER PRIMARY KEY REFERENCES cuentas(id) ON DELETE CASCADE, nombre TEXT NOT NULL,
                    telefono TEXT NOT NULL, direccion TEXT NOT NULL, preferencias TEXT NOT NULL
                );
                CREATE TABLE IF NOT EXISTS pedidos (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, cliente INTEGER NOT NULL REFERENCES clientes(id) ON DELETE CASCADE,
                    pizza TEXT NOT NULL, ingredientes TEXT NOT NULL, tamano TEXT NOT NULL, entrega TEXT NOT NULL,
                    repartidor TEXT NOT NULL, estado TEXT NOT NULL, minutosEntrega INTEGER NOT NULL,
                    actualizado INTEGER NOT NULL, recordatorio INTEGER
                );
                CREATE TABLE IF NOT EXISTS eventos (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, pedido INTEGER NOT NULL REFERENCES pedidos(id) ON DELETE CASCADE,
                    fecha INTEGER NOT NULL, detalle TEXT NOT NULL
                );
                CREATE TABLE IF NOT EXISTS avisos (
                    id INTEGER PRIMARY KEY AUTOINCREMENT, cliente INTEGER NOT NULL REFERENCES clientes(id) ON DELETE CASCADE,
                    titulo TEXT NOT NULL, detalle TEXT NOT NULL, fecha INTEGER NOT NULL
                );
                CREATE INDEX IF NOT EXISTS pedidos_cliente ON pedidos(cliente);
                CREATE INDEX IF NOT EXISTS pedidos_recordatorios ON pedidos(recordatorio);
                CREATE INDEX IF NOT EXISTS eventos_pedido ON eventos(pedido);
                CREATE INDEX IF NOT EXISTS avisos_cliente ON avisos(cliente);
            """)
            db.execute("BEGIN IMMEDIATE")
            for tabla, columna, tipo in (
                ("pedidos", "eliminado", "INTEGER NOT NULL DEFAULT 0"),
                ("eventos", "actor", "TEXT NOT NULL DEFAULT ''"),
            ):
                if not any(fila["name"] == columna for fila in db.execute(f"PRAGMA table_info({tabla})")):
                    db.execute(f"ALTER TABLE {tabla} ADD COLUMN {columna} {tipo}")
        self.vacio = proteger(secrets.token_urlsafe(24))

    @contextmanager
    def conexion(self):
        db = sqlite3.connect(self.archivo, timeout=10)
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA foreign_keys=ON")
        try:
            with db:
                yield db
        finally:
            db.close()

    @staticmethod
    def inicializado(db):
        return db.execute("SELECT 1 FROM cuentas WHERE personal=1").fetchone() is not None

    @staticmethod
    def crear_cuenta(db, email, contrasena, personal):
        exigir(db.execute("SELECT 1 FROM cuentas WHERE correo=?", (email,)).fetchone() is None,
               "El correo ya está registrado.")
        codigo = secrets.token_urlsafe(18)
        cursor = db.execute("INSERT INTO cuentas(correo,clave,recuperacion,personal) VALUES(?,?,?,?)",
                            (email, proteger(contrasena), proteger(codigo), personal))
        return cursor.lastrowid, codigo

    def autenticar(self, db, datos, origen, recuperar):
        email = correo(datos)
        secreto = campo(datos, "codigo" if recuperar else "contraseña", limite=128, recortar=recuperar)
        ahora = instante()
        db.execute("BEGIN IMMEDIATE")
        db.execute("DELETE FROM intentos WHERE siguiente<=?", (ahora,))
        limite = db.execute("SELECT siguiente FROM intentos WHERE origen=?", (origen,)).fetchone()
        exigir(not limite, "Espera unos segundos antes de volver a intentar.", 429)
        db.execute("INSERT INTO intentos VALUES(?,?)", (origen, ahora + 2000))
        db.commit()
        cuenta = db.execute("SELECT * FROM cuentas WHERE correo=?", (email,)).fetchone()
        columna = "recuperacion" if recuperar else "clave"
        registro = cuenta[columna] if cuenta else self.vacio
        correcto = coincide(secreto, registro)
        mensaje = "Correo o código de recuperación incorrecto." if recuperar else "Correo o contraseña incorrectos."
        exigir(correcto and cuenta is not None, mensaje, 401)
        db.execute("BEGIN IMMEDIATE")
        vigente = db.execute("SELECT * FROM cuentas WHERE id=?", (cuenta["id"],)).fetchone()
        exigir(vigente is not None and vigente[columna] == registro, mensaje, 401)
        db.execute("DELETE FROM intentos WHERE origen=?", (origen,))
        if recuperar:
            nuevo = secrets.token_urlsafe(18)
            db.execute("UPDATE cuentas SET clave=?,recuperacion=? WHERE id=?",
                       (proteger(clave(datos)), proteger(nuevo), cuenta["id"]))
            db.execute("DELETE FROM accesos WHERE cuenta=?", (cuenta["id"],))
            return {"codigo": nuevo}
        token = secrets.token_urlsafe(32)
        db.execute("DELETE FROM accesos WHERE vence<=?", (ahora,))
        db.execute("INSERT INTO accesos VALUES(?,?,?)",
                   (self.huella_token(token), cuenta["id"], ahora + 12 * 60 * 60 * 1000))
        return {"token": token, "id": cuenta["id"], "correo": email, "personal": bool(cuenta["personal"])}

    @staticmethod
    def huella_token(token):
        return hashlib.sha256(token.encode()).hexdigest()

    @staticmethod
    def aviso(db, cliente, titulo, detalle, fecha):
        db.execute("INSERT INTO avisos(cliente,titulo,detalle,fecha) VALUES(?,?,?,?)",
                   (cliente, titulo, detalle, fecha))

    @staticmethod
    def evento(db, pedido, fecha, detalle, actor):
        db.execute("INSERT INTO eventos(pedido,fecha,detalle,actor) VALUES(?,?,?,?)", (pedido, fecha, detalle, actor))

    def procesar_recordatorios(self, db, ahora):
        pendientes = db.execute(
            "SELECT id,cliente FROM pedidos WHERE recordatorio<=? AND estado='CAMINO' AND eliminado=0", (ahora,)
        ).fetchall()
        for pedido in pendientes:
            self.aviso(db, pedido["cliente"], "Entrega próxima",
                       f"El pedido #{pedido['id']} está próximo a llegar.", ahora)
            db.execute("UPDATE pedidos SET recordatorio=NULL WHERE id=?", (pedido["id"],))

    def revisar_recordatorios(self):
        with self.conexion() as db:
            db.execute("BEGIN IMMEDIATE")
            self.procesar_recordatorios(db, instante())

    def consultar(self, db, cuenta):
        cliente = cuenta["id"]
        personal = cuenta["personal"]
        filtros = () if personal else (cliente,)
        consulta_clientes = "SELECT c.*,a.correo FROM clientes c JOIN cuentas a ON a.id=c.id"
        consulta_pedidos = "SELECT p.* FROM pedidos p"
        actor = "e.actor" if personal else "'Personal'"
        consulta_eventos = f"SELECT e.pedido,e.fecha,e.detalle,{actor} AS actor FROM eventos e JOIN pedidos p ON p.id=e.pedido"
        pedidos_cliente = "" if personal else " WHERE p.cliente=? AND p.eliminado=0"
        return {
            "clientes": [dict(f) for f in db.execute(consulta_clientes + ("" if personal else " WHERE c.id=?"), filtros)],
            "pedidos": [dict(f) for f in db.execute(consulta_pedidos + pedidos_cliente, filtros)],
            "historial": [dict(f) for f in db.execute(
                consulta_eventos + pedidos_cliente + " ORDER BY e.id DESC", filtros)],
            "avisos": [] if personal else [dict(f) for f in db.execute(
                "SELECT * FROM avisos WHERE cliente=? ORDER BY id DESC", (cliente,))]
        }

    def guardar_cliente(self, db, datos):
        cliente = numero(datos, "id")
        telefono = campo(datos, "teléfono", limite=32)
        digitos = re.sub(r"[ ()-]", "", telefono)
        exigir(re.fullmatch(r"\+[1-9]\d{7,14}", digitos), "Ingresa el teléfono con código de país.")
        valores = (campo(datos, "nombre"), telefono, campo(datos, "dirección"), campo(datos, "preferencias", False))
        if cliente == 0:
            cliente, codigo = self.crear_cuenta(db, correo(datos), clave(datos), False)
            db.execute("INSERT INTO clientes(id,nombre,telefono,direccion,preferencias) VALUES(?,?,?,?,?)",
                       (cliente, *valores))
            return {"codigo": codigo}
        actualizado = db.execute("UPDATE clientes SET nombre=?,telefono=?,direccion=?,preferencias=? WHERE id=?",
                                (*valores, cliente))
        exigir(actualizado.rowcount == 1, "El cliente ya no existe.", 404)
        return {}

    def guardar_pedido(self, db, datos, actor):
        pedido = numero(datos, "id")
        cliente = numero(datos, "cliente", 1)
        exigir(db.execute("SELECT 1 FROM clientes WHERE id=?", (cliente,)).fetchone(), "El cliente ya no existe.", 404)
        fecha = instante()
        tamano = campo(datos, "tamaño")
        exigir(tamano in TAMANOS, "Selecciona un tamaño válido.")
        repartidor = campo(datos, "repartidor", False)
        valores = (campo(datos, "pizza"), campo(datos, "ingredientes"), tamano, campo(datos, "entrega"),
                   repartidor, numero(datos, "minutosEntrega", 1, 180), fecha)
        if pedido == 0:
            pedido = db.execute("""
                INSERT INTO pedidos(pizza,ingredientes,tamano,entrega,repartidor,minutosEntrega,actualizado,cliente,estado)
                VALUES(?,?,?,?,?,?,?,?,'PREPARACION')
            """, (*valores, cliente)).lastrowid
            self.evento(db, pedido, fecha, "Pedido registrado", actor)
            if repartidor:
                self.evento(db, pedido, fecha, "Repartidor asignado: " + repartidor, actor)
            self.aviso(db, cliente, "Pedido recibido", f"Pedido #{pedido} en preparación.", fecha)
        else:
            actual = db.execute("SELECT * FROM pedidos WHERE id=? AND eliminado=0", (pedido,)).fetchone()
            exigir(actual is not None, "El pedido ya no existe.", 404)
            exigir(actual["cliente"] == cliente, "El cliente de un pedido existente es fijo.")
            exigir(actual["estado"] != "CAMINO" or repartidor, "El pedido en camino requiere repartidor.")
            db.execute("""
                UPDATE pedidos SET pizza=?,ingredientes=?,tamano=?,entrega=?,repartidor=?,minutosEntrega=?,actualizado=?
                WHERE id=?
            """, (*valores, pedido))
            campos = {
                "pizza": "Tipo de pizza", "ingredientes": "Ingredientes", "tamano": "Tamaño",
                "entrega": "Preferencias de entrega", "repartidor": "Repartidor", "minutosEntrega": "Plazo en minutos"
            }
            for (campo_pedido, etiqueta), nuevo in zip(campos.items(), valores[:-1]):
                previo = actual[campo_pedido]
                if nuevo != previo:
                    self.evento(db, pedido, fecha, f"{etiqueta}: {previo or 'Sin dato'} → {nuevo or 'Sin dato'}", actor)
        return {}

    def avanzar(self, db, pedido, esperado, actor):
        actual = db.execute("SELECT * FROM pedidos WHERE id=? AND eliminado=0", (pedido,)).fetchone()
        exigir(actual is not None, "El pedido ya no existe.", 404)
        exigir(actual["estado"] == esperado, "El estado cambió en otro dispositivo. Revisa el pedido.", 409)
        posicion = ESTADOS.index(actual["estado"]) + 1
        exigir(posicion < len(ESTADOS), "El pedido ya fue entregado.")
        exigir(actual["repartidor"], "Asigna un repartidor antes de despachar.")
        fecha = instante()
        if posicion == 2 and actual["recordatorio"] is not None and actual["recordatorio"] <= fecha:
            self.procesar_recordatorios(db, fecha)
        recordatorio = fecha + max(0, actual["minutosEntrega"] - 5) * 60_000 if posicion == 1 else None
        db.execute("UPDATE pedidos SET estado=?,actualizado=?,recordatorio=? WHERE id=?",
                   (ESTADOS[posicion], fecha, recordatorio, pedido))
        self.evento(db, pedido, fecha, TITULOS[posicion], actor)
        self.aviso(db, actual["cliente"], TITULOS[posicion], f"Pedido #{pedido}", fecha)
        return {}

    def ejecutar(self, ruta, datos, token, origen):
        with self.conexion() as db:
            if ruta == "/estado":
                return {"inicializado": self.inicializado(db)}
            if ruta in ("/entrar", "/recuperar"):
                return self.autenticar(db, datos, origen, ruta == "/recuperar")
            if ruta == "/configurar":
                db.execute("BEGIN IMMEDIATE")
                exigir(not self.inicializado(db), "El personal ya está configurado.", 409)
                exigir(hmac.compare_digest(campo(datos, "activación").encode(), self.configuracion.encode()),
                       "Código de activación incorrecto.", 403)
                return {"codigo": self.crear_cuenta(db, correo(datos), clave(datos), True)[1]}

            exigir(token and len(token) <= 128, "Inicia sesión.", 401)
            huella = self.huella_token(token)
            db.execute("BEGIN" if ruta == "/datos" else "BEGIN IMMEDIATE")
            cuenta = db.execute("""
                SELECT c.id,c.personal,c.correo FROM cuentas c JOIN accesos a ON a.cuenta=c.id
                WHERE a.token=? AND a.vence>?
            """, (huella, instante())).fetchone()
            exigir(cuenta is not None, "La sesión terminó. Vuelve a ingresar.", 401)
            if ruta == "/salir":
                db.execute("DELETE FROM accesos WHERE token=?", (huella,))
                return {}
            if ruta == "/datos":
                return self.consultar(db, cuenta)
            exigir(cuenta["personal"], "Esta acción requiere una cuenta de personal.", 403)
            if ruta == "/clientes":
                return self.guardar_cliente(db, datos)
            if ruta == "/pedidos":
                return self.guardar_pedido(db, datos, cuenta["correo"])
            if ruta == "/avanzar":
                return self.avanzar(db, numero(datos, "id", 1), campo(datos, "estado"), cuenta["correo"])
            if ruta == "/eliminarCliente":
                eliminado = db.execute("DELETE FROM cuentas WHERE id=? AND personal=0", (numero(datos, "id", 1),))
                exigir(eliminado.rowcount == 1, "El cliente ya no existe.", 404)
                return {}
            if ruta == "/eliminarPedido":
                pedido = numero(datos, "id", 1)
                previo = db.execute("SELECT cliente FROM pedidos WHERE id=? AND eliminado=0", (pedido,)).fetchone()
                exigir(previo is not None, "El pedido ya no existe.", 404)
                fecha = instante()
                db.execute("UPDATE pedidos SET eliminado=1, recordatorio=NULL, actualizado=? WHERE id=?", (fecha, pedido))
                self.evento(db, pedido, fecha, "Pedido eliminado", cuenta["correo"])
                self.aviso(db, previo["cliente"], "Pedido eliminado", f"Pedido #{pedido}", fecha)
                return {}
            if ruta == "/promocion":
                titulo, detalle = campo(datos, "título"), campo(datos, "detalle")
                fecha = instante()
                db.execute("INSERT INTO avisos(cliente,titulo,detalle,fecha) SELECT id,?,?,? FROM clientes",
                           (titulo, detalle, fecha))
                return {}
            raise Rechazo("Ruta desconocida.", 404)


class Peticion(BaseHTTPRequestHandler):
    def setup(self):
        self.request.settimeout(15)
        self.request = self.server.tls.wrap_socket(self.request, server_side=True)
        super().setup()

    def do_POST(self):
        try:
            longitud = int(self.headers.get("Content-Length", "0"))
            exigir(0 < longitud <= 16_384, "Tamaño de solicitud inválido.", 413)
            datos = json.loads(self.rfile.read(longitud))
            exigir(isinstance(datos, dict), "Solicitud inválida.")
            encabezado = self.headers.get("Authorization", "")
            token = encabezado[7:] if encabezado.startswith("Bearer ") else ""
            respuesta = self.server.servicio.ejecutar(self.path, datos, token, self.client_address[0])
            estado = 200
        except Rechazo as error:
            estado, respuesta = error.estado, {"error": str(error)}
        except (ValueError, UnicodeError):
            estado, respuesta = 400, {"error": "Solicitud inválida."}
        except (OSError, sqlite3.Error):
            estado, respuesta = 503, {"error": "No se pudo completar la operación."}
        contenido = json.dumps(respuesta, ensure_ascii=False).encode()
        self.send_response(estado)
        self.send_header("Content-Type", "application/json; charset=utf-8")
        self.send_header("Cache-Control", "no-store")
        self.send_header("Content-Length", str(len(contenido)))
        self.end_headers()
        self.wfile.write(contenido)

    def log_message(self, formato, *args):
        pass


def mantener_recordatorios(servicio, detener):
    while not detener.is_set():
        try:
            servicio.revisar_recordatorios()
        except sqlite3.Error:
            logging.exception("No se pudieron procesar los recordatorios.")
        detener.wait(1)


def iniciar():
    parser = argparse.ArgumentParser()
    parser.add_argument("--certificado", required=True)
    parser.add_argument("--llave", required=True)
    parser.add_argument("--base", default="datos/eft.sqlite")
    parser.add_argument("--host", default="0.0.0.0")
    parser.add_argument("--puerto", type=int, default=8443)
    args = parser.parse_args()
    certificado = Path(args.certificado).read_text(encoding="ascii")
    huella = hashlib.sha256(ssl.PEM_cert_to_DER_cert(certificado)).hexdigest()
    activacion = os.environ.get("EFT_ACTIVACION") or secrets.token_urlsafe(18)
    Path(args.base).parent.mkdir(parents=True, exist_ok=True)
    tls = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
    tls.minimum_version = ssl.TLSVersion.TLSv1_2
    tls.load_cert_chain(args.certificado, args.llave)
    with ThreadingHTTPServer((args.host, args.puerto), Peticion) as servidor:
        servidor.servicio = Servicio(args.base, activacion)
        servidor.tls = tls
        print(f"Puerto HTTPS: {args.puerto}\nHuella SHA-256: {huella}", flush=True)
        with servidor.servicio.conexion() as db:
            if not servidor.servicio.inicializado(db):
                print(f"Código de activación del personal: {activacion}", flush=True)
        detener = Event()
        recordatorios = Thread(target=mantener_recordatorios, args=(servidor.servicio, detener), daemon=True)
        recordatorios.start()
        try:
            servidor.serve_forever()
        finally:
            detener.set()
            recordatorios.join()


if __name__ == "__main__":
    iniciar()
