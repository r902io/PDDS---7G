package pe.edu.pucp.sisrap.simulacion.dominio;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.LocalDateTime;

import org.junit.jupiter.api.Test;

/** El turno que se informa en pantalla sale de los horarios configurados, también de madrugada. */
class JornadaActualTest {

    private static LocalDateTime dia(int dia, int hora, int minuto) {
        return LocalDateTime.of(2026, 10, dia, hora, minuto);
    }

    @Test
    void informaElTurnoVigenteYSuRefrigerio() {
        assertEquals(new JornadaActual(1, dia(1, 7, 0), dia(1, 15, 0), dia(1, 11, 0), dia(1, 12, 0)),
                JornadaActual.en(dia(1, 7, 0)));
        assertEquals(new JornadaActual(2, dia(1, 15, 0), dia(1, 23, 0), dia(1, 19, 0), dia(1, 20, 0)),
                JornadaActual.en(dia(1, 22, 59)));
    }

    @Test
    void elTurnoDeNocheEmpiezaElDiaAnterior() {
        JornadaActual noche = new JornadaActual(3, dia(1, 23, 0), dia(2, 7, 0), dia(2, 3, 0), dia(2, 4, 0));

        assertEquals(noche, JornadaActual.en(dia(1, 23, 30)));
        assertEquals(noche, JornadaActual.en(dia(2, 0, 0)));
        assertEquals(noche, JornadaActual.en(dia(2, 6, 59)));
    }
}
