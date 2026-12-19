package pe.edu.pucp.sisrap.simulacion.aplicacion;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import pe.edu.pucp.sisrap.pedido.dominio.Pedido;

/**
 * Selecciona la demanda real vigente que debe evaluar el planificador en
 * Operaciones Día a Día. No inventa lotes, no reserva vehículos y no decide
 * despachos: ordena pedidos registrados para que el optimizador determine las
 * asignaciones factibles según capacidades, costos, rutas y compromisos de SLA.
 */
public final class PoliticaDespachoOperativo {

    private static final Comparator<Pedido> ORDEN = Comparator
            .comparing(Pedido::getFechaLimite)
            .thenComparing(Pedido::getFechaLlegada)
            .thenComparing(Pedido::getIdPedido);

    private PoliticaDespachoOperativo() { }

    /**
     * Incluye toda la demanda real vigente registrada en Operaciones Día a Día.
     * La prioridad determina el orden de evaluación, no si un pedido entra o no
     * al planificador. El despacho físico queda sujeto a factibilidad, capacidad,
     * inventario, rutas y cumplimiento de SLA.
     */
    public static List<Pedido> seleccionar(List<Pedido> pendientes) {
        if (pendientes == null || pendientes.isEmpty()) return List.of();

        Map<Long, Pedido> seleccionados = new LinkedHashMap<>();
        pendientes.stream()
                .filter(p -> p != null && p.getCantidadQq() > 0)
                .sorted(ORDEN)
                .forEach(p -> seleccionados.putIfAbsent(p.getIdPedido(), p));

        return seleccionados.values().stream().sorted(ORDEN).toList();
    }
}
