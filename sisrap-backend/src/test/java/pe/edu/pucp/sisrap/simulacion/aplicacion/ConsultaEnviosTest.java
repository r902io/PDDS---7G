package pe.edu.pucp.sisrap.simulacion.aplicacion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;
import java.util.stream.LongStream;

import org.junit.jupiter.api.Test;

import pe.edu.pucp.sisrap.pedido.dominio.EstadoPedido;
import pe.edu.pucp.sisrap.simulacion.dominio.EnvioSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.EnvioSimulacion.Asignacion;
import pe.edu.pucp.sisrap.simulacion.dominio.EnvioSimulacion.EstadoAsignacion;
import pe.edu.pucp.sisrap.simulacion.dominio.PaginaEnvios;
import pe.edu.pucp.sisrap.simulacion.dominio.ProductoEnvio;
import pe.edu.pucp.sisrap.simulacion.dominio.PuntoSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.VentanaEnvios;
import pe.edu.pucp.sisrap.simulacion.dominio.VistaEnvios;
import pe.edu.pucp.sisrap.simulacion.dominio.VistaListado;

class ConsultaEnviosTest {

    private static final LocalDateTime RELOJ = LocalDateTime.of(2026, 10, 1, 12, 0);

    private static Asignacion linea(String unidad, EstadoAsignacion estado, int cantidad,
                                    LocalDateTime llegada, LocalDateTime entrega) {
        return new Asignacion(unidad, estado, cantidad, List.of(), List.of(), List.of(), List.of(),
                null, llegada, entrega != null, entrega);
    }

    private static EnvioSimulacion envio(long id, int cantidad, LocalDateTime limite, Asignacion... lineas) {
        int entregada = 0;
        for (Asignacion a : lineas) if (a.estado() == EstadoAsignacion.ENTREGADA) entregada += a.cantidad();
        return new EnvioSimulacion(id, "c" + id, new PuntoSimulacion(1, 1), 8, RELOJ.minusHours(8), limite,
                EstadoPedido.EN_RUTA, cantidad, entregada, entregada > 0 && entregada < cantidad, List.of(lineas));
    }

    private static PaginaEnvios consultar(VentanaEnvios ventana, int horas, EnvioSimulacion... envios) {
        return ConsultaEnvios.consultar(new VistaEnvios(1L, RELOJ, List.of(envios)), VistaListado.PEDIDOS,
                ventana, horas, null, 0, 100);
    }

    private static List<Long> ids(PaginaEnvios pagina) {
        return pagina.envios().stream().map(EnvioSimulacion::idPedido).toList();
    }

    @Test
    void sinVentanaMuestraTodosLosPedidosYSusProductosCompletos() {
        PaginaEnvios pagina = consultar(VentanaEnvios.TODOS, 4,
                envio(2, 5, RELOJ, linea(null, EstadoAsignacion.SIN_ASIGNAR, 5, null, null)),
                envio(1, 3, RELOJ, linea("TA01", EstadoAsignacion.ENTREGADA, 2, RELOJ, RELOJ)));

        assertEquals(2, pagina.totalPedidos());
        assertEquals(8, pagina.totalProductos());
    }

    @Test
    void entregadosIncluyeLosLimitesDeLaVentana() {
        PaginaEnvios pagina = consultar(VentanaEnvios.ENTREGADOS, 4,
                envio(1, 1, RELOJ, linea("TA01", EstadoAsignacion.ENTREGADA, 1, null, RELOJ.minusHours(4))),
                envio(2, 1, RELOJ, linea("TA02", EstadoAsignacion.ENTREGADA, 1, null, RELOJ)),
                envio(3, 1, RELOJ, linea("TA03", EstadoAsignacion.ENTREGADA, 1, null, RELOJ.minusHours(4).minusSeconds(1))));

        assertEquals(List.of(2L, 1L), ids(pagina));
    }

    @Test
    void entregadosCuentaSoloLosProductosEntregadosEnLaVentana() {
        EnvioSimulacion parcial = envio(1, 30, RELOJ,
                linea("TA01", EstadoAsignacion.ENTREGADA, 24, null, RELOJ.minusHours(1)),
                linea("TM01", EstadoAsignacion.EN_RUTA, 6, RELOJ.plusHours(1), null));

        PaginaEnvios pagina = consultar(VentanaEnvios.ENTREGADOS, 4, parcial);

        assertEquals(1, pagina.totalPedidos());
        assertEquals(24, pagina.totalProductos());
        assertTrue(pagina.envios().get(0).entregaParcial());
        assertEquals(1, pagina.envios().get(0).asignaciones().size());
    }

    @Test
    void unaFraccionEntregadaFueraDeLaVentanaNoSumaYNoEsParcialSiYaTermino() {
        EnvioSimulacion completo = envio(1, 10, RELOJ,
                linea("TA01", EstadoAsignacion.ENTREGADA, 6, null, RELOJ.minusHours(9)),
                linea("TB01", EstadoAsignacion.ENTREGADA, 4, null, RELOJ.minusHours(1)));

        PaginaEnvios pagina = consultar(VentanaEnvios.ENTREGADOS, 4, completo);

        assertEquals(4, pagina.totalProductos());
        assertFalse(pagina.envios().get(0).entregaParcial());
    }

    @Test
    void porEntregarUsaLaLlegadaEstimadaYSinUnidadElPlazo() {
        PaginaEnvios pagina = consultar(VentanaEnvios.POR_ENTREGAR, 4,
                envio(1, 2, RELOJ.plusHours(30), linea("TA01", EstadoAsignacion.EN_RUTA, 2, RELOJ.plusHours(3), null)),
                envio(2, 2, RELOJ.plusHours(1), linea("TA02", EstadoAsignacion.EN_RUTA, 2, RELOJ.plusHours(5), null)),
                envio(3, 3, RELOJ.plusHours(2), linea(null, EstadoAsignacion.SIN_ASIGNAR, 3, null, null)),
                envio(4, 3, RELOJ.plusHours(9), linea(null, EstadoAsignacion.SIN_ASIGNAR, 3, null, null)));

        assertEquals(List.of(3L, 1L), ids(pagina));
        assertEquals(2, pagina.totalPedidos());
        assertEquals(5, pagina.totalProductos());
    }

    @Test
    void porEntregarExcluyeLoEntregadoLoCanceladoYLoSinHoraEstimada() {
        PaginaEnvios pagina = consultar(VentanaEnvios.POR_ENTREGAR, 4,
                envio(1, 1, RELOJ, linea("TA01", EstadoAsignacion.ENTREGADA, 1, RELOJ.plusHours(1), RELOJ.plusHours(1))),
                envio(2, 1, RELOJ, linea("TA02", EstadoAsignacion.REASIGNADA, 1, RELOJ.plusHours(1), null)),
                envio(3, 1, RELOJ, linea("TA03", EstadoAsignacion.EN_RUTA, 1, null, null)));

        assertEquals(0, pagina.totalPedidos());
    }

    @Test
    void cuentaLasFraccionesDeUnPedidoQueLleganDentroDeLaVentana() {
        PaginaEnvios pagina = consultar(VentanaEnvios.POR_ENTREGAR, 4,
                envio(1, 10, RELOJ.plusHours(20),
                        linea("TA01", EstadoAsignacion.PROGRAMADA, 6, RELOJ.plusHours(2), null),
                        linea("TB01", EstadoAsignacion.EN_RUTA, 4, RELOJ.plusHours(6), null)));

        assertEquals(6, pagina.totalProductos());
        assertEquals(1, pagina.envios().get(0).asignaciones().size());
    }

    @Test
    void laBusquedaEsIndependienteDeLaVentanaYAfectaLosTotales() {
        VistaEnvios vista = new VistaEnvios(1L, RELOJ, List.of(
                envio(10, 2, RELOJ, linea("TA01", EstadoAsignacion.EN_RUTA, 2, RELOJ.plusHours(1), null)),
                envio(25, 3, RELOJ, linea("TM07", EstadoAsignacion.EN_RUTA, 3, RELOJ.plusHours(1), null))));

        assertEquals(List.of(25L), ids(ConsultaEnvios.consultar(vista, VistaListado.PEDIDOS, VentanaEnvios.POR_ENTREGAR, 4, " tm07 ", 0, 100)));
        assertEquals(List.of(10L), ids(ConsultaEnvios.consultar(vista, VistaListado.PEDIDOS, VentanaEnvios.TODOS, 4, "c10", 0, 100)));
        assertEquals(3, ConsultaEnvios.consultar(vista, VistaListado.PEDIDOS, VentanaEnvios.TODOS, 4, "25", 0, 100).totalProductos());
    }

    @Test
    void paginaSinPerderElTotal() {
        List<EnvioSimulacion> envios = new ArrayList<>();
        for (long id = 1; id <= 870; id++) {
            envios.add(envio(id, 1, RELOJ, linea(null, EstadoAsignacion.SIN_ASIGNAR, 1, null, null)));
        }
        VistaEnvios vista = new VistaEnvios(1L, RELOJ, envios);

        PaginaEnvios ultima = ConsultaEnvios.consultar(vista, VistaListado.PEDIDOS, VentanaEnvios.TODOS, 4, null, 8, 100);
        assertEquals(870, ultima.totalPedidos());
        assertEquals(70, ultima.envios().size());
        assertTrue(ConsultaEnvios.consultar(vista, VistaListado.PEDIDOS, VentanaEnvios.TODOS, 4, null, 9, 100).envios().isEmpty());
        assertEquals(870, ConsultaEnvios.consultar(vista, VistaListado.PEDIDOS, VentanaEnvios.TODOS, 4, null, 0, 2000).envios().size());
    }

    @Test
    void unPedidoSeConsultaCompletoSinImportarLaVentana() {
        VistaEnvios vista = new VistaEnvios(1L, RELOJ, List.of(
                envio(12, 1, RELOJ, linea("TA01", EstadoAsignacion.EN_RUTA, 1, RELOJ, null)),
                envio(123, 30, RELOJ,
                        linea("TA02", EstadoAsignacion.ENTREGADA, 24, null, RELOJ.minusHours(9)),
                        linea("TM01", EstadoAsignacion.EN_RUTA, 6, RELOJ.plusHours(1), null))));

        PaginaEnvios pagina = ConsultaEnvios.consultarPedido(vista, 123);

        assertEquals(List.of(123L), ids(pagina));
        assertEquals(2, pagina.envios().get(0).asignaciones().size());
        assertEquals(30, pagina.totalProductos());
        assertEquals(0, ConsultaEnvios.consultarPedido(vista, 999).totalPedidos());
    }

    @Test
    void sinCorridaLasVentanasQuedanVacias() {
        VistaEnvios vacia = new VistaEnvios(null, null, List.of());
        assertEquals(0, ConsultaEnvios.consultar(vacia, VistaListado.PEDIDOS, VentanaEnvios.ENTREGADOS, 4, null, 0, 10).totalPedidos());
        assertEquals(0, ConsultaEnvios.consultar(vacia, VistaListado.PEDIDOS, VentanaEnvios.TODOS, 4, null, 0, 10).totalPedidos());
    }

    @Test
    void rechazaParametrosInvalidos() {
        VistaEnvios vista = new VistaEnvios(1L, RELOJ, List.of());
        assertThrows(IllegalArgumentException.class,
                () -> ConsultaEnvios.consultar(vista, VistaListado.PEDIDOS, VentanaEnvios.ENTREGADOS, 0, null, 0, 10));
        assertThrows(IllegalArgumentException.class,
                () -> ConsultaEnvios.consultar(vista, VistaListado.PEDIDOS, VentanaEnvios.ENTREGADOS, 4, null, -1, 10));
        assertThrows(IllegalArgumentException.class,
                () -> ConsultaEnvios.consultar(vista, VistaListado.PEDIDOS, VentanaEnvios.ENTREGADOS, 4, null, 0, 2001));
    }

    // ------------------------------------------------------------------
    // Vista por productos
    // ------------------------------------------------------------------

    /** Línea con los productos idPedido-desde a idPedido-hasta. */
    private static Asignacion paquetes(long idPedido, int desde, int hasta, String unidad, EstadoAsignacion estado,
                                       LocalDateTime llegada, LocalDateTime entrega) {
        List<String> productos = IntStream.rangeClosed(desde, hasta).mapToObj(n -> idPedido + "-" + n).toList();
        return new Asignacion(unidad, estado, productos.size(), productos, List.of(), List.of(), List.of(),
                null, llegada, entrega != null, entrega);
    }

    private static PaginaEnvios productos(VentanaEnvios ventana, String buscar, int pagina, int tamanio,
                                          EnvioSimulacion... envios) {
        return ConsultaEnvios.consultar(new VistaEnvios(1L, RELOJ, List.of(envios)), VistaListado.PRODUCTOS,
                ventana, 4, buscar, pagina, tamanio);
    }

    private static List<String> idsProductos(PaginaEnvios pagina) {
        return pagina.productos().stream().map(ProductoEnvio::idProducto).toList();
    }

    @Test
    void cadaProductoTraeSuPedidoSuUnidadSuDestinoYSuHora() {
        PaginaEnvios pagina = productos(VentanaEnvios.TODOS, null, 0, 100, envio(7, 3, RELOJ.plusHours(9),
                paquetes(7, 1, 2, "TA01", EstadoAsignacion.ENTREGADA, RELOJ.minusHours(2), RELOJ.minusHours(1)),
                paquetes(7, 3, 3, "TM02", EstadoAsignacion.EN_RUTA, RELOJ.plusHours(1), null)));

        assertTrue(pagina.envios().isEmpty());
        assertEquals(List.of("7-1", "7-2", "7-3"), idsProductos(pagina));
        ProductoEnvio entregado = pagina.productos().get(0), enCamino = pagina.productos().get(2);
        assertEquals(7L, entregado.idPedido());
        assertEquals("TA01", entregado.idVehiculo());
        assertEquals(new PuntoSimulacion(1, 1), entregado.destino());
        assertEquals(RELOJ.minusHours(1), entregado.horaEntrega());
        assertEquals("TM02", enCamino.idVehiculo());
        assertEquals(RELOJ.plusHours(1), enCamino.horaLlegada());
        assertNull(enCamino.horaEntrega());
        assertFalse(enCamino.llegadaReal());
    }

    @Test
    void losProductosRespetanLaVentanaYSeOrdenanPorHora() {
        EnvioSimulacion repartido = envio(1, 4, RELOJ.plusHours(30),
                paquetes(1, 1, 1, "TA01", EstadoAsignacion.ENTREGADA, null, RELOJ.minusHours(3)),
                paquetes(1, 2, 2, "TM01", EstadoAsignacion.EN_RUTA, RELOJ.plusHours(3), null),
                paquetes(1, 3, 4, "TB01", EstadoAsignacion.EN_RUTA, RELOJ.plusHours(9), null));
        EnvioSimulacion otro = envio(2, 2, RELOJ.plusHours(2),
                paquetes(2, 1, 1, "TA02", EstadoAsignacion.ENTREGADA, null, RELOJ.minusHours(1)),
                paquetes(2, 2, 2, null, EstadoAsignacion.SIN_ASIGNAR, null, null));

        PaginaEnvios entregados = productos(VentanaEnvios.ENTREGADOS, null, 0, 100, repartido, otro);
        assertEquals(List.of("2-1", "1-1"), idsProductos(entregados));
        assertEquals(2, entregados.totalPedidos());
        assertEquals(2, entregados.totalProductos());

        PaginaEnvios porEntregar = productos(VentanaEnvios.POR_ENTREGAR, null, 0, 100, repartido, otro);
        assertEquals(List.of("2-2", "1-2"), idsProductos(porEntregar));
        assertNull(porEntregar.productos().get(0).idVehiculo());
    }

    @Test
    void unProductoReasignadoOTrasvasadoFiguraUnaSolaVez() {
        PaginaEnvios pagina = productos(VentanaEnvios.TODOS, null, 0, 100, envio(5, 2, RELOJ.plusHours(9),
                paquetes(5, 1, 2, "TA01", EstadoAsignacion.REASIGNADA, null, null),
                paquetes(5, 1, 2, "TA02", EstadoAsignacion.TRASVASADA, null, null),
                paquetes(5, 1, 2, "TA03", EstadoAsignacion.EN_RUTA, RELOJ.plusHours(1), null)));

        assertEquals(List.of("5-1", "5-2"), idsProductos(pagina));
        assertTrue(pagina.productos().stream().allMatch(p -> "TA03".equals(p.idVehiculo())));
        assertEquals(2, pagina.totalProductos());
    }

    @Test
    void laBusquedaDeProductosSeparaPorUnidadYPorCodigo() {
        EnvioSimulacion envio = envio(30, 4, RELOJ.plusHours(9),
                paquetes(30, 1, 3, "TA01", EstadoAsignacion.EN_RUTA, RELOJ.plusHours(1), null),
                paquetes(30, 4, 4, "TM09", EstadoAsignacion.EN_RUTA, RELOJ.plusHours(1), null));

        assertEquals(List.of("30-4"), idsProductos(productos(VentanaEnvios.TODOS, "tm09", 0, 100, envio)));
        assertEquals(List.of("30-2"), idsProductos(productos(VentanaEnvios.TODOS, "30-2", 0, 100, envio)));
        assertEquals(4, productos(VentanaEnvios.TODOS, "c30", 0, 100, envio).totalProductos());
    }

    @Test
    void losProductosSePaginanSinPerderElTotal() {
        EnvioSimulacion[] envios = LongStream.rangeClosed(1, 30).mapToObj(id -> envio(id, 10, RELOJ.plusHours(9),
                paquetes(id, 1, 10, "TA01", EstadoAsignacion.EN_RUTA, RELOJ.plusHours(1), null)))
                .toArray(EnvioSimulacion[]::new);

        PaginaEnvios ultima = productos(VentanaEnvios.TODOS, null, 5, 55, envios);
        assertEquals(300, ultima.totalProductos());
        assertEquals(30, ultima.totalPedidos());
        assertEquals(25, ultima.productos().size());
        assertEquals("30-10", idsProductos(ultima).get(24));
        assertTrue(productos(VentanaEnvios.TODOS, null, 6, 55, envios).productos().isEmpty());
    }
}
