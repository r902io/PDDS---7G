package pe.edu.pucp.sisrap.planificador.dominio.modelo;

/**
 * Validador único del compromiso de entrega. La ETA se calcula en Ruta y
 * respeta la regla configurada de medir el SLA al arribo o al fin de atención.
 * Un plazo incumplido nunca se convierte en una asignación normal válida.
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
            double holgura = holgura(ruta, i);
            if (!Double.isFinite(holgura)) {
                tardios++;
                retrasoTotal += 1_000_000.0;
                holguraMinima = Double.NEGATIVE_INFINITY;
                continue;
            }
            double demora = Math.max(0.0, -holgura);
            if (holgura < -TOLERANCIA_HORAS) {
                tardios++;
                retrasoTotal += demora;
            }
            holguraMinima = Math.min(holguraMinima, holgura);
        }
        return new Resultado(tardios, retrasoTotal, holguraMinima);
    }

    /** Horas entre el cumplimiento previsto del pedido y su plazo; negativa si llega tarde. */
    private static double holgura(Ruta ruta, int indice) {
        double horaLimite = java.time.Duration.between(
                ruta.getInicio(), ruta.getSecuenciaPedidos().get(indice).getFechaLimite()).toNanos()
                / 3_600_000_000_000.0;
        return horaLimite - ruta.horaCumplimientoSlaDe(indice);
    }

    /**
     * Horas que le faltan a la ruta para que cada entrega conserve el margen de
     * seguridad de las reglas; 0 si todas lo cumplen. Solo ordena opciones que ya
     * son puntuales: una unidad barata se elige si no gasta este margen.
     */
    public static double deficitMargen(Ruta ruta) {
        var margen = ruta.getReglas().margen();
        double deficit = 0.0;
        for (int i = 0; i < ruta.getSecuenciaPedidos().size(); i++) {
            double exigido = margen.exigidoPara(ruta.getSecuenciaPedidos().get(i).getHorasLimite());
            if (exigido <= 0) continue;
            double falta = exigido - holgura(ruta, i);
            if (falta > TOLERANCIA_HORAS) deficit += Math.min(falta, 1_000_000.0);
        }
        return deficit;
    }

    /** Cuánto margen gasta una inserción respecto de la ruta original; 0 si no gasta nada. */
    public static double deficitIncremental(double deficitBase, Ruta candidata) {
        double incremento = deficitMargen(candidata) - deficitBase;
        return incremento > TOLERANCIA_HORAS ? incremento : 0.0;
    }

    public static boolean cumplePlazos(Ruta ruta) {
        return evaluar(ruta).cumpleTodos();
    }

    public static boolean cumpleRutaOperativa(Ruta ruta) {
        return ruta != null && !ruta.isIntransitable() && !ruta.isFueraDeTurno()
                && cumplePlazos(ruta);
    }
}
