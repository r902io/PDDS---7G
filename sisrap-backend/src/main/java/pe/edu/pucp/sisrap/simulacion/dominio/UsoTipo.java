package pe.edu.pucp.sisrap.simulacion.dominio;

/**
 * Trabajo realizado por las unidades de un tipo durante la corrida.
 *
 * @param unidadesUsadas unidades que se movieron al menos una vez
 */
public record UsoTipo(String tipo, int cantidadTotal, int unidadesUsadas,
                      double distanciaKm, double costoSoles) { }
