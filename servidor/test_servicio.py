import tempfile
import unittest
from threading import Event, Thread
from pathlib import Path
from unittest.mock import patch

from servidor import Rechazo, Servicio, instante, mantener_recordatorios


class FlujoEftTest(unittest.TestCase):
    def test_pedidos_avisos_y_recuperacion(self):
        with tempfile.TemporaryDirectory() as carpeta:
            servicio = Servicio(Path(carpeta) / "prueba.sqlite", "activacion-de-prueba")

            def enviar(ruta, datos=None, token="", origen="personal"):
                return servicio.ejecutar(ruta, datos or {}, token, origen)

            cuenta = {"correo": "personal@example.com", "contraseña": "PruebaLocal2026"}
            self.assertFalse(enviar("/estado")["inicializado"])
            codigo = enviar("/configurar", cuenta | {"activación": "activacion-de-prueba"})["codigo"]
            personal = enviar("/entrar", cuenta)
            self.assertTrue(personal["personal"])
            admin = personal["token"]
            cliente = {
                "id": 0, "nombre": "Camila", "correo": "camila@example.com", "contraseña": "ClaveCamila2026",
                "teléfono": "+56 9 1234 5678", "dirección": "Avenida Central 100", "preferencias": ""
            }
            enviar("/clientes", cliente, admin)
            enviar("/clientes", cliente | {"correo": "alex@example.com", "nombre": "Alex"}, admin)
            clientes = enviar("/datos", token=admin)["clientes"]
            id_cliente = next(ficha["id"] for ficha in clientes if ficha["correo"] == cliente["correo"])
            enviar("/clientes", cliente | {"id": id_cliente, "preferencias": "Sin aceitunas"}, admin)
            pedido = {
                "id": 0, "cliente": id_cliente, "pizza": "Americana", "ingredientes": "Queso y tomate",
                "tamaño": "MEDIANA", "entrega": "Conserjería", "repartidor": "", "minutosEntrega": 7
            }
            enviar("/pedidos", pedido, admin)
            id_pedido = enviar("/datos", token=admin)["pedidos"][0]["id"]
            estado = {"id": id_pedido, "estado": "PREPARACION"}
            with self.assertRaises(Rechazo):
                enviar("/avanzar", estado, admin)

            enviar("/pedidos", pedido | {"id": id_pedido, "repartidor": "Natalia"}, admin)
            cliente_sesion = enviar("/entrar", cliente, origen="cliente")["token"]
            otro = enviar("/entrar", cliente | {"correo": "alex@example.com"}, origen="otro")["token"]
            enviar("/avanzar", estado, admin)
            with self.assertRaises(Rechazo) as conflicto:
                enviar("/avanzar", estado, admin)
            self.assertEqual(409, conflicto.exception.estado)
            enviar("/promocion", {"título": "Promoción", "detalle": "Pizza familiar"}, admin)
            vista = enviar("/datos", token=cliente_sesion)
            self.assertEqual("CAMINO", vista["pedidos"][0]["estado"])
            self.assertEqual("Sin aceitunas", vista["clientes"][0]["preferencias"])
            self.assertIn("En camino", {evento["detalle"] for evento in vista["historial"]})
            self.assertEqual({"En camino", "Pedido recibido", "Promoción"},
                             {aviso["titulo"] for aviso in vista["avisos"]})
            futuro = instante() + 120_000
            with patch("servidor.instante", return_value=futuro):
                detener = Event()
                procesado = Event()

                def revisar():
                    Servicio.revisar_recordatorios(servicio)
                    procesado.set()

                with patch.object(servicio, "revisar_recordatorios", side_effect=revisar):
                    trabajador = Thread(target=mantener_recordatorios, args=(servicio, detener))
                    trabajador.start()
                    try:
                        self.assertTrue(procesado.wait(5))
                    finally:
                        detener.set()
                        trabajador.join()
                servicio.revisar_recordatorios()
                with servicio.conexion() as db:
                    self.assertEqual(1, db.execute("SELECT COUNT(*) FROM avisos WHERE titulo='Entrega próxima'").fetchone()[0])
                avisos = enviar("/datos", token=cliente_sesion)["avisos"]
                self.assertEqual(1, sum(aviso["titulo"] == "Entrega próxima" for aviso in avisos))
                self.assertEqual(avisos, enviar("/datos", token=cliente_sesion)["avisos"])
            self.assertEqual(["Promoción"], [aviso["titulo"] for aviso in enviar("/datos", token=otro)["avisos"]])
            self.assertEqual([], enviar("/datos", token=otro)["pedidos"])
            with self.assertRaises(Rechazo) as permiso:
                enviar("/eliminarPedido", {"id": id_pedido}, cliente_sesion)
            self.assertEqual(403, permiso.exception.estado)

            nueva = cuenta | {"contraseña": "OtraClave2026", "codigo": codigo}
            recuperado = enviar("/recuperar", nueva)
            self.assertNotEqual(codigo, recuperado["codigo"])
            with self.assertRaises(Rechazo) as vencida:
                enviar("/datos", token=admin)
            self.assertEqual(401, vencida.exception.estado)
            with self.assertRaises(Rechazo):
                enviar("/entrar", cuenta, origen="clave-anterior")
            admin = enviar("/entrar", nueva)["token"]
            enviar("/avanzar", estado | {"estado": "CAMINO"}, admin)
            self.assertEqual("ENTREGADO", enviar("/datos", token=cliente_sesion)["pedidos"][0]["estado"])
            enviar("/eliminarPedido", {"id": id_pedido}, admin)
            self.assertEqual([], enviar("/datos", token=cliente_sesion)["historial"])
            archivo = enviar("/datos", token=admin)
            self.assertTrue(archivo["pedidos"][0]["eliminado"])
            self.assertEqual("Pedido eliminado", archivo["historial"][0]["detalle"])
            self.assertEqual(cuenta["correo"], archivo["historial"][0]["actor"])
            self.assertTrue(any(evento["detalle"] == "Repartidor: Sin dato → Natalia" for evento in archivo["historial"]))
            with self.assertRaises(Rechazo):
                enviar("/pedidos", pedido | {"id": id_pedido, "repartidor": "Natalia"}, admin)
            enviar("/eliminarCliente", {"id": id_cliente}, admin)
            with self.assertRaises(Rechazo):
                enviar("/datos", token=cliente_sesion)


if __name__ == "__main__":
    unittest.main()
