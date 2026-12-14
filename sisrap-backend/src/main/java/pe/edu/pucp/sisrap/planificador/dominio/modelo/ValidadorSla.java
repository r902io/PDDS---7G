package pe.edu.pucp.sisrap.planificador.dominio.modelo;

/**
 * Validador único del compromiso de entrega. La ETA se calcula en Ruta y
 * respeta la regla configurada de medir el SLA al arribo o al fin de atención.
 * Un plazo incumplido nunca se convierte en una asignación normal válida.
 */
public final class ValidadorSla {
    private static final double TOLERANCIA_HORAS = 1.0e-9;
    /** Margen preventivo antes de solicitar una replanificación. */
    public static final double MARGEN_PREVENTIVO_HORAS = 15.0 / 60.0;
    /** Umbral de atención urgente para pedidos comprometidos. */
    public static final double MARGEN_CRITICO_HORAS = 5.0 / 60.0;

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

    public static double holguraMinimaHoras(Ruta ruta) {
        return evaluar(ruta).holguraMinimaHoras();
    }

    /** Solo indica necesidad de prevención; una holgura pequeña no es incumplimiento. */
    public static boolean requierePrevencion(Ruta ruta) {
        Resultado resultado = evaluar(ruta);
        return resultado.pedidosTardios() > 0
                || resultado.holguraMinimaHoras() <= MARGEN_PREVENTIVO_HORAS;
    }

    public static boolean cumpleRutaOperativa(Ruta ruta) {
        return ruta != null && !ruta.isIntransitable() && !ruta.isFueraDeTurno()
                && cumplePlazos(ruta);
    }
}
