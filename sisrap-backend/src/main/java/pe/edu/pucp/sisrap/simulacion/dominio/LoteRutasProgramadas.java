package pe.edu.pucp.sisrap.simulacion.dominio;

import java.time.LocalDateTime;
import java.util.List;

/**
 * Órdenes de movimiento. El reloj y el factor se incluyen para sincronizar el
 * navegador desde el primer mensaje, sin esperar una segunda muestra completa.
 */
public record LoteRutasProgramadas(
        Long idSimulacion,
        LocalDateTime relojSimulado,
        long instanteServidorEpochMs,
        double factorTemporal,
        List<RutaProgramada> rutas
) {
    public LoteRutasProgramadas {
        rutas = rutas == null ? List.of() : List.copyOf(rutas);
        if (idSimulacion == null || idSimulacion <= 0
                || relojSimulado == null
                || instanteServidorEpochMs <= 0
                || !Double.isFinite(factorTemporal) || factorTemporal <= 0) {
            throw new IllegalArgumentException("Referencia temporal de rutas inválida");
        }
    }

    public record RutaProgramada(
            String idVehiculo,
            long revisionRuta,
            PuntoRutaVisual posicionActual,
            boolean activa,
            List<TramoProgramado> tramos
    ) {
        public RutaProgramada {
            if (idVehiculo == null || idVehiculo.isBlank()
                    || revisionRuta < 1 || posicionActual == null) {
                throw new IllegalArgumentException("Ruta visual programada inválida");
            }
            tramos = tramos == null ? List.of() : List.copyOf(tramos);
            if (activa && tramos.isEmpty()) {
                throw new IllegalArgumentException("Una ruta activa necesita al menos un tramo");
            }
        }
    }

    /** Coordenadas continuas para representar también el punto exacto de una pausa. */
    public record PuntoRutaVisual(double x, double y) {
        public PuntoRutaVisual {
            if (!Double.isFinite(x) || !Double.isFinite(y)) {
                throw new IllegalArgumentException("Coordenada visual inválida");
            }
        }
    }

    public record TramoProgramado(
            long secuencia,
            PuntoRutaVisual origen,
            PuntoRutaVisual destino,
            LocalDateTime inicioSimulado,
            LocalDateTime finSimulado,
            double velocidadKmh,
            double distanciaKm
    ) {
        public TramoProgramado {
            if (secuencia < 1 || origen == null || destino == null
                    || inicioSimulado == null || finSimulado == null
                    || !finSimulado.isAfter(inicioSimulado)
                    || !Double.isFinite(velocidadKmh) || velocidadKmh <= 0
                    || !Double.isFinite(distanciaKm) || distanciaKm <= 0) {
                throw new IllegalArgumentException("Tramo visual programado inválido");
            }
            double dx = Math.abs(destino.x() - origen.x());
            double dy = Math.abs(destino.y() - origen.y());
            if ((dx == 0 && dy == 0) || (dx != 0 && dy != 0)) {
                throw new IllegalArgumentException("El tramo debe ser ortogonal y no nulo");
            }
        }
    }
}
