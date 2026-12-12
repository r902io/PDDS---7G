package pe.edu.pucp.sisrap.simulacion.aplicacion;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;

import pe.edu.pucp.sisrap.planificador.dominio.modelo.ContextoPlanificacion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Ruta;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Solucion;
import pe.edu.pucp.sisrap.planificador.dominio.objetivo.FuncionObjetivo;

/**
 * Filtro de restricciones físicas/operativas. No elimina una ruta únicamente
 * porque la ETA de algún pedido rebase su plazo: esa desviación se conserva
 * como incumplimiento penalizado para que el optimizador pueda recuperar la
 * asignación y la simulación no descarte toda la ruta.
 */
public final class ProtectorPlazos {
    private ProtectorPlazos() { }

    public static Solucion proteger(ContextoPlanificacion contexto, Solucion solucion,
                                    FuncionObjetivo objetivo, long semilla) {
        objetivo.actualizarContexto(contexto);
        objetivo.calcular(solucion);

        // Si no hay restricciones físicas incumplidas, se conserva la solución
        // íntegra. Los retrasos ya están representados en la función objetivo.
        if (solucion.getValorV() == 0.0) return solucion;

        ArrayList<Ruta> rutas = new ArrayList<>(solucion.getRutas().stream()
                .filter(r -> !r.getSecuenciaPedidos().isEmpty()).toList());
        rutas.sort(Comparator
                .comparing((Ruta r) -> r.getSecuenciaPedidos().stream()
                        .map(p -> p.getFechaLimite())
                        .min(Comparator.naturalOrder()).orElseThrow())
                .thenComparing(Comparator.comparingInt(
                        (Ruta r) -> r.getSecuenciaPedidos().size()).reversed()));

        Solucion protegida = new Solucion();
        Set<String> vehiculosIncluidos = new HashSet<>();
        Set<Long> pedidosIncluidos = new HashSet<>();

        for (Ruta ruta : rutas) {
            String idVehiculo = ruta.getVehiculo().getIdVehiculo();
            if (vehiculosIncluidos.contains(idVehiculo)) continue;
            boolean duplicado = ruta.getSecuenciaPedidos().stream()
                    .anyMatch(p -> pedidosIncluidos.contains(p.getIdPedido()));
            if (duplicado) continue;

            Solucion candidata = protegida.copiar();
            candidata.getRutas().add(ruta.copiar());
            objetivo.calcular(candidata);

            // El comparador prioriza restricciones duras, número de fallos de
            // servicio, pedidos no asignados, retraso total y finalmente costo.
            if (candidata.getValorV() == 0.0
                    && objetivo.comparar(candidata, protegida) < 0) {
                protegida = candidata;
                vehiculosIncluidos.add(idVehiculo);
                ruta.getSecuenciaPedidos().forEach(p -> pedidosIncluidos.add(p.getIdPedido()));
            }
        }

        objetivo.calcular(protegida);
        return protegida;
    }
}
