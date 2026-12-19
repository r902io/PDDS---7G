
package pe.edu.pucp.sisrap.simulacion.dominio;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

public record ConfiguracionSimulacion(
        EscenarioSimulacion escenario,
        LocalDate fechaInicio,
        LocalTime horaInicio,
        long semilla,
        double factorTemporalOperacionDiaria
) {

    // Constructor compatible con las llamadas anteriores.
    // Por defecto, Operaciones Día a Día funciona a 1:1.
    public ConfiguracionSimulacion(
            EscenarioSimulacion escenario,
            LocalDate fechaInicio,
            long semilla
    ) {
        this(escenario, fechaInicio, LocalTime.MIDNIGHT, semilla, 1.0);
    }

    // Constructor compatible con las llamadas que incluyen hora.
    public ConfiguracionSimulacion(
            EscenarioSimulacion escenario,
            LocalDate fechaInicio,
            LocalTime horaInicio,
            long semilla
    ) {
        this(escenario, fechaInicio, horaInicio, semilla, 1.0);
    }

    public ConfiguracionSimulacion {
        if (escenario == null) {
            throw new IllegalArgumentException("El escenario es obligatorio");
        }

        if (fechaInicio == null) {
            throw new IllegalArgumentException("La fecha de inicio es obligatoria");
        }

        if (!Double.isFinite(factorTemporalOperacionDiaria)
                || factorTemporalOperacionDiaria <= 0.0) {
            throw new IllegalArgumentException(
                    "El factor temporal debe ser un número mayor que cero"
            );
        }

        horaInicio = horaInicio == null ? LocalTime.MIDNIGHT : horaInicio;

        // Estos escenarios comparan jornadas completas.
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

        // Operaciones Día a Día utiliza el factor configurable.
        if (escenario == EscenarioSimulacion.OPERACION_DIARIA) {
            return factorTemporalOperacionDiaria;
        }

        // Los otros escenarios conservan su cálculo original.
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
