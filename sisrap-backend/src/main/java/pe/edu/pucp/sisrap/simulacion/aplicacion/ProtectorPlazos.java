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
 * Última barrera antes del despacho. Solo conserva rutas físicamente válidas
 * y puntuales. Si no hay alternativa puntual, mantiene el pedido pendiente para
 * reintento/diagnóstico; los pedidos ya vencidos se atienden por el flujo separado
 * de recuperación y nunca se presentan como cumplimiento SLA.
 */
public final class ProtectorPlazos {
    private static final Logger LOG = LoggerFactory.getLogger(ProtectorPlazos.class);
    /** Presupuesto acotado para aprovechar vehículos que el GA no alcanzó a explorar. */
    private static final long PRESUPUESTO_COBERTURA_NS = 120_000_000L;
    private static final int MAX_PEDIDOS_DIAGNOSTICO = 80;
    private static final double EPSILON = 1e-8;
    private static final long PRESUPUESTO_REUTILIZACION_NS = 45_000_000L;

    private record OpcionRuta(int indice, Ruta ruta, int tardios,
                              double retrasoHoras, double incrementoCosto,
                              double incrementoDistanciaKm, boolean nuevaParadaCliente,
                              double ocupacion, double duracion) { }

    private ProtectorPlazos() { }

    public static Solucion proteger(ContextoPlanificacion contexto, Solucion solucion,
                                    FuncionObjetivo objetivo, long semilla) {
        return proteger(contexto, solucion, objetivo, semilla, Map.of());
    }

    /** Variante que incorpora stock ya reservado por rutas que siguen en ejecución. */
    public static Solucion proteger(ContextoPlanificacion contexto, Solucion solucion,
                                    FuncionObjetivo objetivo, long semilla,
                                    Map<String, Integer> reservasStock) {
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
                    || !ValidadorSla.cumplePlazos(ruta)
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
        protegida = completarCoberturaPedidos(contexto, protegida, objetivo,
                reservasStock == null ? Map.of() : Map.copyOf(reservasStock));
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
            ContextoPlanificacion contexto, Solucion base, FuncionObjetivo objetivo,
            Map<String, Integer> reservasStock) {
        long finBusqueda = System.nanoTime() + PRESUPUESTO_COBERTURA_NS;

        // Antes de activar otro vehículo, aprovechar la capacidad residual de las
        // rutas que el GA ya seleccionó. El pedido solo se incorpora cuando la
        // ruta completa sigue siendo físicamente viable y no empeora su SLA.
        long finReutilizacion = Math.min(finBusqueda,
                System.nanoTime() + PRESUPUESTO_REUTILIZACION_NS);
        base = insertarPendientesEnRutasExistentes(
                contexto, base, objetivo, reservasStock, finReutilizacion);
        objetivo.actualizarContexto(contexto);
        objetivo.calcular(base);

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
            int comprometido = consumoPorAlmacen.getOrDefault(a.getIdAlmacen(), 0)
                    + reservasStock.getOrDefault(a.getIdAlmacen(), 0);
            int restante = Math.max(0, stock - comprometido);
            return new Almacen(a.getIdAlmacen(), a.getUbicacion(), a.getCapacidadMaxima(), restante);
        }).toList();

        ContextoPlanificacion contextoCobertura = new ContextoPlanificacion(
                pendientes, libres, almacenesRestantes, contexto.instante(), contexto.reglas(),
                contexto.nodosBloqueados(), contexto.respetarPosicionVehiculo(),
                contexto.calendarioBloqueos(), contexto.disponibleHasta());

        List<Ruta> rutasAdicionales = ConstructorVoraz.crearRutasVacias(contextoCobertura);
        List<Pedido> noAsignados = new ArrayList<>();
        ConstructorVoraz.insertarPedidos(
                rutasAdicionales,
                ConstructorVoraz.ordenarPorUrgencia(contextoCobertura),
                noAsignados,
                true,
                finBusqueda);

        List<Ruta> nuevas = rutasAdicionales.stream()
                .filter(r -> !r.getSecuenciaPedidos().isEmpty())
                .filter(ValidadorSla::fisicamenteViable)
                .filter(ValidadorSla::cumplePlazos)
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

        // No permitir duplicados, falta de stock, restricciones físicas ni SLA tardíos.
        boolean incumpleSla = candidata.getRutas().stream()
                .anyMatch(r -> !ValidadorSla.cumplePlazos(r));
        if (candidata.getValorV() != 0.0 || incumpleSla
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
     * Intenta insertar pendientes en rutas ya abiertas antes de crear despachos
     * adicionales. Se prueban todas las posiciones de visita y se conserva la
     * alternativa de menor costo marginal que no empeore los plazos existentes.
     */
    private static Solucion insertarPendientesEnRutasExistentes(
            ContextoPlanificacion contexto, Solucion base, FuncionObjetivo objetivo,
            Map<String, Integer> reservasStock, long finBusqueda) {
        Solucion actual = base.copiar();
        Set<Long> cubiertos = new HashSet<>();
        for (Ruta ruta : actual.getRutas()) {
            ruta.getSecuenciaPedidos().forEach(p -> cubiertos.add(p.getIdPedido()));
        }
        List<Pedido> pendientes = contexto.getPedidos().stream()
                .filter(p -> !cubiertos.contains(p.getIdPedido()))
                .sorted(Comparator.comparing(Pedido::getFechaLimite)
                        .thenComparing(Pedido::getFechaLlegada)
                        .thenComparing(Pedido::getIdPedido))
                .toList();

        for (Pedido pedido : pendientes) {
            if (System.nanoTime() >= finBusqueda) break;
            OpcionRuta mejor = null;

            List<Integer> destinos = new ArrayList<>();
            for (int i = 0; i < actual.getRutas().size(); i++) {
                Ruta ruta = actual.getRutas().get(i);
                if (ruta.getSecuenciaPedidos().isEmpty()
                        || !ruta.getVehiculo().isDisponible()
                        || ruta.cargaTotal() + pedido.getCantidadQq()
                            > ruta.getVehiculo().getCapacidadPaquetes()) continue;
                destinos.add(i);
            }
            // Ordenar la búsqueda por desvío marginal aproximado. El presupuesto
            // de cobertura es acotado: evaluar primero las rutas geográficamente
            // compatibles permite encontrar una inserción barata antes de agotar
            // tiempo en vehículos llenos o que están en otra zona.
            destinos.sort(Comparator
                    .comparingDouble((Integer i) -> estimarCostoMarginalNodos(
                            actual.getRutas().get(i), pedido))
                    .thenComparingDouble(i -> actual.getRutas().get(i).getCostoTotal())
                    .thenComparingDouble(i -> (double) (actual.getRutas().get(i).getVehiculo()
                            .getCapacidadPaquetes() - actual.getRutas().get(i).cargaTotal()
                            - pedido.getCantidadQq()) / Math.max(1,
                            actual.getRutas().get(i).getVehiculo().getCapacidadPaquetes())));

            for (int indice : destinos) {
                if (System.nanoTime() >= finBusqueda) break;
                Ruta original = actual.getRutas().get(indice);
                Almacen origen = original.getAlmacenOrigen();
                if (!stockDisponible(actual, indice, original, origen, reservasStock)) continue;
                ValidadorSla.Resultado slaBase = ValidadorSla.evaluar(original);

                for (int posicion = 0; posicion <= original.getSecuenciaPedidos().size(); posicion++) {
                    if (System.nanoTime() >= finBusqueda) break;
                    Ruta candidata = original.copiar();
                    candidata.setNodosBloqueados(contexto.nodosBloqueados());
                    candidata.setCalendarioBloqueos(contexto.calendarioBloqueos());
                    candidata.setDisponibleHasta(contexto.disponibleHasta()
                            .get(candidata.getVehiculo().getIdVehiculo()));
                    candidata.getSecuenciaPedidos().add(posicion, pedido);
                    candidata.recalcular();
                    if (!ValidadorSla.fisicamenteViable(candidata)
                            || !ValidadorSla.cumplePlazos(candidata)
                            || !stockDisponible(actual, indice, candidata, origen, reservasStock)) {
                        continue;
                    }

                    ValidadorSla.Resultado sla = ValidadorSla.evaluar(candidata);
                    if (sla.pedidosTardios() > slaBase.pedidosTardios()
                            || sla.retrasoTotalHoras() > slaBase.retrasoTotalHoras() + EPSILON) {
                        continue;
                    }

                    double incrementoCosto = candidata.getCostoTotal() - original.getCostoTotal();
                    double ocupacion = (double) candidata.cargaTotal()
                            / Math.max(1, candidata.getVehiculo().getCapacidadPaquetes());
                    double incrementoDistanciaKm = candidata.getDistanciaTotalKm()
                            - original.getDistanciaTotalKm();
                    boolean nuevaParadaCliente = !ConstructorVoraz.yaVisitaParada(original, pedido);
                    OpcionRuta opcion = new OpcionRuta(indice, candidata,
                            sla.pedidosTardios(), sla.retrasoTotalHoras(),
                            incrementoCosto, incrementoDistanciaKm, nuevaParadaCliente,
                            ocupacion, candidata.getTiempoTotalHoras());
                    if (mejor == null || compararOpciones(opcion, mejor,
                            contexto.respetarPosicionVehiculo()) < 0) mejor = opcion;
                }
            }

            if (mejor != null) {
                actual.getRutas().set(mejor.indice(), mejor.ruta());
                objetivo.actualizarContexto(contexto);
                objetivo.calcular(actual);
            }
        }
        return actual;
    }

    /** Estimación Manhattan del costo extra de insertar un cliente en una ruta activa. */
    private static double estimarCostoMarginalNodos(Ruta ruta, Pedido pedido) {
        if (ruta == null || pedido == null || ruta.getSecuenciaPedidos().isEmpty()) {
            return Double.POSITIVE_INFINITY;
        }
        var destino = pedido.getUbicacion();
        var anterior = ruta.getAlmacenOrigen().getUbicacion();
        double mejor = Double.POSITIVE_INFINITY;
        List<Pedido> secuencia = ruta.getSecuenciaPedidos();
        for (int i = 0; i <= secuencia.size(); i++) {
            var siguiente = i < secuencia.size()
                    ? secuencia.get(i).getUbicacion()
                    : ruta.getAlmacenRetorno().getUbicacion();
            double delta = anterior.distanciaManhattan(destino)
                    + destino.distanciaManhattan(siguiente)
                    - anterior.distanciaManhattan(siguiente);
            mejor = Math.min(mejor, Math.max(0.0, delta));
            if (i < secuencia.size()) anterior = secuencia.get(i).getUbicacion();
        }
        return mejor * Math.max(0.0, ruta.getVehiculo().getCostoPorKm());
    }

    private static int compararOpciones(OpcionRuta a, OpcionRuta b, boolean modoOperativo) {
        int c = Integer.compare(a.tardios(), b.tardios());
        if (c != 0) return c;
        c = Double.compare(a.retrasoHoras(), b.retrasoHoras());
        if (c != 0) return c;
        c = Double.compare(a.incrementoCosto(), b.incrementoCosto());
        if (c != 0) return c;
        if (modoOperativo) {
            c = Double.compare(a.incrementoDistanciaKm(), b.incrementoDistanciaKm());
            if (c != 0) return c;
            c = Boolean.compare(a.nuevaParadaCliente(), b.nuevaParadaCliente());
            if (c != 0) return c;
        }
        c = Double.compare(b.ocupacion(), a.ocupacion());
        if (c != 0) return c;
        return Double.compare(a.duracion(), b.duracion());
    }


    private static boolean stockDisponible(Solucion solucion, int indiceRuta,
                                           Ruta rutaPropuesta, Almacen origen,
                                           Map<String, Integer> reservasStock) {
        if (origen.getCapacidadMaxima() == null) return true;
        if (origen.getStockActual() == null || origen.getStockActual() < 0) return false;
        int total = reservasStock.getOrDefault(origen.getIdAlmacen(), 0);
        for (int i = 0; i < solucion.getRutas().size(); i++) {
            Ruta ruta = i == indiceRuta ? rutaPropuesta : solucion.getRutas().get(i);
            if (!ruta.getSecuenciaPedidos().isEmpty()
                    && ruta.getAlmacenOrigen().getIdAlmacen().equals(origen.getIdAlmacen())) {
                total += ruta.cargaTotal();
            }
        }
        return total <= origen.getStockActual();
    }

    /**
     * Clasifica los pedidos que quedaron sin cubrir con una cota optimista.
     * Distingue falta de capacidad/stock, plazo muy ajustado y limitación de búsqueda.
     * La clasificación es diagnóstica; un pedido sin alternativa puntual permanece pendiente.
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
