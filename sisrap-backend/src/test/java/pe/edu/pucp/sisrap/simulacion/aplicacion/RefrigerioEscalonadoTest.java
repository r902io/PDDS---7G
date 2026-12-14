package pe.edu.pucp.sisrap.simulacion.aplicacion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.ParametrosAverias;
import pe.edu.pucp.sisrap.geografia.dominio.Nodo;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad;
import pe.edu.pucp.sisrap.simulacion.dominio.VehiculoSnapshot;

/** En plena corrida se detiene solo la unidad que está en su franja; las demás siguen su ruta. */
class RefrigerioEscalonadoTest {

    private static final LocalDate DIA = LocalDate.of(2026, 10, 1);
    private static final List<String> FLOTA = List.of("TA01", "TA02", "TA03", "TA04", "TA05", "TA06");

    private MotorSimulacion motor;

    @BeforeEach
    void seisUnidadesConUnPedidoLejanoCadaUna() {
        RepositorioSimulacionEnMemoria repositorio =
                new RepositorioSimulacionEnMemoria(ParametrosAverias.predeterminados());
        FLOTA.forEach(repositorio::agregarVehiculo);
        for (int i = 0; i < FLOTA.size(); i++) {
            repositorio.pendientes.add(new Pedido(i + 1L, "c" + i, 24, TipoPrioridad.REGULAR_36H,
                    new Nodo(70, 45 + (i % 5)), hora(7, 0), 36));
        }
        motor = MotorDePrueba.iniciar(repositorio, ParametrosAverias.predeterminados(), hora(7, 0));
    }

    @Test
    void soloSeDetieneLaUnidadQueEstaEnSuFranja() {
        MotorDePrueba.avanzarHasta(motor, hora(8, 1));
        Map<String, VehiculoSnapshot> inicio = unidades();
        assertEquals(FLOTA.size(), inicio.values().stream().filter(v -> "EN_RUTA".equals(v.estado())).count());
        MotorDePrueba.avanzarHasta(motor, hora(8, 40));
        Map<String, VehiculoSnapshot> fin = unidades();

        for (String id : FLOTA) {
            boolean quieta = inicio.get(id).xVisual() == fin.get(id).xVisual()
                    && inicio.get(id).yVisual() == fin.get(id).yVisual();
            assertEquals("TA01".equals(id), quieta, id + " entre las 08:01 y las 08:40");
            assertEquals("TA01".equals(id), fin.get(id).enRefrigerio(), id);
        }
        assertEquals(1, motor.estadoActual().unidadesEnRefrigerio());
    }

    @Test
    void informaLaFranjaDeCadaUnidadYLaVentanaDelTurno() {
        MotorDePrueba.avanzarHasta(motor, hora(7, 30));
        assertEquals(hora(10, 0), unidades().get("TA03").refrigerioInicio());
        assertEquals(hora(11, 0), unidades().get("TA03").refrigerioFin());
        assertEquals(0, motor.estadoActual().unidadesEnRefrigerio());
        assertEquals(hora(8, 0), motor.estadoActual().jornada().refrigerioInicio());
        assertEquals(hora(14, 0), motor.estadoActual().jornada().refrigerioFin());
    }

    @Test
    void nuncaDescansaTodaLaFlotaALaVez() {
        for (LocalDateTime t = hora(7, 30); t.isBefore(hora(15, 0)); t = t.plusMinutes(30)) {
            MotorDePrueba.avanzarHasta(motor, t);
            assertTrue(motor.estadoActual().unidadesEnRefrigerio() <= 1, "a las " + t.toLocalTime());
        }
    }

    private static LocalDateTime hora(int hora, int minuto) {
        return DIA.atTime(hora, minuto);
    }

    private Map<String, VehiculoSnapshot> unidades() {
        return motor.estadoActual().vehiculos().stream()
                .collect(Collectors.toMap(VehiculoSnapshot::idVehiculo, Function.identity()));
    }
}
