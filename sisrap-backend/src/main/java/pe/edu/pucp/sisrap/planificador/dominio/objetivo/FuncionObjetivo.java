package pe.edu.pucp.sisrap.planificador.dominio.objetivo;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

import pe.edu.pucp.sisrap.almacen.dominio.Almacen;
import pe.edu.pucp.sisrap.flota.dominio.Vehiculo;
import pe.edu.pucp.sisrap.parametros.dominio.Configuracion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ContextoPlanificacion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Solucion;

/**
 * Objetivo lexicográfico de PaqRap:
 * 1) respetar las restricciones físicas y operativas;
 * 2) minimizar el número total de pedidos no asignados o tardíos;
 * 3) cuando haya el mismo número de fallos, preferir asignar el pedido
 *    (aunque la ETA sea tardía) antes que dejarlo sin vehículo;
 * 4) minimizar el retraso acumulado;
 * 5) entre las soluciones que cumplen todos los plazos, minimizar el costo.
 *
 * Por tanto, una solución completa y puntual siempre gana a una más barata
 * que incumpla un plazo. Si no existe todavía una solución puntual, las
 * penalizaciones permiten conservar la mejor asignación de esfuerzo posible
 * y seguir evolucionando sin descartar todos los pedidos.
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

    public FuncionObjetivo(Configuracion configuracion, ContextoPlanificacion contexto) {
        // Se conserva la firma para no romper la construcción/configuración existente.
        // Los antiguos beta dejaron de ponderar tiempo y holgura: el costo es ahora
        // el único objetivo cuando todos los pedidos cumplen sus plazos.
        java.util.Objects.requireNonNull(configuracion, "Falta configuración");
        this.contexto = java.util.Objects.requireNonNull(contexto, "Falta contexto de planificación");
    }

    /** Actualiza el contexto antes de una replanificación. */
    public void actualizarContexto(ContextoPlanificacion contexto) {
        this.contexto = java.util.Objects.requireNonNull(contexto, "Falta contexto de planificación");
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
                        / 3_600_000_000_000.0 - ruta.horaLlegadaDe(i);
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
                        / 3_600_000_000_000.0 - ruta.horaLlegadaDe(i);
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
        double maxFallosServicio = Math.max(1.0, 2.0 * pedidos);
        double pesoRetraso = cotaCosto + 1.0;
        double pesoNoAsignado = (cotaRetraso + 1.0) * pesoRetraso + cotaCosto + 1.0;
        double pesoFalloServicio = (pedidos + 1.0) * pesoNoAsignado
                + (cotaRetraso + 1.0) * pesoRetraso + cotaCosto + 1.0;
        double pesoViolacion = (maxFallosServicio + 1.0) * pesoFalloServicio
                + (pedidos + 1.0) * pesoNoAsignado
                + (cotaRetraso + 1.0) * pesoRetraso + cotaCosto + 1.0;

        double retrasoLimitado = Math.min(Math.max(0.0, retrasoTotal), cotaRetraso);
        double fallosServicio = Math.max(0, noAsignados) + Math.max(0, tardios);
        double valor = Math.max(0.0, violaciones) * pesoViolacion
                + fallosServicio * pesoFalloServicio
                + Math.max(0, noAsignados) * pesoNoAsignado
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
     * Orden lexicográfico compartido por los metaheurísticos:
     * restricciones duras -> fallos de servicio -> pedidos no asignados
     * -> retraso acumulado -> costo de transporte.
     * Así, para cero pedidos no asignados y cero tardíos, el costo es el
     * criterio decisivo; ningún ahorro compensa un incumplimiento de plazo.
     */
    public int comparar(Solucion a, Solucion b) {
        int c = Double.compare(a.getValorV(), b.getValorV());
        if (c != 0) return c;

        boolean aCompletaPuntual = a.getValorV() == 0.0
                && a.getValorN() == 0 && a.getPedidosTardios() == 0;
        boolean bCompletaPuntual = b.getValorV() == 0.0
                && b.getValorN() == 0 && b.getPedidosTardios() == 0;
        if (aCompletaPuntual && bCompletaPuntual) {
            // Una vez garantizada la entrega de todos los pedidos en plazo,
            // el único objetivo entre planes factibles es gastar menos.
            return Double.compare(a.getCostoTransporte(), b.getCostoTransporte());
        }

        int fallosA = a.getValorN() + a.getPedidosTardios();
        int fallosB = b.getValorN() + b.getPedidosTardios();
        c = Integer.compare(fallosA, fallosB);
        if (c != 0) return c;

        // Ante el mismo número de fallos, un pedido asignado tarde es preferible
        // a dejarlo sin vehículo; el retraso sigue penalizándose a continuación.
        c = Integer.compare(a.getValorN(), b.getValorN());
        if (c != 0) return c;

        c = Double.compare(a.getValorR(), b.getValorR());
        if (c != 0) return c;

        // Cuando todos están asignados y puntuales, gana el menor costo en soles.
        return Double.compare(a.getCostoTransporte(), b.getCostoTransporte());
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

        int fallosCandidata = candidata.getValorN() + candidata.getPedidosTardios();
        int fallosActual = actual.getValorN() + actual.getPedidosTardios();
        if (fallosCandidata != fallosActual)
            return Math.max(1.0, (fallosCandidata - fallosActual) * 100.0);

        int noAsignados = candidata.getValorN() - actual.getValorN();
        if (noAsignados != 0) return Math.max(1.0, noAsignados * 25.0);

        double deltaRetraso = candidata.getValorR() - actual.getValorR();
        if (Math.abs(deltaRetraso) > EPSILON) return Math.max(1e-3, deltaRetraso * 10.0);

        double deltaCosto = candidata.getCostoTransporte() - actual.getCostoTransporte();
        return Math.max(1e-3, deltaCosto);
    }
}
