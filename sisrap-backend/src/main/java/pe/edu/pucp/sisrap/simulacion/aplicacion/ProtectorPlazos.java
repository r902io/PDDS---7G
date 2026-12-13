package pe.edu.pucp.sisrap.simulacion.aplicacion;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;

import pe.edu.pucp.sisrap.planificador.dominio.modelo.ContextoPlanificacion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Ruta;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Solucion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ValidadorSla;
import pe.edu.pucp.sisrap.planificador.dominio.objetivo.FuncionObjetivo;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;

/**
 * Última barrera antes del despacho normal. Solo conserva rutas físicamente
 * válidas y puntuales. Si una ruta contiene una inserción tardía, intenta
 * rescatar el subconjunto puntual de pedidos antes de descartarla completa.
 */
public final class ProtectorPlazos {
    private ProtectorPlazos() { }

    public static Solucion proteger(ContextoPlanificacion contexto, Solucion solucion,
                                    FuncionObjetivo objetivo, long semilla) {
        objetivo.actualizarContexto(contexto);

        ArrayList<Ruta> rutas = new ArrayList<>(solucion.getRutas().stream()
                .filter(r -> !r.getSecuenciaPedidos().isEmpty()).toList());
        rutas.sort(Comparator
                .comparing((Ruta r) -> r.getSecuenciaPedidos().stream()
                        .map(Pedido::getFechaLimite)
                        .min(Comparator.naturalOrder()).orElseThrow())
                .thenComparing(Comparator.comparingInt(
                        (Ruta r) -> r.getSecuenciaPedidos().size()).reversed())
                .thenComparingDouble(Ruta::getCostoTotal));

        Solucion protegida = new Solucion();
        objetivo.calcular(protegida);

        Set<String> vehiculosIncluidos = new HashSet<>();
        Set<Long> pedidosIncluidos = new HashSet<>();
        for (Ruta original : rutas) {
            Ruta ruta = normalizar(original, contexto);
            if (!ruta.getVehiculo().isDisponible() || ruta.isIntransitable()
                    || ruta.isFueraDeTurno()) continue;

            if (!ValidadorSla.cumplePlazos(ruta)) {
                ruta = rescatarSubconjuntoPuntual(ruta, contexto);
            }
            if (ruta == null || ruta.getSecuenciaPedidos().isEmpty()) continue;

            String idVehiculo = ruta.getVehiculo().getIdVehiculo();
            if (vehiculosIncluidos.contains(idVehiculo)) continue;
            boolean duplicado = ruta.getSecuenciaPedidos().stream()
                    .anyMatch(p -> pedidosIncluidos.contains(p.getIdPedido()));
            if (duplicado) continue;

            Solucion candidata = protegida.copiar();
            candidata.getRutas().add(ruta);
            objetivo.calcular(candidata);

            // El agregado también comprueba stock, unicidad de vehículos/pedidos,
            // disponibilidad y ausencia de incumplimientos SLA.
            if (candidata.getValorV() == 0.0
                    && candidata.getPedidosTardios() == 0
                    && objetivo.comparar(candidata, protegida) < 0) {
                protegida = candidata;
                vehiculosIncluidos.add(idVehiculo);
                ruta.getSecuenciaPedidos().forEach(p -> pedidosIncluidos.add(p.getIdPedido()));
            }
        }

        objetivo.calcular(protegida);
        return protegida;
    }

    private static Ruta normalizar(Ruta original, ContextoPlanificacion contexto) {
        Ruta ruta = original.copiar();
        ruta.setNodosBloqueados(contexto.nodosBloqueados());
        ruta.setCalendarioBloqueos(contexto.calendarioBloqueos());
        ruta.setDisponibleHasta(contexto.disponibleHasta().get(ruta.getVehiculo().getIdVehiculo()));
        ruta.recalcular();
        return ruta;
    }

    /**
     * Cuando la ruta completa no es puntual, intenta conservar pedidos factibles
     * en la misma unidad. Cada inserción prueba todas las posiciones y nunca
     * deteriora el SLA de los pedidos ya aceptados en esa ruta.
     */
    private static Ruta rescatarSubconjuntoPuntual(Ruta rutaOriginal,
                                                   ContextoPlanificacion contexto) {
        if (!rutaOriginal.getVehiculo().isDisponible()) return null;

        var pedidos = new ArrayList<>(rutaOriginal.getSecuenciaPedidos());
        pedidos.sort(Comparator.comparing(Pedido::getFechaLimite)
                .thenComparing(Pedido::getIdPedido));

        Ruta base = rutaOriginal.copiar();
        base.getSecuenciaPedidos().clear();
        base.setNodosBloqueados(contexto.nodosBloqueados());
        base.setCalendarioBloqueos(contexto.calendarioBloqueos());
        base.setDisponibleHasta(contexto.disponibleHasta().get(base.getVehiculo().getIdVehiculo()));
        base.recalcular();

        for (Pedido pedido : pedidos) {
            if (base.cargaTotal() + pedido.getCantidadQq()
                    > base.getVehiculo().getCapacidadPaquetes()) continue;

            Ruta mejor = null;
            double menorIncrementoCosto = Double.POSITIVE_INFINITY;
            double mayorHolgura = Double.NEGATIVE_INFINITY;
            for (int posicion = 0; posicion <= base.getSecuenciaPedidos().size(); posicion++) {
                Ruta candidata = base.copiar();
                candidata.getSecuenciaPedidos().add(posicion, pedido);
                candidata.recalcular();
                if (candidata.isIntransitable() || candidata.isFueraDeTurno()
                        || !ValidadorSla.cumplePlazos(candidata)) continue;

                double incrementoCosto = candidata.getCostoTotal() - base.getCostoTotal();
                double holgura = ValidadorSla.evaluar(candidata).holguraMinimaHoras();
                if (mejor == null || incrementoCosto < menorIncrementoCosto - 1e-6
                        || (Math.abs(incrementoCosto - menorIncrementoCosto) <= 1e-6
                            && holgura > mayorHolgura)) {
                    mejor = candidata;
                    menorIncrementoCosto = incrementoCosto;
                    mayorHolgura = holgura;
                }
            }
            if (mejor != null) base = mejor;
        }
        return base.getSecuenciaPedidos().isEmpty() ? null : base;
    }
}
