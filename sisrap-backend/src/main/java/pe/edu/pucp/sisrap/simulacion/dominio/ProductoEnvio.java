package pe.edu.pucp.sisrap.simulacion.dominio;

import java.time.LocalDateTime;

import pe.edu.pucp.sisrap.simulacion.dominio.EnvioSimulacion.EstadoAsignacion;

/**
 * Un paquete de un pedido.
 *
 * @param idProducto identificador estable con formato idPedido-n
 * @param idVehiculo unidad que lo lleva o lo entregó; null si todavía no tiene
 * @param horaLlegada llegada al cliente, real o estimada según {@code llegadaReal}
 * @param horaEntrega hora real de entrega; null si todavía no se entrega
 */
public record ProductoEnvio(
        String idProducto,
        long idPedido,
        String idCliente,
        String idVehiculo,
        EstadoAsignacion estado,
        PuntoSimulacion destino,
        LocalDateTime horaLlegada,
        boolean llegadaReal,
        LocalDateTime horaEntrega,
        LocalDateTime fechaLimite) { }
