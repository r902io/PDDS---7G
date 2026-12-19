package pe.edu.pucp.sisrap.planificador.dominio.objetivo;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import pe.edu.pucp.sisrap.almacen.dominio.Almacen;
import pe.edu.pucp.sisrap.flota.dominio.Vehiculo;
import pe.edu.pucp.sisrap.parametros.dominio.Configuracion;
import pe.edu.pucp.sisrap.planificador.dominio.construccion.ConstructorVoraz;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ContextoPlanificacion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Ruta;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Solucion;

/**
 * Objetivo operativo lexicográfico de PaqRap:
 * 1) respetar restricciones físicas (capacidad, stock, ruta transitable);
 * 2) atender siempre primero el pedido con fecha límite más próxima;
 * 3) para ese pedido, preferir puntualidad y luego el menor retraso posible;
 * 4) repetir la comparación en orden de vencimiento para los demás pedidos;
 * 5) minimizar el costo cuando la prioridad y el resultado de servicio empatan.
 *
 * Una ETA tardía no bloquea el despacho de una ruta físicamente viable. El SLA
 * se registra como incumplimiento real, pero el pedido no queda abandonado.
 */
public final class FuncionObjetivo {
    private static final double EPSILON = 1e-9;
    // solucion.valor_funcion_objetivo se almacena como DECIMAL(14,4):
    // el máximo positivo es 9,999,999,999.9999. Mantener el indicador
    // penalizado por debajo de ese límite evita que un plan no factible
    // provoque un error SQL al persistirse. La comparación del optimizador
    // es lexicográfica y no depende de este escalar limitado.
    private static final double MAX_PENALTY = 9_000_000_000.0;
    // valor_r también se guarda como DECIMAL(14,4), por eso la demora
    // acumulada se limita a la misma cota segura antes de persistirse.
    private static final double MAX_DELAY_SCORE = MAX_PENALTY;

    private ContextoPlanificacion contexto;
    private List<pe.edu.pucp.sisrap.pedido.dominio.Pedido> ordenPrioridad = List.of();

    public FuncionObjetivo(Configuracion configuracion, ContextoPlanificacion contexto) {
        // Se conserva la firma para no romper la construcción/configuración existente.
        // Los antiguos beta dejaron de ponderar tiempo y holgura: en operación,
        // el costo se optimiza después de fijar cobertura y prioridad EDD.
        java.util.Objects.requireNonNull(configuracion, "Falta configuración");
        this.contexto = java.util.Objects.requireNonNull(contexto, "Falta contexto de planificación");
        actualizarOrdenPrioridad();
    }

    /** Actualiza el contexto antes de una replanificación. */
    public void actualizarContexto(ContextoPlanificacion contexto) {
        this.contexto = java.util.Objects.requireNonNull(contexto, "Falta contexto de planificación");
        actualizarOrdenPrioridad();
    }

    private void actualizarOrdenPrioridad() {
        this.ordenPrioridad = contexto.getPedidos().stream()
                .sorted(ConstructorVoraz.comparadorUrgencia())
                .toList();
    }

    public double calcular(Solucion solucion) {
        java.util.Objects.requireNonNull(solucion, "Falta solución");
        if (!contexto.respetarPosicionVehiculo()) return calcularExperimental(solucion);

        double tiempoAtencion = 0.0;
        double retrasoTotal = 0.0;
        double violaciones = 0.0;
        double costo = 0.0;
        int tardios = 0;
        double holguraMinima = Double.POSITIVE_INFINITY;

        Set<Long> universoPedidos = new HashSet<>();
        contexto.getPedidos().forEach(p -> universoPedidos.add(p.getIdPedido()));

        Map<String, Vehiculo> vehiculosContexto = new HashMap<>();
        contexto.getVehiculos().forEach(v -> vehiculosContexto.put(v.getIdVehiculo(), v));

        Map<String, Almacen> almacenesContexto = new HashMap<>();
        contexto.getAlmacenes().forEach(a -> almacenesContexto.put(a.getIdAlmacen(), a));

        Set<Long> pedidosVistos = new HashSet<>();
        Set<String> vehiculosUsados = new HashSet<>();
        Map<String, Integer> consumoPorAlmacen = new HashMap<>();
        Set<String> bloqueados = contexto.nodosBloqueados();

        for (var ruta : solucion.getRutas()) {
            if (ruta.getSecuenciaPedidos().isEmpty()) continue;

            ruta.setNodosBloqueados(bloqueados);
            ruta.setCalendarioBloqueos(contexto.calendarioBloqueos());
            ruta.setDisponibleHasta(contexto.disponibleHasta().get(ruta.getVehiculo().getIdVehiculo()));
            ruta.recalcular();
            costo += ruta.getCostoTotal();

            if (ruta.isIntransitable() || ruta.isFueraDeTurno()) violaciones++;

            String idVehiculo = ruta.getVehiculo().getIdVehiculo();
            Vehiculo vehiculo = vehiculosContexto.get(idVehiculo);
            if (!vehiculosUsados.add(idVehiculo)) violaciones++;

            if (vehiculo == null) {
                violaciones++;
            } else {
                if (!vehiculo.isDisponible()) violaciones++;
                if (ruta.cargaTotal() > vehiculo.getCapacidadPaquetes()) violaciones++;
            }

            String idAlmacen = ruta.getAlmacenOrigen().getIdAlmacen();
            Almacen almacen = almacenesContexto.get(idAlmacen);
            if (almacen == null) {
                violaciones++;
            } else {
                consumoPorAlmacen.merge(idAlmacen, ruta.cargaTotal(), Integer::sum);
            }

            for (int i = 0; i < ruta.getSecuenciaPedidos().size(); i++) {
                var pedido = ruta.getSecuenciaPedidos().get(i);
                if (!universoPedidos.contains(pedido.getIdPedido())) violaciones++;
                if (!pedidosVistos.add(pedido.getIdPedido())) violaciones++;

                tiempoAtencion += ruta.tiempoAtencionDe(i);
                double demora = demoraSegura(ruta.retrasoDe(i));
                retrasoTotal = Math.min(MAX_DELAY_SCORE, retrasoTotal + demora);
                if (demora > EPSILON) tardios++;

                double margen = Duration.between(ruta.getInicio(), pedido.getFechaLimite()).toNanos()
                        / 3_600_000_000_000.0 - ruta.horaCumplimientoSlaDe(i);
                holguraMinima = Math.min(holguraMinima, margen);
            }
        }

        // El almacén central (capacidadMaxima == null) tiene inventario infinito.
        for (var almacen : contexto.getAlmacenes()) {
            if (almacen.getCapacidadMaxima() == null) continue;
            Integer stock = almacen.getStockActual();
            int consumo = consumoPorAlmacen.getOrDefault(almacen.getIdAlmacen(), 0);
            if (stock == null || stock < 0 || stock > almacen.getCapacidadMaxima() || consumo > stock) {
                violaciones++;
            }
        }

        var faltantes = contexto.getPedidos().stream()
                .filter(p -> !pedidosVistos.contains(p.getIdPedido()))
                .toList();
        solucion.setPedidosNoAsignados(new ArrayList<>(faltantes));

        return registrarResultado(solucion, tiempoAtencion, retrasoTotal, violaciones,
                costo, tardios, holguraMinima, faltantes.size());
    }

    private double calcularExperimental(Solucion solucion) {
        double tiempoAtencion = 0.0;
        double retrasoTotal = 0.0;
        double violaciones = 0.0;
        double costo = 0.0;
        int tardios = 0;
        double holguraMinima = Double.POSITIVE_INFINITY;

        Set<Long> universoPedidos = new HashSet<>();
        contexto.getPedidos().forEach(p -> universoPedidos.add(p.getIdPedido()));

        Map<String, Vehiculo> vehiculosContexto = new HashMap<>();
        contexto.getVehiculos().forEach(v -> vehiculosContexto.put(v.getIdVehiculo(), v));

        Map<String, Almacen> almacenesContexto = new HashMap<>();
        contexto.getAlmacenes().forEach(a -> almacenesContexto.put(a.getIdAlmacen(), a));

        Set<Long> pedidosVistos = new HashSet<>();
        Set<String> vehiculosUsados = new HashSet<>();
        Map<String, Integer> consumoPorAlmacen = new HashMap<>();
        Set<String> bloqueados = contexto.nodosBloqueados();

        for (var ruta : solucion.getRutas()) {
            ruta.setNodosBloqueados(bloqueados);
            ruta.recalcular();
            costo += ruta.getCostoTotal();

            if (ruta.isIntransitable() || ruta.isFueraDeTurno()) violaciones++;
            if (ruta.getSecuenciaPedidos().isEmpty()) continue;

            String idVehiculo = ruta.getVehiculo().getIdVehiculo();
            Vehiculo vehiculo = vehiculosContexto.get(idVehiculo);
            if (!vehiculosUsados.add(idVehiculo)) violaciones++;

            if (vehiculo == null) {
                violaciones++;
            } else {
                if (!vehiculo.isDisponible()) violaciones++;
                if (ruta.cargaTotal() > vehiculo.getCapacidadPaquetes()) violaciones++;
            }

            String idAlmacen = ruta.getAlmacenOrigen().getIdAlmacen();
            Almacen almacen = almacenesContexto.get(idAlmacen);
            if (almacen == null) {
                violaciones++;
            } else {
                consumoPorAlmacen.merge(idAlmacen, ruta.cargaTotal(), Integer::sum);
            }

            for (int i = 0; i < ruta.getSecuenciaPedidos().size(); i++) {
                var pedido = ruta.getSecuenciaPedidos().get(i);
                if (!universoPedidos.contains(pedido.getIdPedido())) violaciones++;
                if (!pedidosVistos.add(pedido.getIdPedido())) violaciones++;

                String nodo = pedido.getUbicacion().getX() + "," + pedido.getUbicacion().getY();
                if (bloqueados.contains(nodo)) violaciones++;

                tiempoAtencion += ruta.tiempoAtencionDe(i);
                double demora = demoraSegura(ruta.retrasoDe(i));
                retrasoTotal = Math.min(MAX_DELAY_SCORE, retrasoTotal + demora);
                if (demora > EPSILON) tardios++;

                double margen = Duration.between(ruta.getInicio(), pedido.getFechaLimite()).toNanos()
                        / 3_600_000_000_000.0 - ruta.horaCumplimientoSlaDe(i);
                holguraMinima = Math.min(holguraMinima, margen);
            }
        }

        for (var almacen : contexto.getAlmacenes()) {
            if (almacen.getCapacidadMaxima() == null) continue;
            Integer stock = almacen.getStockActual();
            int consumo = consumoPorAlmacen.getOrDefault(almacen.getIdAlmacen(), 0);
            if (stock == null || stock < 0 || stock > almacen.getCapacidadMaxima() || consumo > stock) {
                violaciones++;
            }
        }

        var faltantes = contexto.getPedidos().stream()
                .filter(p -> !pedidosVistos.contains(p.getIdPedido()))
                .toList();
        solucion.setPedidosNoAsignados(new ArrayList<>(faltantes));

        return registrarResultado(solucion, tiempoAtencion, retrasoTotal, violaciones,
                costo, tardios, holguraMinima, faltantes.size());
    }

    private double registrarResultado(Solucion solucion, double tiempoAtencion, double retrasoTotal,
                                      double violaciones, double costo, int tardios,
                                      double holguraMinima, int noAsignados) {
        solucion.setValorT(tiempoAtencion);
        solucion.setValorR(retrasoTotal);
        solucion.setValorN(noAsignados);
        solucion.setValorV(violaciones);
        solucion.setCostoTransporte(costo);
        solucion.setPedidosTardios(tardios);
        solucion.setHolguraMinimaHoras(holguraMinima);
        solucion.setCoberturaUrgente(java.util.List.of());

        boolean factible = violaciones == 0.0 && noAsignados == 0 && tardios == 0;
        solucion.setEsFactible(factible);

        double valor = factible ? costo : valorPenalizado(violaciones, noAsignados, tardios,
                retrasoTotal, costo);
        solucion.setValorFuncionObjetivo(valor);
        return valor;
    }

    /**
     * Penalización lexicográfica para mostrar/conducir la búsqueda cuando la solución
     * aún no es factible. Las cotas se calculan a partir del tamaño del problema.
     */
    private double valorPenalizado(double violaciones, int noAsignados, int tardios,
                                   double retrasoTotal, double costo) {
        double cotaCosto = cotaCostoTransporte();
        double cotaRetraso = cotaRetrasoTotal();
        double pedidos = Math.max(1.0, contexto.getPedidos().size());
        double pesoRetraso = cotaCosto + 1.0;
        // Dejar un pedido sin vehículo es peor que despacharlo tarde.
        // Así el escalar de diagnóstico coincide con la política operativa.
        double pesoNoAsignado;
        double pesoTardio;
        if (contexto.respetarPosicionVehiculo()) {
            // En operación: dejar el pedido sin vehículo es peor que enviarlo tarde.
            pesoTardio = (cotaRetraso + 1.0) * pesoRetraso + cotaCosto + 1.0;
            pesoNoAsignado = (pedidos + 1.0) * pesoTardio
                    + (cotaRetraso + 1.0) * pesoRetraso + cotaCosto + 1.0;
        } else {
            // Experimentos: conservar la ponderación histórica.
            pesoNoAsignado = (cotaRetraso + 1.0) * pesoRetraso + cotaCosto + 1.0;
            pesoTardio = (pedidos + 1.0) * pesoNoAsignado
                    + (cotaRetraso + 1.0) * pesoRetraso + cotaCosto + 1.0;
        }
        double pesoViolacion = (pedidos + 1.0) * pesoNoAsignado
                + (pedidos + 1.0) * pesoTardio
                + (cotaRetraso + 1.0) * pesoRetraso + cotaCosto + 1.0;

        double retrasoLimitado = Math.min(Math.max(0.0, retrasoTotal), cotaRetraso);
        double valor = Math.max(0.0, violaciones) * pesoViolacion
                + Math.max(0, noAsignados) * pesoNoAsignado
                + Math.max(0, tardios) * pesoTardio
                + retrasoLimitado * pesoRetraso
                + Math.max(0.0, costo);
        return Double.isFinite(valor) ? Math.min(valor, MAX_PENALTY) : MAX_PENALTY;
    }

    private double cotaCostoTransporte() {
        double maxTarifa = contexto.getVehiculos().stream()
                .mapToDouble(Vehiculo::getCostoPorKm).max().orElse(1.0);
        double maxPasosPorTramo = Math.max(1.0,
                (double) contexto.reglas().anchoCiudad() * contexto.reglas().altoCiudad() - 1.0);
        double tramos = Math.max(1.0,
                contexto.getPedidos().size() + 2.0 * contexto.getVehiculos().size() + 1.0);
        double cota = tramos * maxPasosPorTramo * contexto.reglas().distanciaNodoKm()
                * Math.max(1.0, maxTarifa);
        return limitarCota(cota, 1.0);
    }

    private double cotaRetrasoTotal() {
        double velocidadMinima = contexto.getVehiculos().stream()
                .mapToDouble(Vehiculo::getVelocidadKmh)
                .filter(v -> v > 0.0 && Double.isFinite(v))
                .min().orElse(1.0);
        double maxPasosPorTramo = Math.max(1.0,
                (double) contexto.reglas().anchoCiudad() * contexto.reglas().altoCiudad() - 1.0);
        double tramos = Math.max(1.0,
                contexto.getPedidos().size() + 2.0 * contexto.getVehiculos().size() + 1.0);
        double distanciaMaximaKm = tramos * maxPasosPorTramo * contexto.reglas().distanciaNodoKm();
        double tiempoRecorrido = distanciaMaximaKm / velocidadMinima
                + contexto.getPedidos().size() * contexto.reglas().servicioHoras();

        double horizonte = 0.0;
        for (var pedido : contexto.getPedidos()) {
            horizonte = Math.max(horizonte, horasPositivas(contexto.instante(), pedido.getFechaLimite()));
            horizonte = Math.max(horizonte, horasPositivas(contexto.instante(), pedido.getFechaLlegada()));
        }
        double cota = (tiempoRecorrido + horizonte + 1.0) * Math.max(1, contexto.getPedidos().size());
        return limitarCota(cota, 1.0);
    }

    private static double horasPositivas(java.time.LocalDateTime desde, java.time.LocalDateTime hasta) {
        return Math.max(0.0, Duration.between(desde, hasta).toNanos() / 3_600_000_000_000.0);
    }

    private static double limitarCota(double valor, double minimo) {
        if (!Double.isFinite(valor)) return MAX_DELAY_SCORE;
        return Math.max(minimo, Math.min(valor, MAX_DELAY_SCORE));
    }

    private static double demoraSegura(double demora) {
        if (!Double.isFinite(demora)) return MAX_DELAY_SCORE;
        return Math.max(0.0, Math.min(demora, MAX_DELAY_SCORE));
    }

    /**
     * Comparación lexicográfica operativa:
     * 1) restricciones físicas;
     * 2) atención del pedido con vencimiento más próximo (aunque sea tardía);
     * 3) para ese pedido, puntualidad y luego menor retraso;
     * 4) repetir en orden de vencimiento para el resto;
     * 5) retraso/costo agregados como desempate.
     *
     * De este modo, una entrega tardía del pedido más urgente gana frente a
     * dejarlo sin asignar o atender primero pedidos cuyo vencimiento es posterior.
     */
    public int comparar(Solucion a, Solucion b) {
        int c = Double.compare(a.getValorV(), b.getValorV());
        if (c != 0) return c;

        if (!contexto.respetarPosicionVehiculo()) {
            c = Integer.compare(a.getPedidosTardios(), b.getPedidosTardios());
            if (c != 0) return c;
            c = Integer.compare(a.getValorN(), b.getValorN());
            if (c != 0) return c;
            c = Double.compare(a.getValorR(), b.getValorR());
            if (c != 0) return c;
            return Double.compare(a.getCostoTransporte(), b.getCostoTransporte());
        }

        Map<Long, Double> retrasosA = retrasosPorPedido(a);
        Map<Long, Double> retrasosB = retrasosPorPedido(b);
        Map<Long, Double> holgurasA = holgurasPorPedido(a);
        Map<Long, Double> holgurasB = holgurasPorPedido(b);
        for (var pedido : ordenPrioridad) {
            double demoraA = retrasosA.getOrDefault(pedido.getIdPedido(), Double.POSITIVE_INFINITY);
            double demoraB = retrasosB.getOrDefault(pedido.getIdPedido(), Double.POSITIVE_INFINITY);
            boolean asignadoA = Double.isFinite(demoraA);
            boolean asignadoB = Double.isFinite(demoraB);
            if (asignadoA != asignadoB) return asignadoA ? -1 : 1;
            if (!asignadoA) continue;

            boolean puntualA = demoraA <= EPSILON;
            boolean puntualB = demoraB <= EPSILON;
            if (puntualA != puntualB) return puntualA ? -1 : 1;
            c = Double.compare(demoraA, demoraB);
            if (c != 0) return c;

            // Si ambos planes llegan puntuales (o con el mismo retraso), gana
            // el que conserva más holgura para absorber tráfico, servicio,
            // bloqueos y pedidos urgentes que entren durante la operación.
            double holguraA = holgurasA.getOrDefault(pedido.getIdPedido(),
                    Double.NEGATIVE_INFINITY);
            double holguraB = holgurasB.getOrDefault(pedido.getIdPedido(),
                    Double.NEGATIVE_INFINITY);
            c = Double.compare(holguraB, holguraA);
            if (c != 0) return c;
        }

        c = Integer.compare(a.getValorN(), b.getValorN());
        if (c != 0) return c;
        c = Integer.compare(a.getPedidosTardios(), b.getPedidosTardios());
        if (c != 0) return c;
        c = Double.compare(a.getValorR(), b.getValorR());
        if (c != 0) return c;
        c = Double.compare(a.getCostoTransporte(), b.getCostoTransporte());
        if (c != 0) return c;
        // El tiempo de ocupación de la flota desempata cuando el costo es igual.
        // Ruta.tiempoTotalHoras incluye desplazamientos, una hora de atención por
        // parada consolidada y retorno; favorece liberar antes unidades equivalentes.
        c = Double.compare(tiempoTotalRutas(a), tiempoTotalRutas(b));
        if (c != 0) return c;
        // Solo si cobertura, puntualidad, costo y tiempo empatan, se prefiere una
        // solución que visite menos veces al mismo cliente desde vehículos
        // distintos y que active menos unidades. Así no se sacrifica SLA para
        // llenar o concentrar artificialmente la flota.
        c = Integer.compare(visitasDuplicadasPorCliente(a), visitasDuplicadasPorCliente(b));
        if (c != 0) return c;
        c = Integer.compare(rutasActivas(a), rutasActivas(b));
        if (c != 0) return c;
        return Double.compare(distanciaTotal(a), distanciaTotal(b));
    }

    private int rutasActivas(Solucion solucion) {
        return (int) solucion.getRutas().stream()
                .filter(r -> !r.getSecuenciaPedidos().isEmpty()).count();
    }

    /** Cuenta visitas adicionales al mismo cliente desde vehículos diferentes. */
    private int visitasDuplicadasPorCliente(Solucion solucion) {
        Map<String, Integer> visitas = new HashMap<>();
        for (var ruta : solucion.getRutas()) {
            if (ruta.getSecuenciaPedidos().isEmpty()) continue;
            Set<String> paradasRuta = new HashSet<>();
            for (var pedido : ruta.getSecuenciaPedidos()) {
                var ubicacion = pedido.getUbicacion();
                paradasRuta.add(String.valueOf(pedido.getIdCliente()) + '@'
                        + ubicacion.getX() + ',' + ubicacion.getY());
            }
            for (String parada : paradasRuta) visitas.merge(parada, 1, Integer::sum);
        }
        return visitas.values().stream().mapToInt(n -> Math.max(0, n - 1)).sum();
    }

    private double tiempoTotalRutas(Solucion solucion) {
        return solucion.getRutas().stream()
                .filter(r -> !r.getSecuenciaPedidos().isEmpty())
                .mapToDouble(Ruta::getTiempoTotalHoras)
                .sum();
    }

    private double distanciaTotal(Solucion solucion) {
        return solucion.getRutas().stream()
                .filter(r -> !r.getSecuenciaPedidos().isEmpty())
                .mapToDouble(Ruta::getDistanciaTotalKm).sum();
    }

    private Map<Long, Double> retrasosPorPedido(Solucion solucion) {
        Map<Long, Double> salida = new HashMap<>();
        for (var ruta : solucion.getRutas()) {
            for (int i = 0; i < ruta.getSecuenciaPedidos().size(); i++) {
                long id = ruta.getSecuenciaPedidos().get(i).getIdPedido();
                salida.put(id, demoraSegura(ruta.retrasoDe(i)));
            }
        }
        return salida;
    }

    private Map<Long, Double> holgurasPorPedido(Solucion solucion) {
        Map<Long, Double> salida = new HashMap<>();
        for (var ruta : solucion.getRutas()) {
            for (int i = 0; i < ruta.getSecuenciaPedidos().size(); i++) {
                var pedido = ruta.getSecuenciaPedidos().get(i);
                double restante = Duration.between(ruta.getInicio(),
                        pedido.getFechaLimite()).toNanos() / 3_600_000_000_000.0;
                double holgura = restante - ruta.horaCumplimientoSlaDe(i);
                salida.put(pedido.getIdPedido(), Double.isFinite(holgura)
                        ? holgura : Double.NEGATIVE_INFINITY);
            }
        }
        return salida;
    }

    /** Energía local para recocido simulado respetando el orden lexicográfico. */
    public double deltaAnnealing(Solucion candidata, Solucion actual) {
        if (comparar(candidata, actual) <= 0) return -1.0;
        boolean ambasCompletasPuntuales = candidata.getValorV() == 0.0
                && actual.getValorV() == 0.0
                && candidata.getValorN() == 0 && actual.getValorN() == 0
                && candidata.getPedidosTardios() == 0 && actual.getPedidosTardios() == 0;
        if (ambasCompletasPuntuales) {
            return Math.max(1e-3,
                    candidata.getCostoTransporte() - actual.getCostoTransporte());
        }

        double deltaViolaciones = candidata.getValorV() - actual.getValorV();
        if (Math.abs(deltaViolaciones) > EPSILON) return Math.max(1.0, deltaViolaciones * 1000.0);

        int tardios = candidata.getPedidosTardios() - actual.getPedidosTardios();
        int noAsignados = candidata.getValorN() - actual.getValorN();
        if (!contexto.respetarPosicionVehiculo()) {
            if (tardios != 0) return Math.max(1.0, tardios * 100.0);
            if (noAsignados != 0) return Math.max(1.0, noAsignados * 25.0);
        } else {
            if (noAsignados != 0) return Math.max(1.0, noAsignados * 100.0);
            if (tardios != 0) return Math.max(1.0, tardios * 25.0);
        }

        double deltaRetraso = candidata.getValorR() - actual.getValorR();
        if (Math.abs(deltaRetraso) > EPSILON) return Math.max(1e-3, deltaRetraso * 10.0);

        double deltaCosto = candidata.getCostoTransporte() - actual.getCostoTransporte();
        return Math.max(1e-3, deltaCosto);
    }
}
