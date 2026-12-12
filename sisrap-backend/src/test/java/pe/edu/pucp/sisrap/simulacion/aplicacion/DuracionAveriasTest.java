package pe.edu.pucp.sisrap.simulacion.aplicacion;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario;
import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.ParametrosAverias;
import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.Plantilla;
import pe.edu.pucp.sisrap.control.aplicacion.GestionarControlSimulacion;
import pe.edu.pucp.sisrap.flota.dominio.AveriaVehiculo;
import pe.edu.pucp.sisrap.flota.dominio.TipoAveria;
import pe.edu.pucp.sisrap.geografia.dominio.Nodo;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad;
import pe.edu.pucp.sisrap.simulacion.dominio.AveriaSnapshot;
import pe.edu.pucp.sisrap.simulacion.dominio.ConfiguracionSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.EscenarioSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.EstadoSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.VehiculoSnapshot;
import pe.edu.pucp.sisrap.simulacion.infraestructura.ColaPersistenciaRecorridos;
import pe.edu.pucp.sisrap.simulacion.infraestructura.SseSimulacion;

/** Una avería registrada en plena corrida debe durar lo que dicen los parámetros del escenario. */
class DuracionAveriasTest {

    private static final LocalDate DIA = LocalDate.of(2026, 10, 1);
    private static final String UT = "TA01";

    private RepositorioSimulacionEnMemoria repositorio;
    private MotorSimulacion motor;

    // ------------------------------------------------------------------
    // Los cuatro casos detectados
    // ------------------------------------------------------------------

    @Test
    void tipo1EnUnidadRecienDespachadaDuraDosHoras() {
        iniciarConPedidoLejano(ParametrosAverias.predeterminados(), hora(0, 0));
        avanzarHasta(hora(0, 30));
        AveriaVehiculo averia = registrar(TipoAveria.TIPO1_MENOR);

        assertEquals(hora(2, 30), averia.horaRetornoEstimada());
        assertDetenidaEntre(hora(0, 31), hora(2, 29));
        avanzarHasta(hora(2, 30));
        assertEquals("EN_RUTA", unidad().estado(), "debe retomar su ruta al cumplirse las dos horas");
    }

    @Test
    void tipo1EnUnidadYaEnRutaNoEsperaAlCambioDeTurno() {
        iniciarConPedidoLejano(ParametrosAverias.predeterminados(), hora(6, 30));
        avanzarHasta(hora(7, 20));
        registrar(TipoAveria.TIPO1_MENOR);

        assertDetenidaEntre(hora(7, 21), hora(9, 19));
        avanzarHasta(hora(9, 20));
        assertEquals("EN_RUTA", unidad().estado());
    }

    @Test
    void tipo2PasaAlTallerALasCuatroHorasYVuelveTrasUnTurnoCompleto() {
        iniciarConPedidoLejano(ParametrosAverias.predeterminados(), hora(6, 30));
        avanzarHasta(hora(7, 20));
        AveriaVehiculo averia = registrar(TipoAveria.TIPO2_INTERMEDIA);

        assertEquals(hora(23, 0), averia.horaRetornoEstimada());
        assertDetenidaEntre(hora(7, 21), hora(11, 19));
        avanzarHasta(hora(11, 20));
        assertEquals("EN_AVERIA", unidad().estado());
        assertEnCentral();
        avanzarHasta(hora(22, 59));
        assertEquals("EN_AVERIA", unidad().estado());
        avanzarHasta(hora(23, 0));
        // Es la única unidad: apenas queda libre vuelve a salir con la carga que esperaba en el central.
        assertEquals("EN_RUTA", unidad().estado());
    }

    @Test
    void averiaQueCruzaElCambioDeTurnoNoDetieneLaCorrida() {
        iniciarConPedidoLejano(ParametrosAverias.predeterminados(), hora(13, 50));
        avanzarHasta(hora(14, 20));
        registrar(TipoAveria.TIPO1_MENOR);

        // El cambio de turno de las 15:00 relee la flota mientras la unidad sigue averiada.
        assertDoesNotThrow(() -> avanzarHasta(hora(15, 30)));
        assertEquals(EstadoSimulacion.EJECUTANDO, motor.estadoActual().estado());
        assertDetenidaEntre(hora(15, 31), hora(16, 19));
        avanzarHasta(hora(16, 20));
        assertEquals("EN_RUTA", unidad().estado());
    }

    // ------------------------------------------------------------------
    // Casos que dependen de la misma corrección
    // ------------------------------------------------------------------

    @Test
    void unidadSinRutaSeMuestraAveriadaDesdeElRegistro() {
        iniciar(ParametrosAverias.predeterminados(), hora(8, 0));
        avanzarHasta(hora(8, 10));
        assertEquals("DISPONIBLE", unidad().estado());
        registrar(TipoAveria.TIPO1_MENOR);

        assertEquals("EN_AVERIA", unidad().estado(), "el mapa debe mostrarla de inmediato");
        assertDetenidaEntre(hora(8, 11), hora(10, 9));
        avanzarHasta(hora(10, 10));
        assertEquals("DISPONIBLE", unidad().estado());
    }

    @Test
    void laEsperaAntesDelTrasladoEsPropiaDeCadaTipo() {
        ParametrosAverias parametros = new ParametrosAverias(2, 8, 2, "15:00", 4, 0.5, 1.5, 3.0);

        iniciarConPedidoLejano(parametros, hora(6, 30));
        avanzarHasta(hora(7, 20));
        registrar(TipoAveria.TIPO2_INTERMEDIA);
        assertDetenidaEntre(hora(7, 21), hora(8, 49));
        avanzarHasta(hora(8, 50));
        assertEnCentral();

        iniciarConPedidoLejano(parametros, hora(6, 30));
        avanzarHasta(hora(7, 20));
        registrar(TipoAveria.TIPO3_MAYOR);
        assertDetenidaEntre(hora(7, 21), hora(10, 19));
        avanzarHasta(hora(10, 20));
        assertEnCentral();
    }

    @Test
    void siAlRepararseLeTocaMantenimientoDevuelveLaCargaAlCentral() {
        iniciarConPedidoLejano(ParametrosAverias.predeterminados(), hora(6, 30));
        avanzarHasta(hora(7, 20));
        registrar(TipoAveria.TIPO1_MENOR);
        repositorio.agregarMantenimiento(UT, hora(9, 0), DIA.plusDays(1).atStartOfDay());

        avanzarHasta(hora(9, 19));
        assertEquals("EN_AVERIA", unidad().estado());
        avanzarHasta(hora(10, 50));
        assertEquals("EN_MANTENIMIENTO", unidad().estado());
        assertEnCentral();
        assertTrue(repositorio.reencolados.contains(1L), "el pedido debe quedar disponible para otra unidad");
        assertTrue(repositorio.entregados.isEmpty());
    }

    // ------------------------------------------------------------------
    // Lo que se informa a la pantalla
    // ------------------------------------------------------------------

    @Test
    void informaLaAveriaConSusMomentosYElPasoAlTaller() {
        iniciarConPedidoLejano(ParametrosAverias.predeterminados(), hora(6, 30));
        avanzarHasta(hora(7, 20));
        assertNull(unidad().averia());
        registrar(TipoAveria.TIPO2_INTERMEDIA);
        VehiculoSnapshot averiada = unidad();

        assertEquals(new AveriaSnapshot(TipoAveria.TIPO2_INTERMEDIA, hora(7, 20), hora(11, 20), hora(23, 0),
                false, averiada.x(), averiada.y()), averiada.averia());

        avanzarHasta(hora(11, 20));
        AveriaSnapshot enTaller = unidad().averia();
        assertTrue(enTaller.enTaller());
        assertEnCentral();
        assertEquals(averiada.x() + "," + averiada.y(), enTaller.x() + "," + enTaller.y(),
                "conserva el lugar donde ocurrió");

        avanzarHasta(hora(23, 0));
        assertNull(unidad().averia());
    }

    @Test
    void laAveriaTipo1NoPasaPorElTaller() {
        iniciarConPedidoLejano(ParametrosAverias.predeterminados(), hora(6, 30));
        avanzarHasta(hora(7, 20));
        registrar(TipoAveria.TIPO1_MENOR);
        avanzarHasta(hora(9, 19));

        AveriaSnapshot averia = unidad().averia();
        assertEquals(hora(9, 20), averia.finInmovilizacion());
        assertEquals(hora(9, 20), averia.horaRetornoEstimada());
        assertFalse(averia.enTaller());
    }

    // ------------------------------------------------------------------

    private static LocalDateTime hora(int hora, int minuto) {
        return DIA.atTime(hora, minuto);
    }

    private void iniciarConPedidoLejano(ParametrosAverias parametros, LocalDateTime inicio) {
        iniciar(parametros, inicio, new Pedido(1L, "c1", 10, TipoPrioridad.REGULAR_36H,
                new Nodo(65, 48), inicio, 36));
        assertEquals("EN_RUTA", unidad().estado());
    }

    private void iniciar(ParametrosAverias parametros, LocalDateTime inicio, Pedido... pedidos) {
        repositorio = new RepositorioSimulacionEnMemoria(parametros);
        repositorio.agregarVehiculo(UT);
        repositorio.pendientes.addAll(List.of(pedidos));
        JdbcConfiguracionEscenario escenarios = mock(JdbcConfiguracionEscenario.class);
        when(escenarios.consultar(any())).thenReturn(new Plantilla(EscenarioSimulacion.OPERACION_DIARIA,
                70, 50, List.of(), List.of(), null, parametros, null));
        motor = new MotorSimulacion(repositorio, mock(GestionarControlSimulacion.class), mock(SseSimulacion.class),
                mock(ColaPersistenciaRecorridos.class), escenarios, "BASE", 250);
        motor.iniciar(new ConfiguracionSimulacion(EscenarioSimulacion.OPERACION_DIARIA,
                inicio.toLocalDate(), LocalTime.from(inicio), 7L));
    }

    private AveriaVehiculo registrar(TipoAveria tipo) {
        return motor.registrarAveriaVehiculo(UT, ocurrencia -> repositorio.guardarAveria(UT, tipo, ocurrencia,
                motor.calcularRetornoAveria(tipo, ocurrencia)));
    }

    /** Procesa la corrida hasta ese instante exacto, sin depender del reloj real. */
    private void avanzarHasta(LocalDateTime instante) {
        while (motor.estadoActual().relojSimulado().isBefore(instante)) {
            long ahora = System.nanoTime();
            long falta = Duration.between(motor.estadoActual().relojSimulado(), instante).toNanos();
            // El ciclo siempre suma un nanosegundo a la deuda: se descuenta para no pasarse.
            ReflectionTestUtils.setField(motor, "deudaVirtualNanos", falta - 1);
            ReflectionTestUtils.setField(motor, "nanoUltimoTick", ahora + 60_000_000_000L);
            ReflectionTestUtils.setField(motor, "nanoUltimaPublicacion", ahora - 60_000_000_000L);
            ReflectionTestUtils.invokeMethod(motor, "tick");
        }
    }

    private VehiculoSnapshot unidad() {
        return motor.estadoActual().vehiculos().stream()
                .filter(v -> v.idVehiculo().equals(UT)).findFirst().orElseThrow();
    }

    private void assertDetenidaEntre(LocalDateTime desde, LocalDateTime hasta) {
        avanzarHasta(desde);
        VehiculoSnapshot inicial = unidad();
        for (LocalDateTime t = desde; !t.isAfter(hasta); t = t.plusMinutes(1)) {
            avanzarHasta(t);
            VehiculoSnapshot v = unidad();
            assertEquals("EN_AVERIA", v.estado(), "a las " + t.toLocalTime());
            assertEquals(inicial.x() + "," + inicial.y(), v.x() + "," + v.y(), "se movió a las " + t.toLocalTime());
        }
        if (inicial.cargaActualPaquetes() > 0) {
            assertFalse(inicial.x() == RepositorioSimulacionEnMemoria.CENTRAL.getX()
                    && inicial.y() == RepositorioSimulacionEnMemoria.CENTRAL.getY(), "debía estar en camino");
            assertNotEquals(0, unidad().cargaActualPaquetes());
        }
    }

    private void assertEnCentral() {
        assertEquals(RepositorioSimulacionEnMemoria.CENTRAL.getX(), unidad().x());
        assertEquals(RepositorioSimulacionEnMemoria.CENTRAL.getY(), unidad().y());
    }
}
