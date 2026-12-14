package pe.edu.pucp.sisrap.simulacion.aplicacion;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.LocalDate;
import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.ParametrosAverias;
import pe.edu.pucp.sisrap.geografia.dominio.Nodo;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad;

/** Un pedido que nadie puede atender a tiempo se reintenta cada cierto tiempo, no en cada esquina. */
class ReintentosPlanificacionTest {

    private static final LocalDateTime INICIO = LocalDate.of(2026, 10, 1).atTime(9, 0);

    @Test
    void unPedidoImposibleNoRepiteLaPlanificacionEnCadaEsquina() {
        RepositorioSimulacionEnMemoria repositorio =
                new RepositorioSimulacionEnMemoria(ParametrosAverias.predeterminados());
        // Ninguna de las dos descansa antes de las 10:00.
        repositorio.agregarVehiculo("TA03");
        repositorio.agregarVehiculo("TA04");
        repositorio.pendientes.add(new Pedido(1L, "c1", 24, TipoPrioridad.REGULAR_36H, new Nodo(70, 50), INICIO, 36));
        MotorSimulacion motor = MotorDePrueba.iniciar(repositorio, ParametrosAverias.predeterminados(), INICIO);
        MotorDePrueba.avanzarHasta(motor, INICIO.plusMinutes(10));
        assertEquals(1, motor.estadoActual().vehiculos().stream().filter(v -> "EN_RUTA".equals(v.estado())).count());

        // 80 km en 1 h no los hace ninguna unidad: queda una libre que no puede tomarlo.
        repositorio.pendientes.add(new Pedido(2L, "c2", 4, TipoPrioridad.PRIORIZADO_4H, new Nodo(70, 50),
                INICIO.plusMinutes(10).minusHours(3), 4));
        long antes = planificaciones(motor);
        MotorDePrueba.avanzarHasta(motor, INICIO.plusMinutes(40));

        // En media hora la unidad en ruta pasa por 20 esquinas y cada 2 minutos toca un reintento.
        long intentos = planificaciones(motor) - antes;
        assertTrue(intentos >= 5 && intentos <= 16, intentos + " planificaciones en 30 minutos");
    }

    private static long planificaciones(MotorSimulacion motor) {
        return (long) ReflectionTestUtils.getField(motor, "contadorPlanificaciones");
    }
}
