package pe.edu.pucp.sisrap.simulacion.dominio;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

public record SnapshotSimulacion(
        Long idSimulacion,
        EstadoSimulacion estado,
        EscenarioSimulacion escenario,
        LocalDateTime relojSimulado,
        LocalDateTime fechaHoraInicio,
        LocalDateTime fechaHoraFin,
        String algoritmo,
        String perfil,
        ResumenPedidosSimulacion pedidos,
        int bloqueosActivos,
        List<VehiculoSnapshot> vehiculos,
        String mensaje,
        IndicadoresOperacion indicadores,
        long revisionOperativa,
        /** Cuántas unidades descansan ahora; el refrigerio es escalonado, nunca toda la flota. */
        int unidadesEnRefrigerio,
        /** Hora real en que empezó la corrida; no depende del reloj de cada navegador. */
        Instant inicioReal,
        /** Hora real en que terminó; null mientras sigue activa. */
        Instant finReal,
        JornadaActual jornada
) {

    public SnapshotSimulacion {
        indicadores = indicadores == null ? IndicadoresOperacion.vacios() : indicadores;
        vehiculos =
                vehiculos == null
                        ? List.of()
                        : List.copyOf(vehiculos);
    }

    public static SnapshotSimulacion detenida(
            String algoritmo,
            String perfil
    ) {
        return new SnapshotSimulacion(
                null,
                EstadoSimulacion.DETENIDA,
                null,
                null,
                null,
                null,
                algoritmo,
                perfil,
                new ResumenPedidosSimulacion(
                        0,
                        0,
                        0,
                        0,
                        0,
                        0,
                        0,
                        0,
                        0,
                        0
                ),
                0,
                List.of(),
                null,
                IndicadoresOperacion.vacios(),
                0L,
                0,
                null,
                null,
                null
        );
    }
}
