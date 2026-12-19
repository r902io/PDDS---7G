package pe.edu.pucp.sisrap.planificador.dominio.modelo;

/**
 * Evaluador único del compromiso de entrega. La ETA se calcula en Ruta y
 * respeta la regla configurada de medir el SLA al arribo o al fin de atención.
 * El resultado informa puntualidad; no impide despachar una ruta físicamente viable.
 */
public final class ValidadorSla {
    private static final double TOLERANCIA_HORAS = 1.0e-9;

    private ValidadorSla() { }

    public record Resultado(int pedidosTardios, double retrasoTotalHoras,
                            double holguraMinimaHoras) {
        public boolean cumpleTodos() { return pedidosTardios == 0; }
    }

    public static Resultado evaluar(Ruta ruta) {
        if (ruta == null) throw new IllegalArgumentException("Ruta obligatoria");
        int tardios = 0;
        double retrasoTotal = 0.0;
        double holguraMinima = Double.POSITIVE_INFINITY;
        for (int i = 0; i < ruta.getSecuenciaPedidos().size(); i++) {
            var pedido = ruta.getSecuenciaPedidos().get(i);
            double horaCumplimiento = ruta.horaCumplimientoSlaDe(i);
            double horaLimite = java.time.Duration.between(
                    ruta.getInicio(), pedido.getFechaLimite()).toNanos()
                    / 3_600_000_000_000.0;
            if (!Double.isFinite(horaCumplimiento) || !Double.isFinite(horaLimite)) {
                tardios++;
                retrasoTotal += 1_000_000.0;
                holguraMinima = Double.NEGATIVE_INFINITY;
                continue;
            }
            double holgura = horaLimite - horaCumplimiento;
            double demora = Math.max(0.0, -holgura);
            if (holgura < -TOLERANCIA_HORAS) {
                tardios++;
                retrasoTotal += demora;
            }
            holguraMinima = Math.min(holguraMinima, holgura);
        }
        return new Resultado(tardios, retrasoTotal, holguraMinima);
    }

    public static boolean cumplePlazos(Ruta ruta) {
        return evaluar(ruta).cumpleTodos();
    }

    /** Restricciones físicas duras. Una ETA tardía no vuelve imposible el despacho. */
    public static boolean fisicamenteViable(Ruta ruta) {
        return ruta != null && !ruta.isIntransitable() && !ruta.isFueraDeTurno();
    }

    /** Compatibilidad para diagnósticos: puntualidad más viabilidad física. */
    public static boolean cumpleRutaOperativa(Ruta ruta) {
        return fisicamenteViable(ruta) && cumplePlazos(ruta);
    }
}
