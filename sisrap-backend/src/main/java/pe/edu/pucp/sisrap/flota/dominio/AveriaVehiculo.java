package pe.edu.pucp.sisrap.flota.dominio;

import java.time.LocalDateTime;

public record AveriaVehiculo(
        long idIncidencia,
        String idVehiculo,
        TipoAveria tipoAveria,
        int ubicacionX,
        int ubicacionY,
        LocalDateTime fechaOcurrencia,
        LocalDateTime horaRetornoEstimada,
        boolean activa
) {
    /** La unidad está detenida en ese instante: ya ocurrió la avería y aún no llega su retorno. */
    public boolean vigenteEn(LocalDateTime instante) {
        return !fechaOcurrencia.isAfter(instante)
                && (horaRetornoEstimada == null || horaRetornoEstimada.isAfter(instante));
    }
}