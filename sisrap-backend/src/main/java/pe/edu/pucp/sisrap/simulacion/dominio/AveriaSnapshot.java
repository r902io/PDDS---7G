package pe.edu.pucp.sisrap.simulacion.dominio;

import java.time.LocalDateTime;

import pe.edu.pucp.sisrap.flota.dominio.TipoAveria;

/**
 * Avería vigente de una unidad, con los momentos que definen las reglas del escenario.
 *
 * @param finInmovilizacion hasta cuándo se queda en el lugar; después sigue su ruta
 *                          (tipo 1) o pasa al taller del almacén central (tipos 2 y 3)
 * @param enTaller          ya dejó el lugar y espera su retorno en el central
 * @param x                 lugar de la avería, aunque la unidad ya esté en el taller
 */
public record AveriaSnapshot(
        TipoAveria tipo,
        LocalDateTime fechaOcurrencia,
        LocalDateTime finInmovilizacion,
        LocalDateTime horaRetornoEstimada,
        boolean enTaller,
        int x,
        int y) {
}
