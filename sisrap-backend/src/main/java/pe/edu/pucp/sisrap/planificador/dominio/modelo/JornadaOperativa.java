package pe.edu.pucp.sisrap.planificador.dominio.modelo;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reglas temporales de los turnos y del refrigerio escalonado.
 *
 * <p>El caso pide una hora de alimentación dentro del turno, al menos una hora
 * después de su inicio y una hora antes de su fin. Esa ventana se divide en
 * franjas de una hora y cada unidad descansa siempre en la misma: así nunca se
 * detiene toda la flota. Con turnos de 8 horas hay 6 franjas.</p>
 *
 * <p>Los turnos se cargan desde la tabla {@code turno} al preparar cada corrida.
 * Su columna {@code hora_alimentacion} ya no se usa: fijaba una sola hora para
 * todas las unidades.</p>
 */
public final class JornadaOperativa {
    private static final double NANOS_HORA = 3_600_000_000_000.0;
    private static final int MINUTOS_DIA = 24 * 60;
    private static final int MINUTOS_REFRIGERIO = 60;
    /** Distancia mínima del refrigerio al inicio y al fin del turno. */
    private static final int MINUTOS_MARGEN = 60;

    private static volatile Configuracion vigente = Configuracion.de(List.of(
            new HorarioTurno(LocalTime.of(7, 0), LocalTime.of(15, 0)),
            new HorarioTurno(LocalTime.of(15, 0), LocalTime.of(23, 0)),
            new HorarioTurno(LocalTime.of(23, 0), LocalTime.of(7, 0))));

    private JornadaOperativa() { }

    public record HorarioTurno(LocalTime inicio, LocalTime fin) {
        public HorarioTurno {
            Objects.requireNonNull(inicio, "La hora de inicio del turno es obligatoria");
            Objects.requireNonNull(fin, "La hora de fin del turno es obligatoria");
        }

        int duracionMinutos() {
            int minutos = (int) Duration.between(inicio, fin).toMinutes();
            return minutos <= 0 ? minutos + MINUTOS_DIA : minutos;
        }

        int franjas() {
            return (duracionMinutos() - 2 * MINUTOS_MARGEN) / MINUTOS_REFRIGERIO;
        }
    }

    /** Turnos ordenados por hora de inicio y las unidades ya asignadas a una franja. */
    private record Configuracion(List<HorarioTurno> horarios, int ciclo, Map<String, Unidad> unidades) {
        static Configuracion de(List<HorarioTurno> horarios) {
            int ciclo = 1;
            for (HorarioTurno h : horarios) ciclo = minimoComunMultiplo(ciclo, h.franjas());
            return new Configuracion(List.copyOf(horarios), ciclo, new ConcurrentHashMap<>());
        }

        HorarioTurno horarioDe(LocalDateTime inicioTurno) {
            LocalTime hora = inicioTurno.toLocalTime();
            for (HorarioTurno h : horarios) if (h.inicio().equals(hora)) return h;
            throw new IllegalStateException("No existe configuración para el turno " + inicioTurno);
        }

        private static int minimoComunMultiplo(int a, int b) {
            int x = a, y = b;
            while (y != 0) { int resto = x % y; x = y; y = resto; }
            return a / x * b;
        }
    }

    /** Reemplaza los turnos activos por la configuración persistida. */
    public static synchronized void configurar(List<HorarioTurno> configuracion) {
        if (configuracion == null || configuracion.size() != 3) {
            throw new IllegalArgumentException("Se requieren exactamente tres turnos operativos");
        }

        List<HorarioTurno> ordenados = new ArrayList<>(configuracion);
        ordenados.sort(Comparator.comparing(HorarioTurno::inicio));
        if (ordenados.stream().map(HorarioTurno::inicio).distinct().count() != ordenados.size()) {
            throw new IllegalArgumentException("Los turnos no pueden tener horas de inicio duplicadas");
        }

        int sumaMinutos = 0;
        for (int i = 0; i < ordenados.size(); i++) {
            HorarioTurno actual = ordenados.get(i);
            HorarioTurno siguiente = ordenados.get((i + 1) % ordenados.size());
            if (!actual.fin().equals(siguiente.inicio())) {
                throw new IllegalArgumentException(
                        "Los turnos deben ser consecutivos y cubrir las 24 horas sin cruces ni espacios");
            }
            if (actual.franjas() < 1) {
                throw new IllegalArgumentException("El turno " + actual.inicio() + " a " + actual.fin()
                        + " debe durar al menos tres horas: una de refrigerio y una de margen a cada lado");
            }
            sumaMinutos += actual.duracionMinutos();
        }
        if (sumaMinutos != MINUTOS_DIA) {
            throw new IllegalArgumentException("Los turnos configurados deben cubrir exactamente 24 horas");
        }
        vigente = Configuracion.de(ordenados);
    }

    public static LocalDateTime inicioTurno(LocalDateTime momento) {
        Objects.requireNonNull(momento, "El momento es obligatorio");
        List<HorarioTurno> horarios = vigente.horarios();
        LocalTime hora = momento.toLocalTime();
        for (int i = horarios.size() - 1; i >= 0; i--) {
            LocalTime inicio = horarios.get(i).inicio();
            if (!hora.isBefore(inicio)) return momento.toLocalDate().atTime(inicio);
        }
        return momento.toLocalDate().minusDays(1).atTime(horarios.get(horarios.size() - 1).inicio());
    }

    public static LocalDateTime finTurno(LocalDateTime momento) {
        LocalDateTime inicio = inicioTurno(momento);
        return inicio.plusMinutes(vigente.horarioDe(inicio).duracionMinutos());
    }

    /** Número del turno dentro del día: el 1 es el que empieza más temprano. */
    public static int numeroTurno(LocalDateTime momento) {
        Configuracion c = vigente;
        return c.horarios().indexOf(c.horarioDe(inicioTurno(momento))) + 1;
    }

    /** Inicio de la primera franja de refrigerio del turno. */
    public static LocalDateTime inicioVentanaRefrigerio(LocalDateTime momento) {
        return inicioTurno(momento).plusMinutes(MINUTOS_MARGEN);
    }

    /** Fin de la última franja de refrigerio del turno. */
    public static LocalDateTime finVentanaRefrigerio(LocalDateTime momento) {
        LocalDateTime turno = inicioTurno(momento);
        return turno.plusMinutes(MINUTOS_MARGEN
                + (long) vigente.horarioDe(turno).franjas() * MINUTOS_REFRIGERIO);
    }

    /**
     * Próximo instante en que alguna unidad puede empezar o terminar su refrigerio;
     * fuera de la ventana, el fin del turno. Entre dos límites consecutivos cada
     * unidad trabaja o descansa todo el intervalo.
     */
    public static LocalDateTime proximoLimite(LocalDateTime momento) {
        LocalDateTime inicio = inicioVentanaRefrigerio(momento);
        if (momento.isBefore(inicio)) return inicio;
        if (!momento.isBefore(finVentanaRefrigerio(momento))) return finTurno(momento);
        long franjas = Duration.between(inicio, momento).toMinutes() / MINUTOS_REFRIGERIO;
        return inicio.plusMinutes((franjas + 1) * MINUTOS_REFRIGERIO);
    }

    /** Jornada de una unidad, con su refrigerio en la franja que le toca. */
    public static Unidad de(String idVehiculo) {
        Configuracion c = vigente;
        Unidad conocida = c.unidades().get(idVehiculo);
        if (conocida != null) return conocida;
        Unidad nueva = new Unidad(Math.floorMod(numeroDe(idVehiculo), c.ciclo()));
        c.unidades().put(idVehiculo, nueva);
        return nueva;
    }

    /** Número del código menos 1 (TA01 es 0). Sin número se usa un hash, que no cambia entre corridas. */
    private static int numeroDe(String idVehiculo) {
        Objects.requireNonNull(idVehiculo, "El código de la unidad es obligatorio");
        int inicio = idVehiculo.length();
        while (inicio > 0 && Character.isDigit(idVehiculo.charAt(inicio - 1))) inicio--;
        String digitos = idVehiculo.substring(inicio);
        if (digitos.isEmpty() || digitos.length() > 9) return idVehiculo.hashCode();
        return Integer.parseInt(digitos) - 1;
    }

    /**
     * Tiempo de trabajo de una unidad. Dos unidades con la misma franja son iguales
     * y comparten resultados en las cachés del planificador.
     *
     * @param grupo posición de la unidad en el reparto; su franja es el grupo módulo
     *              el número de franjas del turno
     */
    public record Unidad(int grupo) {

        /** Franja que usa la unidad en el turno de ese momento; la primera es la 1. */
        public int franja(LocalDateTime momento) {
            return Math.floorMod(grupo, vigente.horarioDe(inicioTurno(momento)).franjas()) + 1;
        }

        /** Inicio del refrigerio de la unidad en el turno que contiene ese momento. */
        public LocalDateTime inicioRefrigerio(LocalDateTime momento) {
            LocalDateTime turno = inicioTurno(momento);
            int franja = Math.floorMod(grupo, vigente.horarioDe(turno).franjas());
            return turno.plusMinutes(MINUTOS_MARGEN + (long) franja * MINUTOS_REFRIGERIO);
        }

        public LocalDateTime finRefrigerio(LocalDateTime momento) {
            return inicioRefrigerio(momento).plusMinutes(MINUTOS_REFRIGERIO);
        }

        public boolean refrigerio(LocalDateTime momento) {
            LocalDateTime inicio = inicioRefrigerio(momento);
            return !momento.isBefore(inicio) && momento.isBefore(inicio.plusMinutes(MINUTOS_REFRIGERIO));
        }

        /** Primer refrigerio que empieza en ese momento o después. */
        public LocalDateTime proximoRefrigerio(LocalDateTime momento) {
            LocalDateTime inicio = inicioRefrigerio(momento);
            return inicio.isBefore(momento) ? inicioRefrigerio(finTurno(momento)) : inicio;
        }

        /** Horas que faltan para que deje de trabajar; 0 si está en su refrigerio. */
        public double horasHastaRefrigerio(LocalDateTime momento) {
            return refrigerio(momento) ? 0.0
                    : Duration.between(momento, proximoRefrigerio(momento)).toNanos() / NANOS_HORA;
        }

        /** Avanza horas efectivas y omite íntegramente los refrigerios que atraviesa. */
        public LocalDateTime avanzar(LocalDateTime inicio, double horasEfectivas) {
            long restante = nanos(horasEfectivas);
            LocalDateTime momento = refrigerio(inicio) ? finRefrigerio(inicio) : inicio;
            while (restante > 0) {
                LocalDateTime descanso = proximoRefrigerio(momento);
                long disponibles = Duration.between(momento, descanso).toNanos();
                if (restante <= disponibles) return momento.plusNanos(restante);
                restante -= disponibles;
                momento = descanso.plusMinutes(MINUTOS_REFRIGERIO);
            }
            return momento;
        }

        /** Convierte un intervalo de reloj en horas realmente trabajadas. */
        public double horasEfectivas(LocalDateTime desde, LocalDateTime hasta) {
            if (hasta.isBefore(desde)) throw new IllegalArgumentException("Intervalo de tiempo inválido");
            long total = Duration.between(desde, hasta).toNanos();
            for (LocalDateTime turno = inicioTurno(desde); turno.isBefore(hasta); turno = finTurno(turno)) {
                LocalDateTime inicio = inicioRefrigerio(turno);
                LocalDateTime fin = inicio.plusMinutes(MINUTOS_REFRIGERIO);
                LocalDateTime comunInicio = inicio.isAfter(desde) ? inicio : desde;
                LocalDateTime comunFin = fin.isBefore(hasta) ? fin : hasta;
                if (comunFin.isAfter(comunInicio)) total -= Duration.between(comunInicio, comunFin).toNanos();
            }
            return total / NANOS_HORA;
        }

        /**
         * Operación inversa de avanzar: reconstruye el inicio de un movimiento a
         * partir del reloj actual y sus horas efectivas acumuladas.
         */
        public LocalDateTime retroceder(LocalDateTime fin, double horasEfectivas) {
            long restante = nanos(horasEfectivas);
            LocalDateTime momento = fin;
            while (restante > 0) {
                LocalDateTime inicioComida = inicioRefrigerio(momento);
                if (!inicioComida.isBefore(momento)) {
                    inicioComida = inicioRefrigerio(inicioTurno(momento).minusNanos(1));
                }
                LocalDateTime finComida = inicioComida.plusMinutes(MINUTOS_REFRIGERIO);
                // Dentro del refrigerio, o justo en su fin, se vuelve a su comienzo sin consumir horas.
                long disponibles = Duration.between(finComida, momento).toNanos();
                if (disponibles > 0) {
                    if (restante <= disponibles) return momento.minusNanos(restante);
                    restante -= disponibles;
                }
                momento = inicioComida;
            }
            return momento;
        }

        private static long nanos(double horas) {
            if (!Double.isFinite(horas) || horas < 0) {
                throw new IllegalArgumentException("Duración inválida: " + horas);
            }
            return Math.round(horas * NANOS_HORA);
        }
    }
}
