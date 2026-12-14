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
 * Última barrera antes del despacho. Conserva rutas físicamente válidas,
 * incluso si su ETA será tardía: el pedido más próximo a vencer debe salir
 * igualmente y quedar registrado con su incumplimiento real.
 */
public final class ProtectorPlazos {
    private static final Logger LOG = LoggerFactory.getLogger(ProtectorPlazos.class);
    /** Presupuesto acotado para aprovechar vehículos que el GA no alcanzó a explorar. */
    private static final long PRESUPUESTO_COBERTURA_NS = 120_000_000L;
    private static final int MAX_PEDIDOS_DIAGNOSTICO = 80;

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

        // Validación incremental O(rutas + pedidos). La versión anterior copiaba
        // y recalculaba la solución completa por cada ruta, elevando el costo a
        // O(rutas² * pedidos), especialmente caro con flotas de 144 unidades.
        Map<String, Vehiculo> vehiculosContexto = new HashMap<>();
        contexto.getVehiculos().forEach(v -> vehiculosContexto.put(v.getIdVehiculo(), v));
        Map<String, Almacen> almacenesContexto = new HashMap<>();
        contexto.getAlmacenes().forEach(a -> almacenesContexto.put(a.getIdAlmacen(), a));
        Set<Long> universoPedidos = new HashSet<>();
        contexto.getPedidos().forEach(p -> universoPedidos.add(p.getIdPedido()));

        Solucion protegida = new Solucion();
        Set<String> vehiculosIncluidos = new HashSet<>();
        Set<Long> pedidosIncluidos = new HashSet<>();
        Map<String, Integer> consumoPorAlmacen = new HashMap<>();

        for (Ruta original : rutas) {
            Ruta ruta = normalizar(original, contexto);
            String idVehiculo = ruta.getVehiculo().getIdVehiculo();
            Vehiculo vehiculo = vehiculosContexto.get(idVehiculo);
            if (vehiculo == null || !vehiculo.isDisponible()
                    || !ruta.getVehiculo().isDisponible()
                    || ruta.isIntransitable() || ruta.isFueraDeTurno()
                    || ruta.cargaTotal() > vehiculo.getCapacidadPaquetes()
                    || vehiculosIncluidos.contains(idVehiculo)) {
                continue;
            }

            String idAlmacen = ruta.getAlmacenOrigen() == null
                    ? null : ruta.getAlmacenOrigen().getIdAlmacen();
            Almacen almacen = idAlmacen == null ? null : almacenesContexto.get(idAlmacen);
            if (almacen == null) continue;

            int consumoPrevio = consumoPorAlmacen.getOrDefault(idAlmacen, 0);
            if (almacen.getCapacidadMaxima() != null) {
                Integer stock = almacen.getStockActual();
                if (stock == null || stock < 0 || stock > almacen.getCapacidadMaxima()
                        || consumoPrevio + ruta.cargaTotal() > stock) {
                    continue;
                }
            }

            boolean contienePedidoInvalido = ruta.getSecuenciaPedidos().stream()
                    .anyMatch(p -> !universoPedidos.contains(p.getIdPedido())
                            || pedidosIncluidos.contains(p.getIdPedido()));
            if (contienePedidoInvalido) continue;

            protegida.getRutas().add(ruta);
            vehiculosIncluidos.add(idVehiculo);
            ruta.getSecuenciaPedidos().forEach(p -> pedidosIncluidos.add(p.getIdPedido()));
            consumoPorAlmacen.merge(idAlmacen, ruta.cargaTotal(), Integer::sum);
        }

        objetivo.calcular(protegida);
        protegida = completarCoberturaPedidos(contexto, protegida, objetivo);
        protegida.getRutas().sort(Comparator
                .comparing((Ruta r) -> r.getSecuenciaPedidos().stream()
                        .map(Pedido::getFechaLimite)
                        .min(Comparator.naturalOrder())
                        .orElse(java.time.LocalDateTime.MAX))
                .thenComparingDouble(Ruta::getCostoTotal));
        objetivo.calcular(protegida);
        return protegida;
    }

    private static Solucion completarCoberturaPedidos(
            ContextoPlanificacion contexto, Solucion base, FuncionObjetivo objetivo) {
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
        long finBusqueda = System.nanoTime() + PRESUPUESTO_COBERTURA_NS;
        ConstructorVoraz.insertarPedidos(
                rutasAdicionales,
                ConstructorVoraz.ordenarPorUrgencia(contextoCobertura),
                noAsignados,
                false,
                finBusqueda);

        List<Ruta> nuevas = rutasAdicionales.stream()
                .filter(r -> !r.getSecuenciaPedidos().isEmpty())
                .filter(ValidadorSla::fisicamenteViable)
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

        // No permitir duplicados, falta de stock ni restricciones físicas.
        // Las entregas tardías siguen siendo despachables y se contabilizan.
        if (candidata.getValorV() != 0.0 || objetivo.comparar(candidata, base) >= 0) {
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
     * Distingue falta de capacidad/stock, plazo muy ajustado y limitación de búsqueda.
     * La clasificación es diagnóstica: no bloquea el despacho tardío.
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
        List<Pedido> muestra = pedidos.stream()
                .sorted(Comparator.comparing(Pedido::getFechaLimite)
                        .thenComparing(Pedido::getFechaLlegada)
                        .thenComparing(Pedido::getIdPedido))
                .limit(MAX_PEDIDOS_DIAGNOSTICO)
                .toList();

        for (Pedido pedido : muestra) {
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
                contexto.instante(), muestra.size(), vehiculos.size(), pedidosAsignadosExtra,
                sinCapacidad, sinStock, sinPlazoOptimista,
                conOportunidadOptimista, presupuestoAgotado);
        if (pedidos.size() > muestra.size()) {
            LOG.info("SLA_COBERTURA_DIAGNOSTICO_MUESTREO hora={} pedidos_total={} pedidos_evaluados={} "
                            + "pedidos_diferidos={}", contexto.instante(), pedidos.size(),
                    muestra.size(), pedidos.size() - muestra.size());
        }
    }

    private static Ruta normalizar(Ruta original, ContextoPlanificacion contexto) {
        Ruta ruta = original.copiar();
        ruta.setNodosBloqueados(contexto.nodosBloqueados());
        ruta.setCalendarioBloqueos(contexto.calendarioBloqueos());
        ruta.setDisponibleHasta(contexto.disponibleHasta().get(ruta.getVehiculo().getIdVehiculo()));
        ruta.recalcular();
        return ruta;
    }

}
