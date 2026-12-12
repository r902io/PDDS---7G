package pe.edu.pucp.sisrap.simulacion.dominio;

import java.util.List;

/** Página ordenada de eventos posteriores al cursor solicitado. */
public record PaginaEventosSimulacion(
        List<EventoSimulacion> eventos,
        long siguienteCursor,
        boolean hayMas
) {
    public PaginaEventosSimulacion {
        eventos = eventos == null ? List.of() : List.copyOf(eventos);
    }
}
