package pe.edu.pucp.sisrap.planificador.dominio.construccion;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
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
                voraz && c.respetarPosicionVehiculo()
                        ? ordenarParaConsolidacion(c.getPedidos())
                        : ordenarPedidos(c.getPedidos(), random, voraz),
                s.getPedidosNoAsignados(),
                false); // Construcción general; el flujo operativo aplica filtros SLA estrictos.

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

    /**
     * Orden operativo común para toda la planificación.
     * Primero vence el SLA absoluto más próximo; si dos pedidos vencen al mismo
     * instante, gana la categoría más prioritaria (4H, 8H, 12H, 18H, regular).
     * La llegada y el identificador hacen determinista el desempate final.
     */
    public static Comparator<Pedido> comparadorUrgencia() {
        return Comparator.comparing(Pedido::getFechaLimite)
                .thenComparing(Comparator.comparingInt(
                        (Pedido p) -> p.getPrioridad().ordinal()).reversed())
                .thenComparing(Pedido::getFechaLlegada)
                .thenComparing(Pedido::getIdPedido);
    }

    /** Dos fracciones del mismo cliente y coordenadas se atienden en una sola parada. */
    public static boolean mismaParada(Pedido a, Pedido b) {
        return a != null && b != null
                && java.util.Objects.equals(a.getIdCliente(), b.getIdCliente())
                && a.getUbicacion().getX() == b.getUbicacion().getX()
                && a.getUbicacion().getY() == b.getUbicacion().getY();
    }

    /** Indica si insertar el pedido aprovecha una parada que la ruta ya realiza. */
    public static boolean yaVisitaParada(Ruta ruta, Pedido pedido) {
        return ruta != null && pedido != null
                && ruta.getSecuenciaPedidos().stream().anyMatch(p -> mismaParada(p, pedido));
    }

    private record ClaveVentanaUrgencia(LocalDateTime ventana, int prioridad) { }
    private record ClaveDestino(String cliente, int x, int y) { }

    /**
     * Orden operativo para consolidar carga entre clientes cercanos en urgencia.
     * Dentro de una misma banda de cinco minutos y prioridad, intercala un bloque
     * de cada cliente antes de tomar el siguiente bloque del mismo cliente. Así,
     * los autos pueden completar sus 24 paquetes con 8+8+8 de distintos destinos,
     * en vez de agotar primero todas las fracciones de un único cliente.
     * Las bandas se recorren estrictamente por vencimiento y nivel de prioridad.
     */
    public static List<Pedido> ordenarParaConsolidacion(List<Pedido> pedidos) {
        if (pedidos == null || pedidos.isEmpty()) return List.of();
        Comparator<ClaveVentanaUrgencia> ordenVentanas =
                Comparator.comparing(ClaveVentanaUrgencia::ventana)
                        .thenComparing(Comparator.comparingInt(
                                ClaveVentanaUrgencia::prioridad).reversed());
        Map<ClaveVentanaUrgencia, Map<ClaveDestino, List<Pedido>>> grupos =
                new TreeMap<>(ordenVentanas);

        for (Pedido pedido : pedidos) {
            if (pedido == null) continue;
            LocalDateTime limite = pedido.getFechaLimite();
            LocalDateTime ventana = limite.withMinute((limite.getMinute() / 5) * 5)
                    .withSecond(0).withNano(0);
            ClaveVentanaUrgencia claveVentana = new ClaveVentanaUrgencia(
                    ventana, pedido.getPrioridad().ordinal());
            ClaveDestino destino = new ClaveDestino(
                    pedido.getIdCliente(), pedido.getUbicacion().getX(), pedido.getUbicacion().getY());
            grupos.computeIfAbsent(claveVentana, k -> new LinkedHashMap<>())
                    .computeIfAbsent(destino, k -> new ArrayList<>()).add(pedido);
        }

        List<Pedido> resultado = new ArrayList<>(pedidos.size());
        for (Map<ClaveDestino, List<Pedido>> destinos : grupos.values()) {
            List<Map.Entry<ClaveDestino, List<Pedido>>> colas = new ArrayList<>(destinos.entrySet());
            for (var cola : colas) {
                cola.getValue().sort(comparadorUrgencia());
            }
            colas.sort(Comparator
                    .comparing((Map.Entry<ClaveDestino, List<Pedido>> e) -> e.getValue().get(0).getFechaLimite())
                    .thenComparing(e -> e.getKey().cliente())
                    .thenComparingInt(e -> e.getKey().x())
                    .thenComparingInt(e -> e.getKey().y()));

            int maxPartes = colas.stream().mapToInt(e -> e.getValue().size()).max().orElse(0);
            for (int parte = 0; parte < maxPartes; parte++) {
                for (var cola : colas) {
                    if (parte < cola.getValue().size()) resultado.add(cola.getValue().get(parte));
                }
            }
        }
        return List.copyOf(resultado);
    }

    public static List<Pedido> ordenarPedidos(
            List<Pedido> pedidos,
            Random random,
            boolean voraz) {

        var copia = new ArrayList<>(pedidos);
        Collections.shuffle(copia, random);

        if (voraz) {
            copia.sort(comparadorUrgencia());
        }
        return copia;
    }

    /** Resultado reutilizable: evita calcular dos veces la misma holgura en un ciclo. */
    public record OrdenUrgencia(List<Pedido> pedidos, Map<Long, Double> margenes) {
        public OrdenUrgencia {
            pedidos = List.copyOf(pedidos);
            margenes = Map.copyOf(margenes);
        }
    }

    /** Par vehículo/almacén con la distancia fija precalculada para un contexto. */
    private record CandidatoHolgura(Vehiculo vehiculo, Almacen almacen,
                                    double distanciaVehiculoAlmacen) { }

    /** Clave compacta para reutilizar cotas cuando varios pedidos comparten zona y cantidad. */
    private record ClaveDemanda(int x, int y, int cantidad) { }

    /**
     * Evalúa cotas optimistas usando distancias vehículo-almacén precalculadas.
     * Solo sirve para ordenar/alertar; nunca autoriza un despacho.
     */
    public static final class EvaluadorHolgura {
        private final List<CandidatoHolgura> candidatos;
        private final LocalDateTime instante;
        private final ReglasPlanificacion reglas;
        private final Map<ClaveDemanda, Double> cacheHolgura = new HashMap<>();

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
            if (pedido == null) return Double.NEGATIVE_INFINITY;
            ClaveDemanda clave = new ClaveDemanda(pedido.getUbicacion().getX(),
                    pedido.getUbicacion().getY(), pedido.getCantidadQq());
            Double almacenado = cacheHolgura.get(clave);
            if (almacenado != null) return margenDesdeHoras(pedido, almacenado);

            // JornadaOperativa.avanzar es monótona: basta encontrar el menor
            // tiempo efectivo de viaje y aplicar una sola vez el calendario laboral.
            double mejorHorasEfectivas = Double.POSITIVE_INFINITY;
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
            cacheHolgura.put(clave, horasCalendario);
            return margenDesdeHoras(pedido, horasCalendario);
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

    /**
     * Prioridad operativa estricta: primero vence el plazo absoluto más próximo.
     * La holgura se conserva como diagnóstico, pero no desplaza un pedido cuyo
     * vencimiento es anterior. Si una ETA será tardía, el pedido sigue en cola.
     */
    public static OrdenUrgencia evaluarOrdenUrgencia(ContextoPlanificacion contexto) {
        EvaluadorHolgura evaluador = prepararEvaluadorHolgura(contexto);
        Map<Long, Double> margenes = new HashMap<>(contexto.getPedidos().size());
        for (Pedido pedido : contexto.getPedidos()) {
            margenes.put(pedido.getIdPedido(), evaluador.evaluar(pedido));
        }
        List<Pedido> ordenados = new ArrayList<>(contexto.getPedidos());
        ordenados.sort(comparadorUrgencia());
        return new OrdenUrgencia(ordenados, margenes);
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
                                    double incrementoCosto, double incrementoDistanciaKm,
                                    boolean nuevaParadaCliente, double tarifaPorKm,
                                    boolean reutilizaRuta, int capacidadResidual,
                                    int penalizacionStockIntermedio,
                                    double desplazamientoVacioNodos,
                                    double ocupacion, double duracion) { }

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

    private static CalidadInsercion evaluarInsercion(
            Ruta candidata, Ruta anterior, double costoBase, Pedido pedido) {
        ResumenPlazos base = resumirPlazos(anterior);
        ResumenPlazos nueva = resumirPlazos(candidata);
        int capacidad = Math.max(1, candidata.getVehiculo().getCapacidadPaquetes());
        boolean reutiliza = !anterior.getSecuenciaPedidos().isEmpty();
        // El inventario intermedio se conserva para los pedidos priorizados.
        // Un pedido regular usa primero el Central; solo consume stock intermedio
        // cuando no existe una alternativa central factible.
        int penalizacionStockIntermedio = !pedido.getPrioridad().esPriorizado()
                && candidata.getAlmacenOrigen().getCapacidadMaxima() != null ? 1 : 0;
        return new CalidadInsercion(
                nueva.pedidosTardios() - base.pedidosTardios(),
                nueva.retrasoTotal() - base.retrasoTotal(),
                candidata.getCostoTotal() - costoBase,
                candidata.getDistanciaTotalKm() - anterior.getDistanciaTotalKm(),
                !yaVisitaParada(anterior, pedido),
                candidata.getVehiculo().getCostoPorKm(),
                reutiliza,
                Math.max(0, capacidad - candidata.cargaTotal()),
                penalizacionStockIntermedio,
                !reutiliza
                        ? candidata.getVehiculo().getPosicionActual()
                                .distanciaManhattan(candidata.getAlmacenOrigen().getUbicacion())
                        : 0.0,
                (double) candidata.cargaTotal() / capacidad,
                candidata.getTiempoTotalHoras());
    }

    private static int compararInserciones(CalidadInsercion a, CalidadInsercion b,
                                           boolean modoOperativo) {
        int c = Integer.compare(a.tardanzaIncremental(), b.tardanzaIncremental());
        if (c != 0) return c;
        c = Double.compare(a.retrasoIncremental(), b.retrasoIncremental());
        if (c != 0) return c;
        if (modoOperativo) {
            // El costo marginal de la ruta completa es el criterio económico real.
            // No se usa el cociente tarifa/capacidad como sustituto: ese cociente
            // puede enviar 2 paquetes en un auto lejano aunque una bicicleta cercana
            // o una ruta ya abierta resulten más baratas en costo total.
            c = Double.compare(a.incrementoCosto(), b.incrementoCosto());
            if (c != 0) return c;
            c = Double.compare(a.incrementoDistanciaKm(), b.incrementoDistanciaKm());
            if (c != 0) return c;
            c = Boolean.compare(a.nuevaParadaCliente(), b.nuevaParadaCliente());
            if (c != 0) return c;
            if (!a.reutilizaRuta() && !b.reutilizaRuta()) {
                c = Double.compare(b.ocupacion(), a.ocupacion());
                if (c != 0) return c;
                c = Double.compare(a.desplazamientoVacioNodos(), b.desplazamientoVacioNodos());
                if (c != 0) return c;
                c = Integer.compare(a.penalizacionStockIntermedio(), b.penalizacionStockIntermedio());
                if (c != 0) return c;
            }
        } else {
            // Los escenarios experimentales conservan su criterio histórico best-fit.
            if (!a.reutilizaRuta() && !b.reutilizaRuta()) {
                c = Integer.compare(a.capacidadResidual(), b.capacidadResidual());
                if (c != 0) return c;
                c = Double.compare(a.desplazamientoVacioNodos(), b.desplazamientoVacioNodos());
                if (c != 0) return c;
                c = Integer.compare(a.penalizacionStockIntermedio(), b.penalizacionStockIntermedio());
                if (c != 0) return c;
            }
            c = Double.compare(a.incrementoCosto(), b.incrementoCosto());
            if (c != 0) return c;
        }
        // Si el costo marginal empata, conservar la ruta ya abierta.
        c = Boolean.compare(b.reutilizaRuta(), a.reutilizaRuta());
        if (c != 0) return c;
        c = Double.compare(b.ocupacion(), a.ocupacion());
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

    /**
     * Variante que permite elegir el modo de cumplimiento: cuando exigirSla es
     * true, una ETA tardía no se incorpora a la ruta y el pedido queda sin asignar.
     */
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

        boolean modoOperativo = !rutas.isEmpty() && rutas.get(0).isPasarPorAlmacenOrigen();
        List<Pedido> ordenTrabajo = modoOperativo ? ordenarParaConsolidacion(pedidos) : pedidos;
        int[] demandaSufijo = new int[ordenTrabajo.size() + 1];
        for (int i = ordenTrabajo.size() - 1; i >= 0; i--) {
            demandaSufijo[i] = Math.addExact(demandaSufijo[i + 1],
                    Math.max(0, ordenTrabajo.get(i).getCantidadQq()));
        }

        for (int indicePedido = 0; indicePedido < ordenTrabajo.size(); indicePedido++) {
            Pedido pedido = ordenTrabajo.get(indicePedido);
            int demandaRestante = Math.max(1, demandaSufijo[indicePedido]);
            if (System.nanoTime() >= finBusquedaNanos) {
                noAsignados.addAll(ordenTrabajo.subList(indicePedido, ordenTrabajo.size()));
                break;
            }
            Ruta mejorRuta = null;
            Almacen mejorAlmacen = null;
            CalidadInsercion mejorCalidad = null;
            int mejorPosicion = -1;

            boolean presupuestoAgotado = false;
            // Evaluar primero las rutas ya abiertas y luego las unidades nuevas
            // de menor capacidad a mayor. Esto hace determinista el best-fit y
            // evita que el presupuesto de búsqueda se consuma evaluando autos
            // antes de llegar a bicicletas/motos aptas para cargas pequeñas.
            List<Ruta> rutasOrdenadas = new ArrayList<>(rutas);
            if (modoOperativo) {
                // Orden de exploración por costo marginal geométrico aproximado.
                // La evaluación exacta (bloqueos, jornada, SLA y costo de ruta)
                // se realiza abajo; este orden solo evita agotar el presupuesto
                // examinando primero vehículos abiertos que requieren grandes desvíos.
                rutasOrdenadas.sort(Comparator
                        .comparingDouble((Ruta r) -> estimarCostoMarginalNodos(r, pedido))
                        .thenComparing((Ruta r) -> r.getSecuenciaPedidos().isEmpty())
                        .thenComparing(Comparator.comparingInt(
                                (Ruta r) -> r.getVehiculo().getCapacidadPaquetes()).reversed())
                        .thenComparing(r -> r.getVehiculo().getIdVehiculo()));
            } else {
                rutasOrdenadas.sort(Comparator
                        .comparing((Ruta r) -> r.getSecuenciaPedidos().isEmpty())
                        .thenComparingInt(r -> r.getVehiculo().getCapacidadPaquetes())
                        .thenComparingDouble(r -> r.getVehiculo().getCostoPorKm())
                        .thenComparing(r -> r.getVehiculo().getIdVehiculo()));
            }
            bucleRutas:
            for (Ruta ruta : rutasOrdenadas) {
                if (System.nanoTime() >= finBusquedaNanos) {
                    presupuestoAgotado = true;
                    break;
                }
                if (!ruta.getVehiculo().isDisponible()) continue;

                ruta.recalcular();
                int nuevaCarga = ruta.cargaTotal() + pedido.getCantidadQq();
                if (nuevaCarga > ruta.getVehiculo().getCapacidadPaquetes()) continue;

                List<Almacen> candidatos;
                if (!ruta.getSecuenciaPedidos().isEmpty()) {
                    // Una ruta que ya consolidó carga conserva su almacén de
                    // origen; no debe cambiar de punto de carga en cada inserción.
                    candidatos = List.of(ruta.getAlmacenOrigen());
                } else {
                    candidatos = (ruta.getAlmacenesCandidatos().isEmpty()
                            ? List.of(ruta.getAlmacenOrigen())
                            : ruta.getAlmacenesCandidatos()).stream()
                            .filter(Almacen::tieneStockDisponible)
                            .sorted(Comparator
                                    .comparingInt((Almacen a) -> ruta.getVehiculo()
                                            .getPosicionActual().distanciaManhattan(a.getUbicacion()))
                                    .thenComparing(Almacen::getIdAlmacen))
                            .toList();
                }

                for (Almacen almacen : candidatos) {
                    if (System.nanoTime() >= finBusquedaNanos) {
                        presupuestoAgotado = true;
                        break bucleRutas;
                    }
                    if (!puedeConsumirDesde(rutas, ruta, almacen, nuevaCarga)) continue;

                    // Probar todas las posiciones de visita: insertar siempre al
                    // final puede convertir una ruta consolidable en un nuevo despacho.
                    for (int posicion = 0; posicion <= ruta.getSecuenciaPedidos().size(); posicion++) {
                        if (System.nanoTime() >= finBusquedaNanos) {
                            presupuestoAgotado = true;
                            break bucleRutas;
                        }
                        Ruta candidata = ruta.copiar();
                        candidata.setAlmacenOrigen(almacen);
                        candidata.getSecuenciaPedidos().add(posicion, pedido);
                        candidata.recalcular();

                        // El modo estricto excluye cualquier inserción cuya ETA
                        // incumpla el plazo; el modo general conserva la ruta física.
                        if (candidata.isIntransitable() || candidata.isFueraDeTurno()) continue;
                        if (exigirSla && !ValidadorSla.cumplePlazos(candidata)) continue;

                        CalidadInsercion calidad = evaluarInsercion(
                                candidata, ruta, ruta.getCostoTotal(), pedido);
                        if (mejorCalidad == null
                                || compararInserciones(calidad, mejorCalidad, modoOperativo) < 0) {
                            mejorCalidad = calidad;
                            mejorRuta = ruta;
                            mejorAlmacen = almacen;
                            mejorPosicion = posicion;
                        }
                    }
                }
            }

            if (mejorRuta == null) {
                noAsignados.add(pedido);
            } else {
                mejorRuta.setAlmacenOrigen(mejorAlmacen);
                mejorRuta.getSecuenciaPedidos().add(mejorPosicion, pedido);
                mejorRuta.recalcular();
            }

            // Si se agotó el presupuesto durante la búsqueda de este pedido,
            // no se empieza a evaluar más trabajo caro en el mismo ciclo.
            if (presupuestoAgotado && indicePedido + 1 < ordenTrabajo.size()) {
                noAsignados.addAll(ordenTrabajo.subList(indicePedido + 1, ordenTrabajo.size()));
                break;
            }
        }
    }

    /**
     * Estimación Manhattan barata para ordenar la exploración operativa.
     * Rutas abiertas se valoran por el menor desvío de inserción; rutas vacías
     * incluyen acercamiento al almacén, tramo cargado y retorno más cercano.
     * No sustituye la evaluación exacta de Ruta ni decide por sí sola el despacho.
     */
    private static double estimarCostoMarginalNodos(Ruta ruta, Pedido pedido) {
        if (ruta == null || pedido == null || !ruta.getVehiculo().isDisponible()) {
            return Double.POSITIVE_INFINITY;
        }
        double tarifa = Math.max(0.0, ruta.getVehiculo().getCostoPorKm());
        var destino = pedido.getUbicacion();
        if (!ruta.getSecuenciaPedidos().isEmpty()) {
            List<Pedido> secuencia = ruta.getSecuenciaPedidos();
            var anterior = ruta.getAlmacenOrigen().getUbicacion();
            double mejor = Double.POSITIVE_INFINITY;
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
            return mejor * tarifa;
        }

        List<Almacen> almacenes = ruta.getAlmacenesCandidatos().isEmpty()
                ? List.of(ruta.getAlmacenOrigen()) : ruta.getAlmacenesCandidatos();
        double mejor = Double.POSITIVE_INFINITY;
        for (Almacen almacen : almacenes) {
            if (!almacen.tieneStockDisponible()) continue;
            double salida = ruta.getVehiculo().getPosicionActual()
                    .distanciaManhattan(almacen.getUbicacion());
            double cargado = almacen.getUbicacion().distanciaManhattan(destino);
            double retorno = almacenes.stream()
                    .filter(Almacen::tieneStockDisponible)
                    .mapToDouble(a -> destino.distanciaManhattan(a.getUbicacion()))
                    .min().orElse(0.0);
            mejor = Math.min(mejor, salida + cargado + retorno);
        }
        return mejor * tarifa;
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
                false); // Reparación general; la protección operativa exige SLA en su última barrera.
        s.getRutas().forEach(Ruta::recalcular);
        return s;
    }
}