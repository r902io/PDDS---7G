package pe.edu.pucp.sisrap.simulacion.dominio;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Lote compacto de tramos confirmados por el motor. El navegador interpola
 * estos tramos localmente; el backend no genera ni transmite imágenes.
 */
public record LoteMovimientosVehiculo(
        Long idSimulacion,
        List<Movimiento> movimientos
) {

    public LoteMovimientosVehiculo {
        movimientos = movimientos == null ? List.of() : List.copyOf(movimientos);
    }

    public record Movimiento(
            String idVehiculo,
            long secuencia,
            PuntoSimulacion origen,
            PuntoSimulacion destino,
            LocalDateTime inicioSimulado,
            LocalDateTime finSimulado
    ) {
        public Movimiento {
            if (idVehiculo == null || idVehiculo.isBlank() || secuencia < 1
                    || origen == null || destino == null
                    || inicioSimulado == null || finSimulado == null
                    || finSimulado.isBefore(inicioSimulado)) {
                throw new IllegalArgumentException("Tramo de movimiento inválido");
            }
        }
    }
}
