package pe.edu.pucp.sisrap.planificador.dominio.modelo;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import pe.edu.pucp.sisrap.almacen.dominio.Almacen;
import pe.edu.pucp.sisrap.experimentacion.dominio.Bloqueo;
import pe.edu.pucp.sisrap.flota.dominio.Vehiculo;
import pe.edu.pucp.sisrap.geografia.dominio.Nodo;
import pe.edu.pucp.sisrap.parametros.dominio.ReglasPlanificacion;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa.HorarioTurno;

/** Refrigerio escalonado: cada unidad descansa en su franja y la flota nunca se detiene entera. */
class JornadaOperativaTest {

    private static final LocalDate DIA = LocalDate.of(2026, 10, 1);
    private static final List<HorarioTurno> TURNOS = List.of(
            turno(7, 15), turno(15, 23), turno(23, 7));
    /** 144 unidades de los tres tipos, numeradas como en el caso. */
    private static final List<String> FLOTA = Stream.of("TA:40", "TM:56", "TB:48")
            .flatMap(t -> IntStream.rangeClosed(1, Integer.parseInt(t.substring(3)))
                    .mapToObj(i -> String.format("%s%02d", t.substring(0, 2), i)))
            .toList();

    private static HorarioTurno turno(int inicio, int fin) {
        return new HorarioTurno(LocalTime.of(inicio, 0), LocalTime.of(fin, 0));
    }

    private static LocalDateTime hora(int hora, int minuto) {
        return DIA.atTime(hora, minuto);
    }

    @AfterEach
    void restaurarTurnos() {
        JornadaOperativa.configurar(TURNOS);
    }

    // ------------------------------------------------------------------
    // Franjas
    // ------------------------------------------------------------------

    @Test
    void elNumeroDelCodigoDefineLaFranja() {
        assertEquals(1, JornadaOperativa.de("TA01").franja(hora(9, 0)));
        assertEquals(6, JornadaOperativa.de("TM06").franja(hora(9, 0)));
        assertEquals(1, JornadaOperativa.de("TB07").franja(hora(9, 0)));
        assertEquals(hora(8, 0), JornadaOperativa.de("TA01").inicioRefrigerio(hora(9, 0)));
        assertEquals(hora(13, 0), JornadaOperativa.de("TA06").inicioRefrigerio(hora(9, 0)));
        assertEquals(hora(14, 0), JornadaOperativa.de("TA06").finRefrigerio(hora(9, 0)));
    }

    @Test
    void unCodigoSinNumeroSiempreCaeEnLaMismaFranja() {
        int franja = JornadaOperativa.de("RESERVA").franja(hora(9, 0));
        assertTrue(franja >= 1 && franja <= 6);
        JornadaOperativa.configurar(TURNOS);
        assertEquals(franja, JornadaOperativa.de("RESERVA").franja(hora(9, 0)));
    }

    @Test
    void todasLasFranjasQuedanDentroDeLaVentanaDelTurno() {
        for (LocalDateTime momento = hora(0, 0); momento.isBefore(hora(0, 0).plusDays(1)); momento = momento.plusHours(1)) {
            LocalDateTime inicioTurno = JornadaOperativa.inicioTurno(momento);
            LocalDateTime finTurno = JornadaOperativa.finTurno(momento);
            for (String id : FLOTA) {
                JornadaOperativa.Unidad jornada = JornadaOperativa.de(id);
                LocalDateTime inicio = jornada.inicioRefrigerio(momento), fin = jornada.finRefrigerio(momento);
                assertEquals(Duration.ofHours(1), Duration.between(inicio, fin));
                assertFalse(inicio.isBefore(inicioTurno.plusHours(1)), id + " descansa en la primera hora");
                assertFalse(fin.isAfter(finTurno.minusHours(1)), id + " descansa en la última hora");
            }
        }
        assertEquals(hora(8, 0), JornadaOperativa.inicioVentanaRefrigerio(hora(9, 0)));
        assertEquals(hora(14, 0), JornadaOperativa.finVentanaRefrigerio(hora(9, 0)));
    }

    @Test
    void lasUnidadesSeRepartenEnTodasLasFranjas() {
        assertEquals(144, FLOTA.size());
        Map<Integer, Long> porFranja = FLOTA.stream().collect(Collectors.groupingBy(
                id -> JornadaOperativa.de(id).franja(hora(9, 0)), Collectors.counting()));
        assertEquals(Set.of(1, 2, 3, 4, 5, 6), porFranja.keySet());
        porFranja.forEach((franja, cantidad) ->
                assertTrue(cantidad >= 22 && cantidad <= 26, "franja " + franja + ": " + cantidad));
    }

    @Test
    void enNingunMomentoDescansaTodaLaFlota() {
        for (LocalDateTime t = hora(0, 0); t.isBefore(hora(0, 0).plusDays(1)); t = t.plusMinutes(5)) {
            LocalDateTime momento = t;
            long descansando = FLOTA.stream().filter(id -> JornadaOperativa.de(id).refrigerio(momento)).count();
            assertTrue(descansando <= 26, descansando + " unidades a las " + momento.toLocalTime());
        }
    }

    @Test
    void elNumeroDeFranjasSigueLaDuracionDelTurno() {
        JornadaOperativa.configurar(List.of(turno(6, 12), turno(12, 22), turno(22, 6)));
        JornadaOperativa.Unidad quinta = JornadaOperativa.de("TA05");
        // 4 franjas de mañana, 8 de tarde y 6 de noche.
        assertEquals(1, quinta.franja(hora(7, 0)));
        assertEquals(5, quinta.franja(hora(13, 0)));
        assertEquals(hora(17, 0), quinta.inicioRefrigerio(hora(13, 0)));
        assertEquals(hora(21, 0), JornadaOperativa.finVentanaRefrigerio(hora(13, 0)));
        assertEquals(5, quinta.franja(hora(23, 0)));
    }

    @Test
    void rechazaUnTurnoSinEspacioParaElRefrigerio() {
        assertThrows(IllegalArgumentException.class, () -> JornadaOperativa.configurar(
                List.of(turno(7, 9), turno(9, 23), turno(23, 7))));
    }

    @Test
    void entreDosLimitesLaUnidadTrabajaODescansaTodoElIntervalo() {
        for (LocalDateTime t = hora(0, 0); t.isBefore(hora(0, 0).plusDays(1)); ) {
            LocalDateTime limite = JornadaOperativa.proximoLimite(t);
            assertTrue(limite.isAfter(t));
            double duracion = Duration.between(t, limite).toMinutes() / 60.0;
            for (String id : List.of("TA01", "TA02", "TA03", "TA04", "TA05", "TA06")) {
                JornadaOperativa.Unidad jornada = JornadaOperativa.de(id);
                assertEquals(jornada.refrigerio(t) ? 0 : duracion, jornada.horasEfectivas(t, limite), 1e-9);
            }
            t = limite;
        }
    }

    // ------------------------------------------------------------------
    // Tiempo trabajado
    // ------------------------------------------------------------------

    @Test
    void avanzarSaltaSoloElRefrigerioDeLaUnidad() {
        // TA01 descansa de 08:00 a 09:00 y TA06 de 13:00 a 14:00.
        assertEquals(hora(10, 30), JornadaOperativa.de("TA01").avanzar(hora(7, 30), 2));
        assertEquals(hora(9, 30), JornadaOperativa.de("TA06").avanzar(hora(7, 30), 2));
        assertEquals(hora(9, 0), JornadaOperativa.de("TA01").avanzar(hora(8, 20), 0));
        assertEquals(hora(8, 0), JornadaOperativa.de("TA01").avanzar(hora(7, 30), 0.5));
    }

    @Test
    void retrocederDeshaceLoQueAvanza() {
        for (String id : List.of("TA01", "TM03", "TB06")) {
            JornadaOperativa.Unidad jornada = JornadaOperativa.de(id);
            for (double horas : new double[] {0.25, 1.5, 6, 13.75}) {
                LocalDateTime salida = jornada.avanzar(hora(7, 10), 0);
                LocalDateTime llegada = jornada.avanzar(salida, horas);
                assertEquals(salida, jornada.retroceder(llegada, horas), id + " con " + horas + " h");
                assertEquals(horas, jornada.horasEfectivas(salida, llegada), 1e-9);
            }
        }
    }

    @Test
    void enUnDiaCadaUnidadDescansaTresHoras() {
        for (String id : FLOTA) {
            assertEquals(21.0, JornadaOperativa.de(id).horasEfectivas(hora(7, 0), hora(7, 0).plusDays(1)), 1e-9);
        }
    }

    // ------------------------------------------------------------------
    // Rutas
    // ------------------------------------------------------------------

    @Test
    void unaRutaQueCruzaSuFranjaTardaExactamenteUnaHoraMas() {
        // 24 km a 12 km/h desde las 07:30: 2 h de viaje y 1 h de atención.
        Ruta conPausa = ruta("TB01", hora(7, 30), List.of());
        Ruta sinPausa = ruta("TB06", hora(7, 30), List.of());

        assertEquals(2.0, sinPausa.horaLlegadaDe(0), 1e-9);
        assertEquals(3.0, conPausa.horaLlegadaDe(0), 1e-9);
        assertEquals(sinPausa.getDistanciaTotalKm(), conPausa.getDistanciaTotalKm(), 1e-9);
        assertEquals(sinPausa.horaEntregaDe(0) + 1, conPausa.horaEntregaDe(0), 1e-9);
    }

    @Test
    void conCallesCerradasTambienSumaSoloUnaHora() {
        // Cierre lejos de la ruta: obliga a usar la búsqueda con calendario.
        List<Bloqueo> cierres = List.of(new Bloqueo(hora(0, 0), hora(23, 0), List.of(new Nodo(60, 40), new Nodo(62, 40))));
        assertEquals(2.0, ruta("TB06", hora(7, 30), cierres).horaLlegadaDe(0), 1e-9);
        assertEquals(3.0, ruta("TB01", hora(7, 30), cierres).horaLlegadaDe(0), 1e-9);
    }

    @Test
    void siLaPausaHaceCoincidirConUnCierreSeDesvia() {
        // La calle se cierra a las 09:30: TB06 ya pasó, TB01 llega después de su refrigerio.
        List<Bloqueo> cierres = List.of(new Bloqueo(hora(9, 20), hora(12, 0), List.of(new Nodo(20, 0), new Nodo(20, 3))));
        double directa = ruta("TB06", hora(7, 30), cierres).horaLlegadaDe(0);
        double desviada = ruta("TB01", hora(7, 30), cierres).horaLlegadaDe(0);
        assertEquals(2.0, directa, 1e-9);
        assertNotEquals(3.0, desviada, 1e-9);
        assertTrue(desviada > 3.0 && Double.isFinite(desviada));
    }

    private static Ruta ruta(String id, LocalDateTime inicio, List<Bloqueo> cierres) {
        Nodo origen = new Nodo(0, 0);
        Ruta ruta = new Ruta(new Vehiculo(id, 4, 12, 3, origen), new Almacen("ALM-CENTRAL", origen, null, null),
                origen, true, inicio, new ReglasPlanificacion(1, 1, true, false, 70, 50));
        ruta.setCalendarioBloqueos(cierres);
        ruta.getSecuenciaPedidos().add(new Pedido(1L, "c1", 2, TipoPrioridad.REGULAR_36H,
                new Nodo(24, 0), inicio, 36));
        ruta.recalcular();
        return ruta;
    }
}
