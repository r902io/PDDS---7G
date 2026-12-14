package pe.edu.pucp.sisrap.planificador.dominio.construccion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.time.LocalDateTime;

import pe.edu.pucp.sisrap.almacen.dominio.Almacen;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.flota.dominio.Vehiculo;
import pe.edu.pucp.sisrap.parametros.dominio.ReglasPlanificacion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ContextoPlanificacion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Ruta;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Solucion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ValidadorSla;

/** Construcción inicial y reparación de soluciones. */
public final class ConstructorVoraz {

    private ConstructorVoraz() {}

    public static Solucion construir(
            ContextoPlanificacion c,
            Random random,
            boolean voraz) {

        Solucion s = new Solucion();
        s.setRutas(crearRutasVacias(c));

        insertarPedidos(
                s.getRutas(),
                voraz && c.respetarPosicionVehiculo() ? ordenarPorUrgencia(c) : ordenarPedidos(c.getPedidos(), random, voraz),
                s.getPedidosNoAsignados(),
                c.respetarPosicionVehiculo());

        s.getRutas().forEach(Ruta::recalcular);
        return s;
    }

    /**
     * Se mantiene una ruta por vehículo, pero el almacén de origen ya no queda
     * forzado al central. Cada ruta conoce los tres almacenes como candidatos.
     * La selección real del origen se hace al insertar pedidos, respetando el
     * stock de los almacenes intermedios.
     */
    public static List<Ruta> crearRutasVacias(ContextoPlanificacion c) {
        Almacen central = c.getAlmacenes().stream()
                .filter(a -> a.getCapacidadMaxima() == null)
                .findFirst()
                .orElseThrow(() -> new IllegalArgumentException("Se requiere almacén central"));

        List<Ruta> rutas = new ArrayList<>();
        for (var vehiculo : c.getVehiculos()) {
            Ruta ruta = c.respetarPosicionVehiculo()
                    ? new Ruta(
                            vehiculo,
                            central,
                            vehiculo.getPosicionActual(),
                            true,
                            c.instante(),
                            c.reglas())
                    : new Ruta(
                            vehiculo,
                            central,
                            c.instante(),
                            c.reglas());

            ruta.setNodosBloqueados(c.nodosBloqueados());
            ruta.setCalendarioBloqueos(c.calendarioBloqueos());
            ruta.setDisponibleHasta(c.disponibleHasta().get(vehiculo.getIdVehiculo()));
            ruta.setAlmacenesCandidatos(c.getAlmacenes());
            rutas.add(ruta);
        }
        return rutas;
    }

    public static List<Pedido> ordenarPedidos(
            List<Pedido> pedidos,
            Random random,
            boolean voraz) {

        var copia = new ArrayList<>(pedidos);
        Collections.shuffle(copia, random);

        if (voraz) {
            copia.sort(Comparator.comparing(Pedido::getFechaLimite));
        }
        return copia;
    }

    /** Resultado reutilizable para ordenar por escasez, holgura y vencimiento. */
    public record OrdenUrgencia(List<Pedido> pedidos, Map<Long, Double> margenes,
                                Map<Long, Integer> alternativasOptimistas) {
        public OrdenUrgencia {
            pedidos = List.copyOf(pedidos);
            margenes = Map.copyOf(margenes);
            alternativasOptimistas = Map.copyOf(alternativasOptimistas);
        }
    }

    /** Par vehículo/almacén con la distancia fija precalculada para un contexto. */
    private record CandidatoHolgura(Vehiculo vehiculo, Almacen almacen,
                                    double distanciaVehiculoAlmacen) { }

    /** Clave compacta; incluye el SLA porque cambia el número de alternativas válidas. */
    private record ClaveDemanda(int x, int y, int cantidad, LocalDateTime fechaLimite) { }

    private record EvaluacionOptimista(double horasCalendario, int alternativas) { }

    /**
     * Evalúa cotas optimistas usando distancias vehículo-almacén precalculadas.
     * Solo sirve para ordenar/alertar; nunca autoriza un despacho.
     */
    public static final class EvaluadorHolgura {
        private final List<CandidatoHolgura> candidatos;
        private final LocalDateTime instante;
        private final ReglasPlanificacion reglas;
        private final Map<ClaveDemanda, EvaluacionOptimista> cacheHolgura = new HashMap<>();

        private EvaluadorHolgura(List<Vehiculo> vehiculos, List<Almacen> almacenes,
                                 LocalDateTime instante, ReglasPlanificacion reglas) {
            this.instante = instante;
            this.reglas = reglas;
            List<CandidatoHolgura> pares = new ArrayList<>(vehiculos.size() * Math.max(1, almacenes.size()));
            for (Vehiculo vehiculo : vehiculos) {
                if (!vehiculo.isDisponible()) continue;
                for (Almacen almacen : almacenes) {
                    if (!almacen.tieneStockDisponible()) continue;
                    double distancia = vehiculo.getPosicionActual()
                            .distanciaManhattan(almacen.getUbicacion());
                    pares.add(new CandidatoHolgura(vehiculo, almacen, distancia));
                }
            }
            this.candidatos = List.copyOf(pares);
        }

        public double evaluar(Pedido pedido) {
            return evaluarDetalle(pedido).margenHoras();
        }

        /** Número de pares vehículo/almacén que podrían cumplir el SLA en una cota optimista. */
        public int alternativasOptimistas(Pedido pedido) {
            return evaluarDetalle(pedido).alternativas();
        }

        private record ResultadoHolgura(double margenHoras, int alternativas) { }

        private ResultadoHolgura evaluarDetalle(Pedido pedido) {
            if (pedido == null) return new ResultadoHolgura(Double.NEGATIVE_INFINITY, 0);
            ClaveDemanda clave = new ClaveDemanda(pedido.getUbicacion().getX(),
                    pedido.getUbicacion().getY(), pedido.getCantidadQq(), pedido.getFechaLimite());
            EvaluacionOptimista almacenado = cacheHolgura.get(clave);
            if (almacenado != null) {
                return new ResultadoHolgura(
                        margenDesdeHoras(pedido, almacenado.horasCalendario()),
                        almacenado.alternativas());
            }

            // Es una cota optimista para ordenar: ignora desvíos y bloqueos, pero
            // cuenta únicamente pares con capacidad, stock y llegada anterior al SLA.
            double mejorHorasEfectivas = Double.POSITIVE_INFINITY;
            int alternativas = 0;
            for (CandidatoHolgura candidato : candidatos) {
                Vehiculo vehiculo = candidato.vehiculo();
                Almacen almacen = candidato.almacen();
                if (vehiculo.getCapacidadPaquetes() < pedido.getCantidadQq()) continue;
                if (almacen.getCapacidadMaxima() != null
                        && (almacen.getStockActual() == null
                            || almacen.getStockActual() < pedido.getCantidadQq())) continue;

                double distancia = candidato.distanciaVehiculoAlmacen()
                        + almacen.getUbicacion().distanciaManhattan(pedido.getUbicacion());
                double horas = distancia * reglas.distanciaNodoKm() / vehiculo.getVelocidadKmh();
                LocalDateTime llegada = pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa
                        .avanzar(instante, horas);
                if (reglas.servicioDentroPlazo()) {
                    llegada = pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa
                            .avanzar(llegada, reglas.servicioHoras());
                }
                if (!llegada.isAfter(pedido.getFechaLimite())) alternativas++;
                mejorHorasEfectivas = Math.min(mejorHorasEfectivas, horas);
            }

            double horasCalendario = Double.POSITIVE_INFINITY;
            if (Double.isFinite(mejorHorasEfectivas)) {
                LocalDateTime llegada = pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa
                        .avanzar(instante, mejorHorasEfectivas);
                if (reglas.servicioDentroPlazo()) {
                    llegada = pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa
                            .avanzar(llegada, reglas.servicioHoras());
                }
                horasCalendario = java.time.Duration.between(instante, llegada)
                        .toNanos() / 3_600_000_000_000.0;
            }
            EvaluacionOptimista evaluacion = new EvaluacionOptimista(horasCalendario, alternativas);
            cacheHolgura.put(clave, evaluacion);
            return new ResultadoHolgura(margenDesdeHoras(pedido, horasCalendario), alternativas);
        }

        private double margenDesdeHoras(Pedido pedido, double horasCalendario) {
            if (!Double.isFinite(horasCalendario)) return Double.NEGATIVE_INFINITY;
            double restante = java.time.Duration.between(instante, pedido.getFechaLimite())
                    .toNanos() / 3_600_000_000_000.0;
            return restante - horasCalendario;
        }
    }

    public static EvaluadorHolgura prepararEvaluadorHolgura(ContextoPlanificacion contexto) {
        return new EvaluadorHolgura(contexto.getVehiculos(), contexto.getAlmacenes(),
                contexto.instante(), contexto.reglas());
    }

    /** Menor holgura operativa primero, con vencimiento absoluto como desempate. */
    public static OrdenUrgencia evaluarOrdenUrgencia(ContextoPlanificacion contexto) {
        EvaluadorHolgura evaluador = prepararEvaluadorHolgura(contexto);
        Map<Long, Double> margenes = new HashMap<>(contexto.getPedidos().size());
        Map<Long, Integer> alternativas = new HashMap<>(contexto.getPedidos().size());
        for (Pedido pedido : contexto.getPedidos()) {
            margenes.put(pedido.getIdPedido(), evaluador.evaluar(pedido));
            alternativas.put(pedido.getIdPedido(), evaluador.alternativasOptimistas(pedido));
        }
        List<Pedido> ordenados = new ArrayList<>(contexto.getPedidos());
        ordenados.sort(Comparator
                // Primero los pedidos con menos opciones reales estimadas. Los de
                // cero opciones quedan al final: la cota no demuestra factibilidad.
                .comparingInt((Pedido p) -> {
                    int n = alternativas.getOrDefault(p.getIdPedido(), 0);
                    return n == 0 ? Integer.MAX_VALUE : n;
                })
                .thenComparingDouble((Pedido p) -> margenes.getOrDefault(
                        p.getIdPedido(), Double.NEGATIVE_INFINITY))
                .thenComparing(Pedido::getFechaLimite)
                .thenComparing(Pedido::getIdPedido));
        return new OrdenUrgencia(ordenados, margenes, alternativas);
    }

    public static List<Pedido> ordenarPorUrgencia(ContextoPlanificacion contexto) {
        return evaluarOrdenUrgencia(contexto).pedidos();
    }

    /** Cota optimista usada solo para ordenar y alertar; nunca autoriza un despacho. */
    public static double holguraOptimista(Pedido pedido, ContextoPlanificacion contexto) {
        return prepararEvaluadorHolgura(contexto).evaluar(pedido);
    }

    /**
     * Variante ligera para evaluar la disponibilidad futura de un único vehículo,
     * sin construir un ContextoPlanificacion completo por cada vehículo y pedido.
     */
    public static double holguraOptimista(Pedido pedido, Vehiculo vehiculo,
                                           List<Almacen> almacenes,
                                           LocalDateTime instante,
                                           ReglasPlanificacion reglas) {
        if (pedido == null || vehiculo == null || almacenes == null
                || instante == null || reglas == null
                || !vehiculo.isDisponible()
                || vehiculo.getCapacidadPaquetes() < pedido.getCantidadQq()) {
            return Double.NEGATIVE_INFINITY;
        }

        double mejorHorasEfectivas = Double.POSITIVE_INFINITY;
        for (Almacen almacen : almacenes) {
            if (!almacen.tieneStockDisponible() || (almacen.getCapacidadMaxima() != null
                    && almacen.getStockActual() < pedido.getCantidadQq())) continue;
            double distancia = vehiculo.getPosicionActual().distanciaManhattan(almacen.getUbicacion())
                    + almacen.getUbicacion().distanciaManhattan(pedido.getUbicacion());
            double horas = distancia * reglas.distanciaNodoKm() / vehiculo.getVelocidadKmh();
            mejorHorasEfectivas = Math.min(mejorHorasEfectivas, horas);
        }
        if (!Double.isFinite(mejorHorasEfectivas)) return Double.NEGATIVE_INFINITY;
        LocalDateTime llegada = pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa
                .avanzar(instante, mejorHorasEfectivas);
        if (reglas.servicioDentroPlazo()) {
            llegada = pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa
                    .avanzar(llegada, reglas.servicioHoras());
        }
        double mejor = java.time.Duration.between(instante, llegada)
                .toNanos() / 3_600_000_000_000.0;
        double restante = java.time.Duration.between(instante, pedido.getFechaLimite())
                .toNanos() / 3_600_000_000_000.0;
        return restante - mejor;
    }

    public static double holgura(Pedido pedido, ContextoPlanificacion contexto) {
        double mejor = Double.POSITIVE_INFINITY;
        for (var v : contexto.getVehiculos()) {
            if (!v.isDisponible() || v.getCapacidadPaquetes() < pedido.getCantidadQq()) continue;
            for (var a : contexto.getAlmacenes()) {
                if (!a.tieneStockDisponible() || (a.getCapacidadMaxima() != null
                        && a.getStockActual() < pedido.getCantidadQq())) continue;
                Ruta r = new Ruta(v, a, v.getPosicionActual(),
                        contexto.respetarPosicionVehiculo(), contexto.instante(), contexto.reglas());
                r.setNodosBloqueados(contexto.nodosBloqueados());
                r.setCalendarioBloqueos(contexto.calendarioBloqueos());
                r.setDisponibleHasta(contexto.disponibleHasta().get(v.getIdVehiculo()));
                r.getSecuenciaPedidos().add(pedido);
                r.recalcular();
                if (!r.isIntransitable()) mejor = Math.min(mejor, r.horaCumplimientoSlaDe(0));
            }
        }
        double restante = java.time.Duration.between(contexto.instante(), pedido.getFechaLimite())
                .toNanos() / 3_600_000_000_000.0;
        return Double.isFinite(mejor) ? restante - mejor : Double.NEGATIVE_INFINITY;
    }

    /**
     * Inserta cada pedido probando no solo el vehículo/ruta, sino también el
     * almacén de origen. De esta forma los almacenes intermedios sí participan
     * en la solución y el central deja de ser el único origen posible.
     */
    private record CalidadInsercion(int tardanzaIncremental, double retrasoIncremental,
                                    double incrementoCosto, double tarifaPorKm,
                                    double duracion) { }

    private record ResumenPlazos(int pedidosTardios, double retrasoTotal) { }

    private static ResumenPlazos resumirPlazos(Ruta ruta) {
        int tardios = 0;
        double retrasoTotal = 0.0;
        for (int i = 0; i < ruta.getSecuenciaPedidos().size(); i++) {
            double demora = ruta.retrasoDe(i);
            if (!Double.isFinite(demora) || demora >= 1.0e10) {
                tardios++;
                retrasoTotal += 1_000_000.0;
            } else if (demora > 1e-9) {
                tardios++;
                retrasoTotal += demora;
            }
        }
        return new ResumenPlazos(tardios, retrasoTotal);
    }

    private static CalidadInsercion evaluarInsercion(Ruta candidata, Ruta anterior, double costoBase) {
        ResumenPlazos base = resumirPlazos(anterior);
        ResumenPlazos nueva = resumirPlazos(candidata);
        return new CalidadInsercion(
                nueva.pedidosTardios() - base.pedidosTardios(),
                nueva.retrasoTotal() - base.retrasoTotal(),
                candidata.getCostoTotal() - costoBase,
                candidata.getVehiculo().getCostoPorKm(),
                candidata.getTiempoTotalHoras());
    }

    private static int compararInserciones(CalidadInsercion a, CalidadInsercion b) {
        int c = Integer.compare(a.tardanzaIncremental(), b.tardanzaIncremental());
        if (c != 0) return c;
        c = Double.compare(a.retrasoIncremental(), b.retrasoIncremental());
        if (c != 0) return c;
        c = Double.compare(a.incrementoCosto(), b.incrementoCosto());
        if (c != 0) return c;
        c = Double.compare(a.tarifaPorKm(), b.tarifaPorKm());
        if (c != 0) return c;
        return Double.compare(a.duracion(), b.duracion());
    }

    /**
     * Inserta primero en alternativas que cumplen todos los plazos. Si ninguna
     * alternativa puede cumplirlos, conserva la asignación físicamente válida
     * con menos pedidos tardíos y menor retraso; el pedido solo queda sin asignar
     * cuando no existe una ruta operativamente posible.
     */
    public static void insertarPedidos(
            List<Ruta> rutas,
            List<Pedido> pedidos,
            List<Pedido> noAsignados) {
        insertarPedidos(rutas, pedidos, noAsignados, false);
    }

    /** En operación, solo inserta pedidos si la ruta completa sigue cumpliendo todos los SLA. */
    public static void insertarPedidos(
            List<Ruta> rutas,
            List<Pedido> pedidos,
            List<Pedido> noAsignados,
            boolean exigirSla) {
        insertarPedidos(rutas, pedidos, noAsignados, exigirSla, Long.MAX_VALUE);
    }

    /**
     * Variante con presupuesto cooperativo para la pasada de cobertura posterior
     * al algoritmo genético. Si se agota el tiempo, conserva lo ya validado y
     * deja el resto explícitamente sin asignar.
     */
    public static void insertarPedidos(
            List<Ruta> rutas,
            List<Pedido> pedidos,
            List<Pedido> noAsignados,
            boolean exigirSla,
            long finBusquedaNanos) {

        for (int indicePedido = 0; indicePedido < pedidos.size(); indicePedido++) {
            Pedido pedido = pedidos.get(indicePedido);
            if (System.nanoTime() >= finBusquedaNanos) {
                noAsignados.addAll(pedidos.subList(indicePedido, pedidos.size()));
                break;
            }
            Ruta mejorRuta = null;
            Almacen mejorAlmacen = null;
            CalidadInsercion mejorCalidad = null;

            boolean presupuestoAgotado = false;
            bucleRutas:
            for (Ruta ruta : rutas) {
                if (System.nanoTime() >= finBusquedaNanos) {
                    presupuestoAgotado = true;
                    break;
                }
                if (!ruta.getVehiculo().isDisponible()) continue;

                ruta.recalcular();
                int nuevaCarga = ruta.cargaTotal() + pedido.getCantidadQq();
                if (nuevaCarga > ruta.getVehiculo().getCapacidadPaquetes()) continue;

                List<Almacen> candidatos = ruta.getAlmacenesCandidatos().isEmpty()
                        ? List.of(ruta.getAlmacenOrigen())
                        : ruta.getAlmacenesCandidatos();

                for (Almacen almacen : candidatos) {
                    if (System.nanoTime() >= finBusquedaNanos) {
                        presupuestoAgotado = true;
                        break bucleRutas;
                    }
                    if (!puedeConsumirDesde(rutas, ruta, almacen, nuevaCarga)) continue;

                    // Se evalúa la secuencia completa: la inserción puede retrasar
                    // pedidos que ya estaban asignados a esta unidad.
                    Ruta candidata = ruta.copiar();
                    candidata.setAlmacenOrigen(almacen);
                    candidata.getSecuenciaPedidos().add(pedido);
                    candidata.recalcular();

                    // En operación el SLA también es una restricción dura: no se
                    // admite una inserción que haga tardío al pedido nuevo o a uno
                    // que ya estaba dentro de la ruta.
                    if (candidata.isIntransitable() || candidata.isFueraDeTurno()) continue;
                    if (exigirSla && !ValidadorSla.cumplePlazos(candidata)) continue;

                    CalidadInsercion calidad = evaluarInsercion(candidata, ruta, ruta.getCostoTotal());
                    if (mejorCalidad == null || compararInserciones(calidad, mejorCalidad) < 0) {
                        mejorCalidad = calidad;
                        mejorRuta = ruta;
                        mejorAlmacen = almacen;
                    }
                }
            }

            if (mejorRuta == null) {
                noAsignados.add(pedido);
            } else {
                mejorRuta.setAlmacenOrigen(mejorAlmacen);
                mejorRuta.getSecuenciaPedidos().add(pedido);
                mejorRuta.recalcular();
            }

            // Si se agotó el presupuesto durante la búsqueda de este pedido,
            // no se empieza a evaluar más trabajo caro en el mismo ciclo.
            if (presupuestoAgotado && indicePedido + 1 < pedidos.size()) {
                noAsignados.addAll(pedidos.subList(indicePedido + 1, pedidos.size()));
                break;
            }
        }
    }

    /**
     * Comprueba el stock de un almacén considerando la carga que ya consumen
     * las demás rutas que salen de ese mismo origen.
     */
    private static boolean puedeConsumirDesde(
            List<Ruta> rutas,
            Ruta rutaEvaluada,
            Almacen almacen,
            int nuevaCargaRuta) {

        if (almacen.getCapacidadMaxima() == null) {
            return true; // almacén central: stock ilimitado
        }

        Integer stock = almacen.getStockActual();
        if (stock == null || stock < 0) {
            return false;
        }

        int consumoOtrasRutas = rutas.stream()
                .filter(r -> r != rutaEvaluada)
                .filter(r -> r.getAlmacenOrigen().getIdAlmacen()
                        .equals(almacen.getIdAlmacen()))
                .mapToInt(Ruta::cargaTotal)
                .sum();

        return consumoOtrasRutas + nuevaCargaRuta <= stock;
    }

    /** Reutiliza el orden anterior, pero reconstruye con vehículos/pedidos actuales. */
    public static Solucion reparar(
            Solucion anterior,
            ContextoPlanificacion c,
            Random random) {

        Map<Long, Pedido> porId = new HashMap<>();
        c.getPedidos().forEach(p -> porId.put(p.getIdPedido(), p));

        List<Pedido> orden = new ArrayList<>();
        for (Ruta ruta : anterior.getRutas()) {
            for (Pedido pedido : ruta.getSecuenciaPedidos()) {
                Pedido vigente = porId.remove(pedido.getIdPedido());
                if (vigente != null) {
                    orden.add(vigente);
                }
            }
        }

        orden.addAll(ordenarPedidos(
                new ArrayList<>(porId.values()),
                random,
                true));

        Solucion s = new Solucion();
        s.setRutas(crearRutasVacias(c));
        insertarPedidos(s.getRutas(), orden, s.getPedidosNoAsignados(),
                c.respetarPosicionVehiculo());
        s.getRutas().forEach(Ruta::recalcular);
        return s;
    }
}