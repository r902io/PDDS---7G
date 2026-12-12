package pe.edu.pucp.sisrap.simulacion.dominio;

import java.time.LocalDateTime;
import tools.jackson.databind.JsonNode;

/** Evento inmutable del registro central de una corrida. */
public record EventoSimulacion(
        long idEvento,
        String tipo,
        LocalDateTime relojSimulado,
        JsonNode contenido
) { }
