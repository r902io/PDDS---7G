package pe.edu.pucp.sisrap.parametros.dominio;

/**
 * Holgura que debe quedar entre la entrega prevista y el plazo para elegir una
 * unidad por su costo. Deja lugar a bloqueos y averías que todavía no se conocen.
 *
 * @param margenMinimoHoras horas libres como mínimo, sea cual sea el plazo
 * @param fraccionPlazo parte del plazo del pedido que debe quedar libre
 */
public record MargenSeguridad(double margenMinimoHoras, double fraccionPlazo) {

    /** Sin margen: basta con llegar a tiempo. Es lo que usa la experimentación. */
    public static final MargenSeguridad NINGUNO = new MargenSeguridad(0, 0);

    public static MargenSeguridad predeterminado() {
        return new MargenSeguridad(1.0, 0.25);
    }

    /** Holgura exigida a un pedido con ese plazo. */
    public double exigidoPara(double horasLimite) {
        return Math.max(margenMinimoHoras, fraccionPlazo * horasLimite);
    }

    public void validar() {
        if (!enRango(margenMinimoHoras, 24) || !enRango(fraccionPlazo, 0.9)) {
            throw new IllegalArgumentException(
                    "Margen de seguridad fuera de rango: de 0 a 24 horas y de 0 a 90 % del plazo");
        }
    }

    private static boolean enRango(double valor, double maximo) {
        return Double.isFinite(valor) && valor >= 0 && valor <= maximo;
    }
}
