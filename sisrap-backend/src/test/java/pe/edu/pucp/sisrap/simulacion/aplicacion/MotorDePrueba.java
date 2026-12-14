package pe.edu.pucp.sisrap.simulacion.aplicacion;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;

import org.springframework.test.util.ReflectionTestUtils;

import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario;
import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.ParametrosAverias;
import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.Plantilla;
import pe.edu.pucp.sisrap.control.aplicacion.GestionarControlSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.ConfiguracionSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.EscenarioSimulacion;
import pe.edu.pucp.sisrap.simulacion.infraestructura.ColaPersistenciaRecorridos;
import pe.edu.pucp.sisrap.simulacion.infraestructura.SseSimulacion;

/** Una corrida sin base de datos ni servidor, que avanza al instante simulado que pida la prueba. */
final class MotorDePrueba {

    private MotorDePrueba() { }

    static MotorSimulacion iniciar(RepositorioSimulacionEnMemoria repositorio, ParametrosAverias parametros,
                                   LocalDateTime inicio) {
        JdbcConfiguracionEscenario escenarios = mock(JdbcConfiguracionEscenario.class);
        when(escenarios.consultar(any())).thenReturn(new Plantilla(EscenarioSimulacion.OPERACION_DIARIA,
                70, 50, List.of(), List.of(), null, parametros, null, null));
        MotorSimulacion motor = new MotorSimulacion(repositorio, mock(GestionarControlSimulacion.class),
                mock(SseSimulacion.class), mock(ColaPersistenciaRecorridos.class), escenarios, "BASE", 250);
        motor.iniciar(new ConfiguracionSimulacion(EscenarioSimulacion.OPERACION_DIARIA,
                inicio.toLocalDate(), LocalTime.from(inicio), 7L));
        return motor;
    }

    /** Procesa la corrida hasta ese instante exacto, sin depender del reloj real. */
    static void avanzarHasta(MotorSimulacion motor, LocalDateTime instante) {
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
}
