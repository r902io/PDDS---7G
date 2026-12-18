package pe.edu.pucp.sisrap.simulacion.infraestructura;

/**
 * Compatibilidad con el antiguo registrador Ta/Sa/Sc.
 * No genera archivos, no crea directorios y no realiza escrituras locales.
 */
public final class RegistroTiemposPlanificacion {

    public RegistroTiemposPlanificacion() {
    }

    /** No se almacenan métricas ni se escriben reportes locales. */
    public synchronized void registrar(
            Long idSimulacion,
            String escenario,
            String tipo,
            double taRealSegundos,
            double saProgramadoRealSegundos,
            Double saObservadoRealSegundos,
            Double scConsumoRealSegundos,
            long llamadasConsumoPedidos) {
        // Intencionalmente vacío.
    }

    /** No se genera resumen final en disco. */
    public synchronized void registrarResumenEscenario(
            Long idSimulacion,
            String escenario,
            String estadoFinal,
            boolean finalizacionNatural,
            double duracionRealTotalSegundos,
            double saProgramadoRealSegundos,
            long planificacionesProgramadas,
            long planificacionesExtraordinarias,
            long revisionesRiesgo,
            Double scConsumoRealPendienteSegundos,
            long llamadasConsumoPedidosPendientes) {
        // Intencionalmente vacío.
    }
}
