package pe.edu.pucp.sisrap.simulacion.dominio;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;


public record ConfiguracionSimulacion(
        EscenarioSimulacion escenario,
        LocalDate fechaInicio,
        LocalTime horaInicio,
        long semilla
) {

    public ConfiguracionSimulacion(EscenarioSimulacion escenario, LocalDate fechaInicio, long semilla) {
        this(escenario, fechaInicio, LocalTime.MIDNIGHT, semilla);
    }

    public ConfiguracionSimulacion {
        if (escenario == null) {
            throw new IllegalArgumentException("El escenario es obligatorio");
        }
        if (fechaInicio == null) {
            throw new IllegalArgumentException("La fecha de inicio es obligatoria");
        }
        horaInicio = horaInicio == null ? LocalTime.MIDNIGHT : horaInicio;
        // Estos escenarios comparan jornadas completas: iniciar a otra hora
        // recortaría el primer día y parte del último, alterando la demanda diaria.
        if (escenario == EscenarioSimulacion.SIMULACION_CINCO_DIAS
                || escenario == EscenarioSimulacion.COLAPSO_LOGISTICO) {
            horaInicio = LocalTime.MIDNIGHT;
        }
    }

    public LocalDateTime fechaHoraInicio() {
        return fechaInicio.atTime(horaInicio);
    }

    public LocalDateTime fechaHoraFin() {
        return escenario.calcularFechaFin(fechaHoraInicio());
    }

    public Duration duracionSimuladaMaxima() {
        return Duration.between(fechaHoraInicio(), fechaHoraFin());
    }

    public Duration duracionRealObjetivo() {
        return escenario.duracionRealObjetivo();
    }

    public double factorTemporalInterno() {
        // Operaciones día a día representa tiempo de pared: un segundo real
        // equivale exactamente a un segundo operativo.
        if (escenario == EscenarioSimulacion.OPERACION_DIARIA) return 1.0;
        double nanosSimuladosReferencia =
                escenario.duracionSimuladaReferencia().toNanos();
        double nanosReales = duracionRealObjetivo().toNanos();

        if (nanosReales <= 0.0) {
            throw new IllegalStateException(
                    "La duración real objetivo debe ser mayor que cero"
            );
        }

        return nanosSimuladosReferencia / nanosReales;
    }
}
