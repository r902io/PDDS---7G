package pe.edu.pucp.sisrap.planificador.dominio.modelo;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Reglas temporales de los turnos y del refrigerio.
 *
 * Los horarios se cargan desde la tabla turno al preparar cada simulación.
 * Si una fila no tiene hora_alimentacion, se utiliza el punto medio del turno
 * como valor de respaldo, manteniendo el refrigerio dentro de su jornada.
 */
public final class JornadaOperativa {
    private static final double NANOS_HORA = 3_600_000_000_000.0;
    private static final long MINUTOS_DIA = 24L * 60L;
    private static final long MINUTOS_REFRIGERIO = 60L;

    private static volatile List<HorarioTurno> horarios = horariosPredeterminados();
    private static volatile boolean refrigerioHabilitado = true;

    private JornadaOperativa() { }

    public record HorarioTurno(LocalTime inicio, LocalTime fin, LocalTime alimentacion) {
        public HorarioTurno {
            Objects.requireNonNull(inicio, "La hora de inicio del turno es obligatoria");
            Objects.requireNonNull(fin, "La hora de fin del turno es obligatoria");
        }
    }

    /** Reemplaza los turnos activos por la configuración persistida, conservando refrigerio. */
    public static synchronized void configurar(List<HorarioTurno> configuracion) {
        configurar(configuracion, true);
    }

    /** Permite desactivar el refrigerio exclusivamente para Operaciones Día a Día. */
    public static synchronized void configurar(
            List<HorarioTurno> configuracion, boolean aplicarRefrigerio) {
        if (configuracion == null || configuracion.size() != 3) {
            throw new IllegalArgumentException("Se requieren exactamente tres turnos operativos");
        }

        List<HorarioTurno> ordenados = configuracion.stream()
                .sorted(Comparator.comparing(HorarioTurno::inicio))
                .toList();
        if (ordenados.stream().map(HorarioTurno::inicio).distinct().count() != ordenados.size()) {
            throw new IllegalArgumentException("Los turnos no pueden tener horas de inicio duplicadas");
        }

        java.util.ArrayList<HorarioTurno> normalizados = new java.util.ArrayList<>(ordenados.size());
        long sumaMinutos = 0L;
        for (int i = 0; i < ordenados.size(); i++) {
            HorarioTurno actual = ordenados.get(i);
            HorarioTurno siguiente = ordenados.get((i + 1) % ordenados.size());
            if (!actual.fin().equals(siguiente.inicio())) {
                throw new IllegalArgumentException(
                        "Los turnos deben ser consecutivos y cubrir las 24 horas sin cruces ni espacios");
            }

            long duracion = duracionMinutos(actual.inicio(), actual.fin());
            if (duracion <= 0 || duracion >= MINUTOS_DIA) {
                throw new IllegalArgumentException("La duración de un turno debe ser mayor que cero y menor que 24 horas");
            }
            sumaMinutos += duracion;

            LocalTime alimentacion = actual.alimentacion();
            if (alimentacion == null) {
                alimentacion = actual.inicio().plusMinutes(duracion / 2);
            }
            if (aplicarRefrigerio) {
                long desplazamientoComida = desplazamientoMinutos(actual.inicio(), alimentacion);
                long finComida = desplazamientoComida + MINUTOS_REFRIGERIO;
                // Cuando aplica, el refrigerio debe quedar dentro del turno,
                // al menos una hora después de su inicio y antes de su última hora.
                if (desplazamientoComida < MINUTOS_REFRIGERIO
                        || finComida > duracion - MINUTOS_REFRIGERIO) {
                    throw new IllegalArgumentException(
                            "El refrigerio debe durar una hora y ubicarse dentro del turno, "
                                    + "al menos una hora después de su inicio y una hora antes de su fin: "
                                    + actual.inicio() + "–" + actual.fin());
                }
            }
            normalizados.add(new HorarioTurno(actual.inicio(), actual.fin(), alimentacion));
        }

        if (sumaMinutos != MINUTOS_DIA) {
            throw new IllegalArgumentException("Los turnos configurados deben cubrir exactamente 24 horas");
        }
        horarios = List.copyOf(normalizados);
        refrigerioHabilitado = aplicarRefrigerio;
    }

    public static boolean refrigerioHabilitado() {
        return refrigerioHabilitado;
    }

    public static LocalDateTime inicioTurno(LocalDateTime momento) {
        Objects.requireNonNull(momento, "El momento es obligatorio");
        LocalTime hora = momento.toLocalTime();
        HorarioTurno anterior = null;
        for (HorarioTurno horario : horarios) {
            if (!hora.isBefore(horario.inicio())) anterior = horario;
            else break;
        }
        if (anterior != null) return momento.toLocalDate().atTime(anterior.inicio());
        HorarioTurno ultimo = horarios.get(horarios.size() - 1);
        return momento.toLocalDate().minusDays(1).atTime(ultimo.inicio());
    }

    public static LocalDateTime finTurno(LocalDateTime momento) {
        LocalDateTime inicio = inicioTurno(momento);
        HorarioTurno horario = horarioDe(inicio);
        return inicio.plusMinutes(duracionMinutos(horario.inicio(), horario.fin()));
    }

    public static LocalDateTime inicioRefrigerio(LocalDateTime inicioTurno) {
        LocalDateTime inicio = normalizarInicioTurno(inicioTurno);
        HorarioTurno horario = horarioDe(inicio);
        return inicio.plusMinutes(desplazamientoMinutos(horario.inicio(), horario.alimentacion()));
    }

    public static LocalDateTime finRefrigerio(LocalDateTime inicioTurno) {
        return inicioRefrigerio(inicioTurno).plusMinutes(MINUTOS_REFRIGERIO);
    }

    public static boolean refrigerio(LocalDateTime momento) {
        if (!refrigerioHabilitado) return false;
        LocalDateTime turno = inicioTurno(momento);
        LocalDateTime inicio = inicioRefrigerio(turno);
        return !momento.isBefore(inicio) && momento.isBefore(inicio.plusMinutes(MINUTOS_REFRIGERIO));
    }

    /** Avanza horas efectivas y omite íntegramente los refrigerios que atraviesa. */
    public static LocalDateTime avanzar(LocalDateTime inicio, double horasEfectivas) {
        if (!Double.isFinite(horasEfectivas) || horasEfectivas < 0) {
            throw new IllegalArgumentException("Duración de desplazamiento inválida");
        }
        long restante = Math.round(horasEfectivas * NANOS_HORA);
        if (!refrigerioHabilitado) return inicio.plusNanos(restante);
        LocalDateTime momento = inicio;
        while (restante > 0 || refrigerio(momento)) {
            LocalDateTime turno = inicioTurno(momento);
            LocalDateTime comienzaRefrigerio = inicioRefrigerio(turno);
            LocalDateTime terminaRefrigerio = finRefrigerio(turno);
            if (refrigerio(momento)) {
                momento = terminaRefrigerio;
                continue;
            }

            LocalDateTime proximoLimite = momento.isBefore(comienzaRefrigerio)
                    ? comienzaRefrigerio : finTurno(turno);
            long disponibles = Duration.between(momento, proximoLimite).toNanos();
            if (restante <= disponibles) return momento.plusNanos(restante);
            momento = proximoLimite;
            restante -= disponibles;
        }
        return momento;
    }

    /** Convierte un intervalo de reloj en horas realmente trabajadas. */
    public static double horasEfectivas(LocalDateTime desde, LocalDateTime hasta) {
        if (hasta.isBefore(desde)) throw new IllegalArgumentException("Intervalo de tiempo inválido");
        if (hasta.equals(desde)) return 0.0;
        if (!refrigerioHabilitado) {
            return Duration.between(desde, hasta).toNanos() / NANOS_HORA;
        }

        double total = Duration.between(desde, hasta).toNanos() / NANOS_HORA;
        LocalDateTime turno = inicioTurno(desde);
        while (turno.isBefore(hasta)) {
            LocalDateTime inicio = inicioRefrigerio(turno);
            LocalDateTime fin = finRefrigerio(turno);
            LocalDateTime comunInicio = inicio.isAfter(desde) ? inicio : desde;
            LocalDateTime comunFin = fin.isBefore(hasta) ? fin : hasta;
            if (comunFin.isAfter(comunInicio)) {
                total -= Duration.between(comunInicio, comunFin).toNanos() / NANOS_HORA;
            }
            turno = finTurno(turno);
        }
        return Math.max(0.0, total);
    }

    /**
     * Operación inversa de avanzar: reconstruye el inicio de un movimiento a
     * partir del reloj actual y sus horas efectivas acumuladas.
     */
    public static LocalDateTime retroceder(LocalDateTime fin, double horasEfectivas) {
        if (!Double.isFinite(horasEfectivas) || horasEfectivas < 0) {
            throw new IllegalArgumentException("Duración de retroceso inválida");
        }
        long restante = Math.round(horasEfectivas * NANOS_HORA);
        if (!refrigerioHabilitado) return fin.minusNanos(restante);
        LocalDateTime momento = fin;
        while (restante > 0) {
            LocalDateTime turno = inicioTurno(momento.minusNanos(1));
            LocalDateTime inicioComida = inicioRefrigerio(turno);
            LocalDateTime finComida = finRefrigerio(turno);

            // Si el instante final cae dentro del refrigerio o justo en su fin,
            // se retrocede hasta el comienzo del descanso sin consumir horas.
            if (momento.isAfter(inicioComida) && !momento.isAfter(finComida)) {
                momento = inicioComida;
                continue;
            }

            LocalDateTime limite = momento.isAfter(finComida) ? finComida : turno;
            long disponibles = Duration.between(limite, momento).toNanos();
            if (disponibles <= 0) {
                momento = turno.minusNanos(1);
                continue;
            }
            if (restante <= disponibles) return momento.minusNanos(restante);
            momento = limite;
            restante -= disponibles;
        }
        return momento;
    }

    private static LocalDateTime normalizarInicioTurno(LocalDateTime momento) {
        LocalDateTime inicio = inicioTurno(momento);
        if (!inicio.equals(momento)) {
            throw new IllegalArgumentException("Se esperaba el inicio exacto de un turno");
        }
        return inicio;
    }

    private static HorarioTurno horarioDe(LocalDateTime inicio) {
        return horarios.stream()
                .filter(h -> h.inicio().equals(inicio.toLocalTime()))
                .findFirst()
                .orElseThrow(() -> new IllegalStateException("No existe configuración para el turno " + inicio));
    }

    private static long desplazamientoMinutos(LocalTime inicio, LocalTime hora) {
        long minutos = Duration.between(inicio, hora).toMinutes();
        return minutos < 0 ? minutos + MINUTOS_DIA : minutos;
    }

    private static long duracionMinutos(LocalTime inicio, LocalTime fin) {
        long minutos = Duration.between(inicio, fin).toMinutes();
        return minutos <= 0 ? minutos + MINUTOS_DIA : minutos;
    }

    private static List<HorarioTurno> horariosPredeterminados() {
        return List.of(
                new HorarioTurno(LocalTime.of(7, 0), LocalTime.of(15, 0), LocalTime.of(11, 0)),
                new HorarioTurno(LocalTime.of(15, 0), LocalTime.of(23, 0), LocalTime.of(19, 0)),
                new HorarioTurno(LocalTime.of(23, 0), LocalTime.of(7, 0), LocalTime.of(3, 0))
        );
    }
}
