package pe.edu.pucp.sisrap.simulacion.aplicacion;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pe.edu.pucp.sisrap.almacen.dominio.Almacen;
import pe.edu.pucp.sisrap.flota.dominio.Vehiculo;
import pe.edu.pucp.sisrap.planificador.dominio.construccion.ConstructorVoraz;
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
    private static final Logger LOG = LoggerFactory.getLogger(ProtectorPlazos.class);
    /** Presupuesto por defecto para conservar compatibilidad con los llamadores existentes. */
    private static final long PRESUPUESTO_COBERTURA_MS = 180L;

    private ProtectorPlazos() { }

    public static Solucion proteger(ContextoPlanificacion contexto, Solucion solucion,
                                    FuncionObjetivo objetivo, long semilla) {
        return proteger(contexto, solucion, objetivo, semilla, PRESUPUESTO_COBERTURA_MS);
    }

    /** Permite repartir un presupuesto adaptativo entre GA y cobertura determinista. */
    public static Solucion proteger(ContextoPlanificacion contexto, Solucion solucion,
                                    FuncionObjetivo objetivo, long semilla,
                                    long presupuestoCoberturaMs) {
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

        // El GA trabaja con un presupuesto deliberadamente corto para no frenar
        // el reloj. Esta segunda pasada determinista intenta completar la cobertura
        // puntual con vehículos que aún no fueron utilizados, sin relajar el SLA.
        protegida = completarCoberturaPuntual(contexto, protegida, objetivo,
                Math.max(20L, Math.min(400L, presupuestoCoberturaMs)));
        objetivo.calcular(protegida);
        return protegida;
    }

    private static Solucion completarCoberturaPuntual(
            ContextoPlanificacion contexto, Solucion base, FuncionObjetivo objetivo,
            long presupuestoCoberturaMs) {
        Set<Long> pedidosCubiertos = new HashSet<>();
        Set<String> vehiculosUsados = new HashSet<>();
        Map<String, Integer> consumoPorAlmacen = new HashMap<>();
        for (Ruta ruta : base.getRutas()) {
            vehiculosUsados.add(ruta.getVehiculo().getIdVehiculo());
            consumoPorAlmacen.merge(ruta.getAlmacenOrigen().getIdAlmacen(),
                    ruta.cargaTotal(), Integer::sum);
            ruta.getSecuenciaPedidos().forEach(p -> pedidosCubiertos.add(p.getIdPedido()));
        }

        List<Pedido> pendientes = contexto.getPedidos().stream()
                .filter(p -> !pedidosCubiertos.contains(p.getIdPedido()))
                .sorted(Comparator.comparing(Pedido::getFechaLimite)
                        .thenComparing(Pedido::getIdPedido))
                .toList();
        if (pendientes.isEmpty()) return base;

        List<Vehiculo> libres = contexto.getVehiculos().stream()
                .filter(Vehiculo::isDisponible)
                .filter(v -> !vehiculosUsados.contains(v.getIdVehiculo()))
                .toList();
        if (libres.isEmpty()) {
            LOG.warn("SLA_COBERTURA_DIAGNOSTICO hora={} pedidos_pendientes={} vehiculos_libres=0",
                    contexto.instante(), pendientes.size());
            return base;
        }

        // Reserva primero el stock ya comprometido en las rutas aceptadas por el GA.
        List<Almacen> almacenesRestantes = contexto.getAlmacenes().stream().map(a -> {
            if (a.getCapacidadMaxima() == null) return a;
            int stock = a.getStockActual() == null ? 0 : a.getStockActual();
            int restante = Math.max(0, stock - consumoPorAlmacen.getOrDefault(a.getIdAlmacen(), 0));
            return new Almacen(a.getIdAlmacen(), a.getUbicacion(), a.getCapacidadMaxima(), restante);
        }).toList();

        ContextoPlanificacion contextoCobertura = new ContextoPlanificacion(
                pendientes, libres, almacenesRestantes, contexto.instante(), contexto.reglas(),
                contexto.nodosBloqueados(), contexto.respetarPosicionVehiculo(),
                contexto.calendarioBloqueos(), contexto.disponibleHasta());

        List<Ruta> rutasAdicionales = ConstructorVoraz.crearRutasVacias(contextoCobertura);
        List<Pedido> noAsignados = new ArrayList<>();
        long finBusqueda = System.nanoTime() + presupuestoCoberturaMs * 1_000_000L;
        ConstructorVoraz.insertarPedidos(
                rutasAdicionales,
                ConstructorVoraz.ordenarPorUrgencia(contextoCobertura),
                noAsignados,
                true,
                finBusqueda);

        List<Ruta> nuevas = rutasAdicionales.stream()
                .filter(r -> !r.getSecuenciaPedidos().isEmpty())
                .filter(ValidadorSla::cumpleRutaOperativa)
                .toList();
        int pedidosNuevos = nuevas.stream().mapToInt(r -> r.getSecuenciaPedidos().size()).sum();
        Set<Long> idsNuevos = new HashSet<>();
        nuevas.forEach(r -> r.getSecuenciaPedidos().forEach(p -> idsNuevos.add(p.getIdPedido())));
        List<Pedido> sinCubrir = pendientes.stream()
                .filter(p -> !idsNuevos.contains(p.getIdPedido()))
                .toList();
        boolean presupuestoAgotado = System.nanoTime() >= finBusqueda;
        if (nuevas.isEmpty()) {
            registrarDiagnosticoCobertura(contextoCobertura, pendientes, libres,
                    almacenesRestantes, 0, presupuestoAgotado);
            return base;
        }

        Solucion candidata = base.copiar();
        candidata.getRutas().addAll(nuevas);
        objetivo.actualizarContexto(contexto);
        objetivo.calcular(candidata);

        // No permitir que la pasada de cobertura introduzca duplicados, falta de
        // stock, incumplimientos, rutas fuera de turno ni pedidos tardíos.
        if (candidata.getValorV() != 0.0 || candidata.getPedidosTardios() != 0
                || objetivo.comparar(candidata, base) >= 0) {
            registrarDiagnosticoCobertura(contextoCobertura, pendientes, libres,
                    almacenesRestantes, 0, presupuestoAgotado);
            return base;
        }

        registrarDiagnosticoCobertura(contextoCobertura, sinCubrir, libres,
                almacenesRestantes, pedidosNuevos, presupuestoAgotado);
        return candidata;
    }

    /**
     * Clasifica los pedidos que quedaron sin cubrir con una cota optimista.
     * La cota ignora bloqueos y desvíos: si aun así es negativa para toda la
     * flota disponible, ningún planificador puede prometer una entrega puntual.
     */
    private static void registrarDiagnosticoCobertura(
            ContextoPlanificacion contexto,
            List<Pedido> pedidos,
            List<Vehiculo> vehiculos,
            List<Almacen> almacenes,
            int pedidosAsignadosExtra,
            boolean presupuestoAgotado) {
        int sinCapacidad = 0;
        int sinStock = 0;
        int sinPlazoOptimista = 0;
        int conOportunidadOptimista = 0;

        for (Pedido pedido : pedidos) {
            boolean capacidad = false;
            boolean stock = false;
            double mejorHolgura = Double.NEGATIVE_INFINITY;
            for (Vehiculo vehiculo : vehiculos) {
                if (vehiculo.getCapacidadPaquetes() < pedido.getCantidadQq()) continue;
                capacidad = true;
                double holgura = ConstructorVoraz.holguraOptimista(
                        pedido, vehiculo, almacenes, contexto.instante(), contexto.reglas());
                if (Double.isFinite(holgura)) {
                    stock = true;
                    mejorHolgura = Math.max(mejorHolgura, holgura);
                }
            }
            if (!capacidad) {
                sinCapacidad++;
            } else if (!stock) {
                sinStock++;
            } else if (mejorHolgura < 0.0) {
                sinPlazoOptimista++;
            } else {
                conOportunidadOptimista++;
            }
        }

        LOG.warn("SLA_COBERTURA_DIAGNOSTICO hora={} pedidos_evaluados={} vehiculos_libres={} "
                        + "pedidos_asignados_extra={} sin_capacidad={} sin_stock={} "
                        + "imposibles_por_plazo_aun_con_ruta_optimista={} "
                        + "con_factibilidad_optimista_no_encontrada={} presupuesto_agotado={}",
                contexto.instante(), pedidos.size(), vehiculos.size(), pedidosAsignadosExtra,
                sinCapacidad, sinStock, sinPlazoOptimista,
                conOportunidadOptimista, presupuestoAgotado);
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
