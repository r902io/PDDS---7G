package pe.edu.pucp.sisrap.simulacion.dominio;

import java.time.LocalDateTime;

import pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa;

/**
 * Turno vigente y la ventana en que las unidades se turnan para su refrigerio,
 * según los horarios configurados para la corrida.
 */
public record JornadaActual(
        int turno,
        LocalDateTime inicio,
        LocalDateTime fin,
        LocalDateTime refrigerioInicio,
        LocalDateTime refrigerioFin) {

    public static JornadaActual en(LocalDateTime momento) {
        LocalDateTime inicio = JornadaOperativa.inicioTurno(momento);
        return new JornadaActual(
                JornadaOperativa.numeroTurno(momento),
                inicio,
                JornadaOperativa.finTurno(momento),
                JornadaOperativa.inicioVentanaRefrigerio(momento),
                JornadaOperativa.finVentanaRefrigerio(momento));
    }
}
