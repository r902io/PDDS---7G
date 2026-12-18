package pe.edu.pucp.sisrap.planificador.dominio.algoritmo;


import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.time.Duration;
import java.time.LocalDateTime;

import pe.edu.pucp.sisrap.almacen.dominio.Almacen;
import pe.edu.pucp.sisrap.flota.dominio.Vehiculo;
import pe.edu.pucp.sisrap.parametros.dominio.ParametrosAlgoritmo;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.planificador.dominio.construccion.ConstructorVoraz;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ContextoPlanificacion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Individuo;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.PuntoConvergencia;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Ruta;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Solucion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ValidadorSla;
import pe.edu.pucp.sisrap.planificador.dominio.objetivo.FuncionObjetivo;

/*
   Algoritmo Genético
   un individuo = una lista de rutas
   cada ruta contiene la secuencia ordenada de pedidos que atiende.
*/
public class AlgoritmoGenetico implements IAlgoritmoPlanificacion{
    private final ParametrosAlgoritmo parametros;
    private final FuncionObjetivo funcionObjetivo;
    private final Random random;
    private List<Individuo> poblacion;
    private final List<PuntoConvergencia> traza = new ArrayList<>();
    private int evaluaciones;
    private ContextoPlanificacion contextoOperativo;
    private final long presupuestoOperativoMs;
    private long finBusqueda;
    private Individuo mejorOperativo;

    private boolean quedaTiempo() {
        return !Thread.currentThread().isInterrupted() && System.nanoTime() < finBusqueda;
    }
    private List<Pedido> urgentes = List.of();
    private final java.util.Map<Long, Integer> ordenUrgente = new java.util.HashMap<>();

    /** El flujo experimental conserva su selección y construcción originales. */
    private void prepararContexto(ContextoPlanificacion contexto) {
        contextoOperativo = contexto.respetarPosicionVehiculo() ? contexto : null;
        ordenUrgente.clear();
        if (contextoOperativo == null) return;
        urgentes = ConstructorVoraz.ordenarParaConsolidacion(contexto.getPedidos());
        for (int i = 0; i < urgentes.size(); i++) ordenUrgente.put(urgentes.get(i).getIdPedido(), i);
    }

    /**
     * Orden preliminar de vehículos: primero los que pueden cumplir el plazo y,
     * entre ellos, los de menor costo estimado. El orden solo acelera la búsqueda;
     * la selección definitiva sigue calculando la ruta completa y comparando
     * tardanzas y costo real.
     *
     * Antes se ordenaba exclusivamente por tiempo de viaje. Como la planificación
     * operativa tiene un presupuesto de ejecución acotado, el recorrido se agotaba al
     * evaluar autos/motos rápidos y muchas veces ni siquiera alcanzaba a evaluar
     * bicicletas, aunque estas pudieran cumplir un pedido de 36 horas por mucho
     * menos dinero.
     */
    private record PrioridadVehiculo(int indice, double retrasoEstimadoHoras,
                                     double costoEstimado, double tarifaPorKm,
                                     double llegadaEstimadaHoras,
                                     boolean rutaActiva, int capacidadResidual,
                                     int penalizacionStockIntermedio,
                                     double desplazamientoVacioNodos) { }

    private List<Integer> ordenarRutasPorPlazoYCosto(List<Ruta> rutas, Pedido pedido) {
        List<PrioridadVehiculo> prioridades = new ArrayList<>(rutas.size());
        for (int i = 0; i < rutas.size(); i++) {
            prioridades.add(estimarPrioridadVehiculo(i, rutas.get(i), pedido));
        }
        prioridades.sort((a, b) -> {
            boolean aCumple = a.retrasoEstimadoHoras() <= 1e-9;
            boolean bCumple = b.retrasoEstimadoHoras() <= 1e-9;
            int c = Boolean.compare(bCumple, aCumple); // factibles primero
            if (c != 0) return c;
            if (!aCumple) {
                // Cuando ningún candidato cumple, minimizar primero el retraso.
                c = Double.compare(a.retrasoEstimadoHoras(), b.retrasoEstimadoHoras());
                if (c != 0) return c;
            }

            // Costo total estimado antes de reutilizar una ruta o aplicar una
            // regla de ocupación. En rutas activas el estimado es el desvío
            // marginal; en unidades vacías es el costo del despacho completo.
            // Así no se manda un paquete a un vehículo lejano solo por estar abierto.
            c = Double.compare(a.costoEstimado(), b.costoEstimado());
            if (c != 0) return c;

            // Con costo equivalente, reutilizar primero evita activar otra unidad.
            // Entre unidades vacías, la ocupación posterior reserva capacidad
            // grande para cargas que realmente la necesitan.
            c = Boolean.compare(b.rutaActiva(), a.rutaActiva());
            if (c != 0) return c;
            if (!a.rutaActiva() && !b.rutaActiva()) {
                c = Integer.compare(a.capacidadResidual(), b.capacidadResidual());
                if (c != 0) return c;
            }
            c = Integer.compare(a.penalizacionStockIntermedio(), b.penalizacionStockIntermedio());
            if (c != 0) return c;
            if (!a.rutaActiva() && !b.rutaActiva()) {
                c = Double.compare(a.desplazamientoVacioNodos(), b.desplazamientoVacioNodos());
                if (c != 0) return c;
            }
            c = Double.compare(a.tarifaPorKm(), b.tarifaPorKm());
            if (c != 0) return c;
            c = Double.compare(a.llegadaEstimadaHoras(), b.llegadaEstimadaHoras());
            return c != 0 ? c : Integer.compare(a.indice(), b.indice());
        });
        return prioridades.stream().map(PrioridadVehiculo::indice).toList();
    }

    /** Estimación barata usada únicamente para decidir qué candidatos evaluar primero. */
    private PrioridadVehiculo estimarPrioridadVehiculo(int indice, Ruta ruta, Pedido pedido) {
        Vehiculo vehiculo = ruta.getVehiculo();
        if (!vehiculo.isDisponible()
                || ruta.cargaTotal() + pedido.getCantidadQq() > vehiculo.getCapacidadPaquetes()) {
            return new PrioridadVehiculo(indice, Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY, vehiculo.getCostoPorKm(), Double.POSITIVE_INFINITY,
                    !ruta.getSecuenciaPedidos().isEmpty(), Integer.MAX_VALUE,
                    Integer.MAX_VALUE, Double.POSITIVE_INFINITY);
        }

        double mejorRetraso = Double.POSITIVE_INFINITY;
        double mejorCosto = Double.POSITIVE_INFINITY;
        double mejorLlegada = Double.POSITIVE_INFINITY;
        double mejorDesplazamientoVacio = Double.POSITIVE_INFINITY;
        int mejorPenalizacionStockIntermedio = Integer.MAX_VALUE;
        double kmPorNodo = contextoOperativo.reglas().distanciaNodoKm();
        LocalDateTime instante = contextoOperativo.instante();

        if (ruta.getSecuenciaPedidos().isEmpty()) {
            for (Almacen almacen : contextoOperativo.getAlmacenes()) {
                if (!almacen.tieneStockDisponible()) continue;
                if (almacen.getCapacidadMaxima() != null
                        && (almacen.getStockActual() == null
                        || almacen.getStockActual() < pedido.getCantidadQq())) continue;

                double desplazamientoVacio = vehiculo.getPosicionActual()
                        .distanciaManhattan(almacen.getUbicacion());
                double nodosHastaPedido = desplazamientoVacio
                        + almacen.getUbicacion().distanciaManhattan(pedido.getUbicacion());
                double horasViaje = nodosHastaPedido * kmPorNodo / vehiculo.getVelocidadKmh();
                LocalDateTime llegada = JornadaOperativa.avanzar(instante, horasViaje);
                if (llegada.isBefore(pedido.getFechaLlegada())) llegada = pedido.getFechaLlegada();
                LocalDateTime instanteSla = contextoOperativo.reglas().servicioDentroPlazo()
                        ? JornadaOperativa.avanzar(llegada, contextoOperativo.reglas().servicioHoras())
                        : llegada;

                double retraso = Math.max(0.0, Duration.between(pedido.getFechaLimite(), instanteSla)
                        .toNanos() / 3_600_000_000_000.0);
                double distanciaTotalNodos = nodosHastaPedido;
                if (contextoOperativo.reglas().incluirRetorno()) {
                    double retorno = contextoOperativo.getAlmacenes().stream()
                            .filter(Almacen::tieneStockDisponible)
                            .mapToDouble(a -> pedido.getUbicacion().distanciaManhattan(a.getUbicacion()))
                            .min().orElse(0.0);
                    distanciaTotalNodos += retorno;
                }
                double costo = distanciaTotalNodos * kmPorNodo * vehiculo.getCostoPorKm();
                double llegadaHoras = Duration.between(instante, instanteSla)
                        .toNanos() / 3_600_000_000_000.0;
                int penalizacionStockIntermedio = !pedido.getPrioridad().esPriorizado()
                        && almacen.getCapacidadMaxima() != null ? 1 : 0;
                if (compararPrioridad(retraso, desplazamientoVacio, costo, llegadaHoras,
                        penalizacionStockIntermedio, mejorRetraso, mejorDesplazamientoVacio,
                        mejorCosto, mejorLlegada, mejorPenalizacionStockIntermedio) < 0) {
                    mejorRetraso = retraso;
                    mejorDesplazamientoVacio = desplazamientoVacio;
                    mejorCosto = costo;
                    mejorLlegada = llegadaHoras;
                    mejorPenalizacionStockIntermedio = penalizacionStockIntermedio;
                }
            }
        } else {
            // Para una ruta ya ocupada se estima el costo marginal de insertar
            // el nuevo pedido en cada posición de la secuencia actual. También
            // se conserva el retraso que ya acumulan los pedidos de esa ruta.
            ruta.recalcular();
            List<Pedido> secuencia = ruta.getSecuenciaPedidos();
            Almacen origen = ruta.getAlmacenOrigen();
            for (int posicion = 0; posicion <= secuencia.size(); posicion++) {
                LocalDateTime momento = instante;
                pe.edu.pucp.sisrap.geografia.dominio.Nodo anterior = ruta.isPasarPorAlmacenOrigen()
                        ? origen.getUbicacion() : ruta.getPosicionInicio();
                double distanciaPrefijoNodos = 0.0;
                if (ruta.isPasarPorAlmacenOrigen()) {
                    double tramoInicial = ruta.getPosicionInicio().distanciaManhattan(origen.getUbicacion());
                    distanciaPrefijoNodos += tramoInicial;
                    momento = JornadaOperativa.avanzar(momento,
                            tramoInicial * kmPorNodo / vehiculo.getVelocidadKmh());
                }
                for (int j = 0; j < posicion; j++) {
                    Pedido previo = secuencia.get(j);
                    double tramo = anterior.distanciaManhattan(previo.getUbicacion());
                    distanciaPrefijoNodos += tramo;
                    momento = JornadaOperativa.avanzar(momento,
                            tramo * kmPorNodo / vehiculo.getVelocidadKmh());
                    if (momento.isBefore(previo.getFechaLlegada())) momento = previo.getFechaLlegada();
                    momento = JornadaOperativa.avanzar(momento, contextoOperativo.reglas().servicioHoras());
                    anterior = previo.getUbicacion();
                }
                double tramoNuevo = anterior.distanciaManhattan(pedido.getUbicacion());
                LocalDateTime llegada = JornadaOperativa.avanzar(momento,
                        tramoNuevo * kmPorNodo / vehiculo.getVelocidadKmh());
                if (llegada.isBefore(pedido.getFechaLlegada())) llegada = pedido.getFechaLlegada();
                LocalDateTime instanteSla = contextoOperativo.reglas().servicioDentroPlazo()
                        ? JornadaOperativa.avanzar(llegada, contextoOperativo.reglas().servicioHoras())
                        : llegada;
                // Para ordenar candidatos solo se mide el retraso marginal
                // del pedido nuevo; no se castiga otra vez a rutas que ya
                // tenían entregas tardías antes de esta inserción.
                double retraso = Math.max(0.0, Duration.between(pedido.getFechaLimite(), instanteSla)
                        .toNanos() / 3_600_000_000_000.0);

                pe.edu.pucp.sisrap.geografia.dominio.Nodo siguiente = posicion < secuencia.size()
                        ? secuencia.get(posicion).getUbicacion()
                        : contextoOperativo.reglas().incluirRetorno()
                            ? ruta.getAlmacenRetorno().getUbicacion() : null;
                double deltaNodos = tramoNuevo;
                if (siguiente != null) {
                    deltaNodos += pedido.getUbicacion().distanciaManhattan(siguiente)
                            - anterior.distanciaManhattan(siguiente);
                }
                double costo = deltaNodos * kmPorNodo * vehiculo.getCostoPorKm();
                double llegadaHoras = Duration.between(instante, instanteSla)
                        .toNanos() / 3_600_000_000_000.0;
                int penalizacionStockIntermedio = !pedido.getPrioridad().esPriorizado()
                        && origen.getCapacidadMaxima() != null ? 1 : 0;
                if (compararPrioridad(retraso, 0.0, costo, llegadaHoras,
                        penalizacionStockIntermedio, mejorRetraso, mejorDesplazamientoVacio,
                        mejorCosto, mejorLlegada, mejorPenalizacionStockIntermedio) < 0) {
                    mejorRetraso = retraso;
                    mejorDesplazamientoVacio = 0.0;
                    mejorCosto = costo;
                    mejorLlegada = llegadaHoras;
                    mejorPenalizacionStockIntermedio = penalizacionStockIntermedio;
                }
            }
        }

        if (!Double.isFinite(mejorRetraso)) {
            return new PrioridadVehiculo(indice, Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY, vehiculo.getCostoPorKm(), Double.POSITIVE_INFINITY,
                    !ruta.getSecuenciaPedidos().isEmpty(), Integer.MAX_VALUE,
                    Integer.MAX_VALUE, Double.POSITIVE_INFINITY);
        }
        boolean rutaActiva = !ruta.getSecuenciaPedidos().isEmpty();
        int capacidadResidual = rutaActiva ? 0 : Math.max(0,
                vehiculo.getCapacidadPaquetes() - pedido.getCantidadQq());
        return new PrioridadVehiculo(indice, mejorRetraso, mejorCosto,
                vehiculo.getCostoPorKm(), mejorLlegada,
                rutaActiva, capacidadResidual, mejorPenalizacionStockIntermedio,
                mejorDesplazamientoVacio);
    }

    private static int compararPrioridad(double retrasoA, double desplazamientoA,
                                         double costoA, double llegadaA, int penalizacionStockA,
                                         double retrasoB, double desplazamientoB,
                                         double costoB, double llegadaB, int penalizacionStockB) {
        boolean cumpleA = retrasoA <= 1e-9;
        boolean cumpleB = retrasoB <= 1e-9;
        int c = Boolean.compare(cumpleB, cumpleA);
        if (c != 0) return c;
        if (!cumpleA) {
            c = Double.compare(retrasoA, retrasoB);
            if (c != 0) return c;
        }
        // Evitar desplazamientos vacíos: una unidad que ya está en un almacén
        // con stock debe cargar allí antes de viajar a otro punto. Entre
        // alternativas igual de próximas, los pedidos regulares preservan
        // inventario intermedio y prefieren el Central de stock ilimitado.
        c = Double.compare(desplazamientoA, desplazamientoB);
        if (c != 0) return c;
        c = Integer.compare(penalizacionStockA, penalizacionStockB);
        if (c != 0) return c;
        c = Double.compare(costoA, costoB);
        return c != 0 ? c : Double.compare(llegadaA, llegadaB);
    }

    private record ResumenPlazos(int pedidosTardios, double retrasoTotal) { }

    private static ResumenPlazos resumirPlazos(Ruta ruta) {
        int tardios = 0;
        double retraso = 0.0;
        for (int i = 0; i < ruta.getSecuenciaPedidos().size(); i++) {
            double demora = ruta.retrasoDe(i);
            if (!Double.isFinite(demora) || demora >= 1.0e10) {
                tardios++;
                retraso += 1_000_000.0;
            } else if (demora > 1e-9) {
                tardios++;
                retraso += demora;
            }
        }
        return new ResumenPlazos(tardios, retraso);
    }

    /**
     * Inserta un pedido evaluando posiciones reales de la ruta. Entre alternativas
     * con el mismo resultado de plazos y costo, prefiere reutilizar una unidad ya
     * activada y, si debe abrir otra ruta, la unidad con capacidad más ajustada.
     */
    private boolean insertarSeguro(Solucion solucion, Pedido pedido) {
        Ruta mejorRuta = null;
        int indiceMejor = -1;
        double mejorLlegada = Double.POSITIVE_INFINITY;
        double mejorDuracion = Double.POSITIVE_INFINITY;
        double menorIncrementoCosto = Double.POSITIVE_INFINITY;
        double menorIncrementoDistanciaKm = Double.POSITIVE_INFINITY;
        boolean menorNuevaParadaCliente = true;
        double menorTarifaPorKm = Double.POSITIVE_INFINITY;
        double menorRetrasoIncremental = Double.POSITIVE_INFINITY;
        double menorDesplazamientoVacio = Double.POSITIVE_INFINITY;
        double mayorOcupacionPosterior = -1.0;
        int menorTardanzaIncremental = Integer.MAX_VALUE;
        int menorActivacion = Integer.MAX_VALUE;
        int menorPenalizacionStockIntermedio = Integer.MAX_VALUE;

        List<Ruta> rutas = solucion.getRutas();
        List<Integer> indices = ordenarRutasPorPlazoYCosto(rutas, pedido);
        Set<String> vaciasEquivalentes = new HashSet<>();

        for (int ri : indices) {
            if (!quedaTiempo()) break;
            Ruta actual = rutas.get(ri);
            Vehiculo vehiculo = actual.getVehiculo();
            if (!vehiculo.isDisponible()
                    || actual.cargaTotal() + pedido.getCantidadQq() > vehiculo.getCapacidadPaquetes()) {
                continue;
            }

            // Solo se omiten unidades vacías estrictamente equivalentes para no
            // recalcular la misma alternativa varias veces en esta inserción.
            if (actual.getSecuenciaPedidos().isEmpty()) {
                String clave = vehiculo.getCapacidadPaquetes() + ":" + vehiculo.getVelocidadKmh() + ":"
                        + vehiculo.getPosicionActual().getX() + "," + vehiculo.getPosicionActual().getY() + ":"
                        + contextoOperativo.disponibleHasta().get(vehiculo.getIdVehiculo()) + ":"
                        + vehiculo.getCostoPorKm();
                if (!vaciasEquivalentes.add(clave)) continue;
            }

            actual.setNodosBloqueados(contextoOperativo.nodosBloqueados());
            actual.setCalendarioBloqueos(contextoOperativo.calendarioBloqueos());
            actual.setDisponibleHasta(contextoOperativo.disponibleHasta().get(vehiculo.getIdVehiculo()));
            actual.recalcular();
            double costoActual = actual.getCostoTotal();
            ResumenPlazos plazosBase = resumirPlazos(actual);

            List<Almacen> almacenesOrdenados;
            if (!actual.getSecuenciaPedidos().isEmpty()) {
                // Una ruta que ya tiene carga conserva su almacén de salida.
                almacenesOrdenados = List.of(actual.getAlmacenOrigen());
            } else {
                almacenesOrdenados = contextoOperativo.getAlmacenes().stream()
                        .filter(Almacen::tieneStockDisponible)
                        .sorted(Comparator
                                .comparingInt((Almacen a) -> vehiculo.getPosicionActual()
                                        .distanciaManhattan(a.getUbicacion()))
                                .thenComparingDouble(a -> a.getUbicacion()
                                        .distanciaManhattan(pedido.getUbicacion()))
                                .thenComparing(Almacen::getIdAlmacen))
                        .toList();
            }

            for (Almacen almacen : almacenesOrdenados) {
                if (!quedaTiempo()) break;
                int consumo = actual.cargaTotal() + pedido.getCantidadQq();
                for (int j = 0; j < rutas.size(); j++) {
                    if (j != ri && rutas.get(j).getAlmacenOrigen().getIdAlmacen()
                            .equals(almacen.getIdAlmacen())) {
                        consumo += rutas.get(j).cargaTotal();
                    }
                }
                if (almacen.getCapacidadMaxima() != null
                        && (almacen.getStockActual() == null || consumo > almacen.getStockActual())) {
                    continue;
                }

                List<Pedido> secuenciaBase = actual.getSecuenciaPedidos();
                // Probar todas las posiciones. Ordenar únicamente por vencimiento
                // ocultaba inserciones geográficamente más eficientes y obligaba
                // a abrir vehículos nuevos cuando una ruta existente sí podía recibir
                // el pedido en otra posición.
                for (int posicion = 0; posicion <= secuenciaBase.size() && quedaTiempo(); posicion++) {
                    List<Pedido> secuenciaCandidata = new ArrayList<>(secuenciaBase);
                    secuenciaCandidata.add(posicion, pedido);

                    Ruta candidata = actual.copiar();
                    candidata.setAlmacenOrigen(almacen);
                    candidata.setNodosBloqueados(contextoOperativo.nodosBloqueados());
                    candidata.setCalendarioBloqueos(contextoOperativo.calendarioBloqueos());
                    candidata.setDisponibleHasta(contextoOperativo.disponibleHasta()
                            .get(vehiculo.getIdVehiculo()));
                    candidata.getSecuenciaPedidos().clear();
                    candidata.getSecuenciaPedidos().addAll(secuenciaCandidata);
                    candidata.recalcular();

                    Ruta retornoMejor = contextoOperativo.reglas().incluirRetorno() ? null : candidata;
                    double duracionRetorno = Double.POSITIVE_INFINITY;
                    if (contextoOperativo.reglas().incluirRetorno()) {
                        for (Almacen retorno : contextoOperativo.getAlmacenes()) {
                            if (!quedaTiempo()) break;
                            if (!retorno.tieneStockDisponible()) continue;
                            if (retorno.getCapacidadMaxima() != null) {
                                int usado = candidata.getAlmacenOrigen().getIdAlmacen()
                                        .equals(retorno.getIdAlmacen()) ? candidata.cargaTotal() : 0;
                                for (int j = 0; j < rutas.size(); j++) {
                                    if (j != ri && rutas.get(j).getAlmacenOrigen().getIdAlmacen()
                                            .equals(retorno.getIdAlmacen())) {
                                        usado += rutas.get(j).cargaTotal();
                                    }
                                }
                                if (retorno.getStockActual() == null || retorno.getStockActual() <= usado) {
                                    continue;
                                }
                            }
                            Ruta pruebaRetorno = candidata.copiar();
                            pruebaRetorno.setAlmacenRetorno(retorno);
                            pruebaRetorno.recalcular();
                            if (!pruebaRetorno.isIntransitable()
                                    && pruebaRetorno.getTiempoTotalHoras() < duracionRetorno) {
                                retornoMejor = pruebaRetorno;
                                duracionRetorno = pruebaRetorno.getTiempoTotalHoras();
                            }
                        }
                    }
                    if (retornoMejor == null) continue;
                    candidata = retornoMejor;
                    if (candidata.isIntransitable() || candidata.isFueraDeTurno()) continue;
                    // El planificador operativo no debe proponer una ruta que ya
                    // proyecta incumplimientos. Si ningún vehículo puede cumplir,
                    // el pedido queda pendiente para reintento/diagnóstico; no se
                    // consume una unidad con una asignación tardía conocida.
                    if (!ValidadorSla.cumplePlazos(candidata)) continue;

                    ResumenPlazos plazosCandidata = resumirPlazos(candidata);
                    int tardanzaIncremental = plazosCandidata.pedidosTardios()
                            - plazosBase.pedidosTardios();
                    double retrasoIncremental = plazosCandidata.retrasoTotal()
                            - plazosBase.retrasoTotal();
                    double llegada = candidata.horaLlegadaDe(posicion);
                    double duracion = candidata.getTiempoTotalHoras();
                    double incrementoCosto = candidata.getCostoTotal() - costoActual;
                    double incrementoDistanciaKm = candidata.getDistanciaTotalKm()
                            - actual.getDistanciaTotalKm();
                    boolean nuevaParadaCliente = !ConstructorVoraz.yaVisitaParada(actual, pedido);
                    int activacion = secuenciaBase.isEmpty() ? 1 : 0;
                    double desplazamientoVacio = activacion == 1
                            ? vehiculo.getPosicionActual().distanciaManhattan(almacen.getUbicacion())
                            : 0.0;
                    double ocupacion = (double) candidata.cargaTotal()
                            / Math.max(1, vehiculo.getCapacidadPaquetes());
                    int comparacion = Integer.compare(tardanzaIncremental, menorTardanzaIncremental);
                    if (comparacion == 0) {
                        comparacion = Double.compare(retrasoIncremental, menorRetrasoIncremental);
                    }
                    // El costo marginal real de la ruta se compara antes de
                    // preferir una unidad ya abierta. Esto evita detours costosos
                    // que solo llenan los últimos 2-4 espacios de un vehículo.
                    if (comparacion == 0) {
                        comparacion = Double.compare(incrementoCosto, menorIncrementoCosto);
                    }
                    if (comparacion == 0) {
                        comparacion = Double.compare(incrementoDistanciaKm, menorIncrementoDistanciaKm);
                    }
                    // Si costo y kilómetros empatan, evitar abrir una segunda visita
                    // del mismo cliente desde otro vehículo: cada vehículo incurre
                    // en una hora de atención por destinatario.
                    if (comparacion == 0) {
                        comparacion = Boolean.compare(nuevaParadaCliente, menorNuevaParadaCliente);
                    }
                    int penalizacionStockIntermedio = !pedido.getPrioridad().esPriorizado()
                            && almacen.getCapacidadMaxima() != null ? 1 : 0;
                    // Si el costo empata, se evita activar otra unidad; luego se
                    // desempata por capacidad aprovechada, stock y desplazamiento vacío.
                    if (comparacion == 0) {
                        comparacion = Integer.compare(activacion, menorActivacion);
                    }
                    if (comparacion == 0 && activacion == 1) {
                        comparacion = Double.compare(mayorOcupacionPosterior, ocupacion);
                    }
                    if (comparacion == 0 && activacion == 1) {
                        comparacion = Integer.compare(penalizacionStockIntermedio,
                                menorPenalizacionStockIntermedio);
                    }
                    if (comparacion == 0 && activacion == 1) {
                        comparacion = Double.compare(desplazamientoVacio, menorDesplazamientoVacio);
                    }
                    if (comparacion == 0) comparacion = Double.compare(
                            mayorOcupacionPosterior, ocupacion);
                    if (comparacion == 0) comparacion = Double.compare(
                            candidata.getVehiculo().getCostoPorKm(), menorTarifaPorKm);
                    if (comparacion == 0) comparacion = Double.compare(duracion, mejorDuracion);
                    if (comparacion == 0) comparacion = Double.compare(llegada, mejorLlegada);

                    if (mejorRuta == null || comparacion < 0) {
                        mejorRuta = candidata;
                        indiceMejor = ri;
                        menorTardanzaIncremental = tardanzaIncremental;
                        menorRetrasoIncremental = retrasoIncremental;
                        menorIncrementoCosto = incrementoCosto;
                        menorIncrementoDistanciaKm = incrementoDistanciaKm;
                        menorNuevaParadaCliente = nuevaParadaCliente;
                        menorActivacion = activacion;
                        menorPenalizacionStockIntermedio = penalizacionStockIntermedio;
                        mayorOcupacionPosterior = ocupacion;
                        menorTarifaPorKm = candidata.getVehiculo().getCostoPorKm();
                        menorDesplazamientoVacio = desplazamientoVacio;
                        mejorLlegada = llegada;
                        mejorDuracion = duracion;
                    }
                }
            }
        }

        if (mejorRuta == null) return false;
        rutas.set(indiceMejor, mejorRuta);
        solucion.getPedidosNoAsignados().removeIf(p -> p.getIdPedido().equals(pedido.getIdPedido()));
        return true;
    }

    private Solucion construirSeguro(List<Pedido> orden) {
        Solucion solucion = new Solucion();
        solucion.setRutas(ConstructorVoraz.crearRutasVacias(contextoOperativo));
        solucion.setPedidosNoAsignados(new ArrayList<>(contextoOperativo.getPedidos()));
        Set<Long> insertados = new HashSet<>();
        for (Pedido pedido : orden) {
            if (!quedaTiempo()) break;
            if (insertados.add(pedido.getIdPedido())) insertarSeguro(solucion, pedido);
        }
        return solucion;
    }

    private Solucion construirUrgente() { return construirSeguro(urgentes); }

    /** Cambia la asignación de un pedido para liberar una opción para otro sin ruta. */
    private Solucion recuperarPendientes(Solucion base) {
        Solucion mejor = base;
        for (Pedido pendiente : urgentes) {
            if (!quedaTiempo()) break;
            if (mejor.getPedidosNoAsignados().stream().noneMatch(p -> p.getIdPedido().equals(pendiente.getIdPedido())))
                continue;
            Solucion directa = mejor.copiar();
            if (insertarSeguro(directa, pendiente)) { mejor = directa; continue; }
            List<Pedido> asignados = mejor.getRutas().stream()
                    .flatMap(r -> r.getSecuenciaPedidos().stream()).toList();
            for (Pedido desplazado : asignados) {
                if (!quedaTiempo()) break;
                Solucion candidata = mejor.copiar();
                for (Ruta ruta : candidata.getRutas())
                    ruta.getSecuenciaPedidos().removeIf(p -> p.getIdPedido().equals(desplazado.getIdPedido()));
                candidata.getPedidosNoAsignados().add(desplazado);
                if (insertarSeguro(candidata, pendiente) && insertarSeguro(candidata, desplazado)) {
                    mejor = candidata;
                    break;
                }
            }
        }
        return mejor;
    }

    /**
     * Conserva el orden de visita elegido por las inserciones de menor costo.
     * Los plazos se vuelven a evaluar sobre la ruta completa; no se fuerza EDD,
     * porque esa ordenación puede deshacer una secuencia factible y económica.
     */
    private void normalizarOrdenPorVencimiento(Solucion solucion) {
        for (Ruta ruta : solucion.getRutas()) ruta.recalcular();
    }

    private Individuo evaluarOperativo(Solucion solucion) {
        normalizarOrdenPorVencimiento(solucion);
        double valor = funcionObjetivo.calcular(solucion);
        evaluaciones++;
        Individuo individuo = new Individuo(solucion);
        individuo.setFitness(valor);
        if (mejorOperativo == null || comparar(individuo, mejorOperativo) < 0)
            mejorOperativo = individuo.copiar();
        return individuo;
    }

    private List<Pedido> ordenHeredado(Solucion solucion) {
        java.util.Map<Long, Pedido> vigentes = new java.util.LinkedHashMap<>();
        urgentes.forEach(p -> vigentes.put(p.getIdPedido(), p));
        List<Pedido> orden = new ArrayList<>();
        for (Ruta ruta : solucion.getRutas()) for (Pedido previo : ruta.getSecuenciaPedidos()) {
            Pedido actual = vigentes.remove(previo.getIdPedido());
            if (actual != null) orden.add(actual);
        }
        // Conserva primero el orden de visita de las rutas heredadas. Los pedidos
        // nuevos/faltantes mantienen el orden EDD que ya tienen en urgentes.
        orden.addAll(vigentes.values());
        return orden;
    }

    private Solucion planificarOperacion(ContextoPlanificacion contexto, Solucion anterior) {
        finBusqueda = System.nanoTime() + presupuestoOperativoMs * 1_000_000L;
        prepararContexto(contexto);
        funcionObjetivo.actualizarContexto(contexto);
        evaluaciones = 0; traza.clear(); mejorOperativo = null;
        poblacion = new ArrayList<>();
        // Incluso sin tiempo disponible se conserva un resultado seguro y la lista completa de pendientes.
        Solucion inicial = construirUrgente();
        poblacion.add(evaluarOperativo(inicial));
        if (quedaTiempo()) poblacion.add(evaluarOperativo(recuperarPendientes(inicial.copiar())));
        if (anterior != null && quedaTiempo())
            poblacion.add(evaluarOperativo(construirSeguro(ordenHeredado(anterior))));
        while (poblacion.size() < parametros.tamanioPoblacion && quedaTiempo()) {
            List<Pedido> orden = new ArrayList<>(urgentes);
            if (poblacion.size() == 2) orden.sort(java.util.Comparator.comparing(Pedido::getFechaLimite)
                    .thenComparing(Pedido::getIdPedido));
            else java.util.Collections.shuffle(orden, random);
            poblacion.add(evaluarOperativo(construirSeguro(orden)));
        }
        traza.add(new PuntoConvergencia(0, evaluaciones, mejorOperativo.getFitness()));
        for (int generacion = 1; generacion <= parametros.numGeneraciones && quedaTiempo(); generacion++) {
            poblacion.sort(this::comparar);
            List<Individuo> nueva = new ArrayList<>();
            for (int i = 0; i < Math.min(parametros.elitismo, poblacion.size()); i++)
                nueva.add(poblacion.get(i).copiar());
            while (nueva.size() < parametros.tamanioPoblacion && quedaTiempo()) {
                List<Pedido> primero = ordenHeredado(seleccionTorneo().getCromosoma());
                List<Pedido> segundo = ordenHeredado(seleccionTorneo().getCromosoma());
                List<Pedido> orden = new ArrayList<>();
                Set<Long> ids = new HashSet<>();
                int corte = random.nextDouble() < parametros.probCruzamiento
                        ? random.nextInt(primero.size() + 1) : primero.size();
                for (int i = 0; i < corte; i++) { orden.add(primero.get(i)); ids.add(primero.get(i).getIdPedido()); }
                for (Pedido pedido : segundo) if (ids.add(pedido.getIdPedido())) orden.add(pedido);
                if (orden.size() > 1 && random.nextDouble() < parametros.probMutacion)
                    java.util.Collections.swap(orden, random.nextInt(orden.size()), random.nextInt(orden.size()));
                Solucion hijo = construirSeguro(orden);
                // Un candidato incompleto por agotamiento del tiempo no sustituye al mejor conservado.
                if (quedaTiempo()) hijo = recuperarPendientes(hijo);
                nueva.add(evaluarOperativo(hijo));
            }
            poblacion = nueva;
            traza.add(new PuntoConvergencia(generacion, evaluaciones, mejorOperativo.getFitness()));
        }
        return mejorOperativo.getCromosoma().copiar();
    }

    /** Ambos metaheurísticos usan exactamente la misma comparación lexicográfica. */
    private int comparar(Individuo a, Individuo b) {
        return funcionObjetivo.comparar(a.getCromosoma(), b.getCromosoma());
    }
    public List<PuntoConvergencia> getConvergencia(){ return List.copyOf(traza); }

    public AlgoritmoGenetico(ParametrosAlgoritmo parametros, FuncionObjetivo funcionObjetivo) {
        this(parametros, funcionObjetivo, 1000L);
    }

    /** Presupuesto cooperativo exclusivo del modo operativo; el experimento conserva sus iteraciones. */
    public AlgoritmoGenetico(ParametrosAlgoritmo parametros, FuncionObjetivo funcionObjetivo,
                             long presupuestoOperativoMs) {
        if (presupuestoOperativoMs < 1 || presupuestoOperativoMs > 60000)
            throw new IllegalArgumentException("El presupuesto operativo debe estar entre 1 y 60000 ms");
        this.presupuestoOperativoMs = presupuestoOperativoMs;
        this.parametros = parametros;
        this.funcionObjetivo = funcionObjetivo;
        this.random = (parametros.semillaAleatoria != null)
                ? new Random(parametros.semillaAleatoria)
                : new Random();
    }

    @Override
    public Solucion planificar(ContextoPlanificacion contexto) {
        if (contexto.respetarPosicionVehiculo()) return planificarOperacion(contexto, null);
        prepararContexto(contexto);
        poblacion = new ArrayList<>();
        for (int i = 0; i < parametros.tamanioPoblacion; i++) {
            boolean sesgoVoraz = (i < Math.ceil(parametros.tamanioPoblacion * parametros.proporcionVoraz));
            Solucion base = contextoOperativo != null && (i == 0 || sesgoVoraz)
                    ? construirUrgente() : ConstructorVoraz.construir(contexto, random, sesgoVoraz);
            poblacion.add(new Individuo(base));
        }

        return ejecutarEvolucion();
    }

    @Override
    public Solucion replanificar(Solucion solucionActual, ContextoPlanificacion contextoActualizado) {
        if (contextoActualizado.respetarPosicionVehiculo()) return planificarOperacion(contextoActualizado, solucionActual);
        prepararContexto(contextoActualizado);
        // Semilla la población con la solución actual más variantes perturbadas.
        poblacion = new ArrayList<>();
        Solucion base = repararSolucion(solucionActual, contextoActualizado);
        poblacion.add(new Individuo(base));

        for (int i = 1; i < parametros.tamanioPoblacion; i++) {
            Solucion variante = contextoOperativo != null && i == 1 ? construirUrgente() : base.copiar();
            if (contextoOperativo == null || i != 1) mutar(variante);
            poblacion.add(new Individuo(variante));
        }

        return ejecutarEvolucion();
    }

    private Solucion ejecutarEvolucion() {
        evaluaciones=0; traza.clear();
        evaluarPoblacion();
        registrar(0);

        for (int gen = 0; gen < parametros.numGeneraciones; gen++) {
            poblacion.sort(this::comparar);

            List<Individuo> nuevaPoblacion = new ArrayList<>();
            for (int i = 0; i < parametros.elitismo; i++) {
                nuevaPoblacion.add(poblacion.get(i).copiar());
            }

            while (nuevaPoblacion.size() < parametros.tamanioPoblacion) {
                Individuo padre1 = seleccionTorneo();
                Individuo padre2 = seleccionTorneo();

                Solucion hijoSolucion = (random.nextDouble() < parametros.probCruzamiento)
                        ? cruzar(padre1.getCromosoma(), padre2.getCromosoma())
                        : padre1.getCromosoma().copiar();

                Individuo hijo = new Individuo(hijoSolucion);

                if (random.nextDouble() < parametros.probMutacion) {
                    mutar(hijo.getCromosoma());
                }

                nuevaPoblacion.add(hijo);
            }

            poblacion = nuevaPoblacion;
            evaluarPoblacion();
            registrar(gen + 1);
        }

        poblacion.sort(this::comparar);
        return poblacion.get(0).getCromosoma();
    }

    // Operadores genéticos
    private void evaluarPoblacion() {
        for (Individuo ind : poblacion) {
            evaluaciones++;
            double valor = funcionObjetivo.calcular(ind.getCromosoma());
            ind.setFitness(valor);
        }
    }

    private Individuo seleccionTorneo() {
        Individuo mejor = poblacion.get(random.nextInt(poblacion.size()));
        for (int i = 1; i < parametros.tamanioTorneo; i++) {
            Individuo candidato = poblacion.get(random.nextInt(poblacion.size()));
            if (comparar(candidato, mejor) < 0) {
                mejor = candidato;
            }
        }
        return mejor;
    }

    /*
        Cruzamiento: para cada vehículo, hereda la secuencia de uno de los dos padres. 
        Luego repara duplicados y pedidos faltantes para mantener la solución consistente.
    */
    private Solucion cruzar(Solucion padre1, Solucion padre2) {
        Solucion hijo = new Solucion();
        List<Ruta> rutasHijo = new ArrayList<>();

        for (int i = 0; i < padre1.getRutas().size(); i++) {
            Ruta origen = (random.nextBoolean() ? padre1 : padre2).getRutas().get(i);
            Ruta copia = origen.copiar();
            rutasHijo.add(copia);
        }
        hijo.setRutas(rutasHijo);

        repararDuplicadosYFaltantes(hijo, todosLosPedidos(padre1));
        return hijo;
    }

    private List<Pedido> todosLosPedidos(Solucion solucion) {
        List<Pedido> todos = new ArrayList<>();
        for (Ruta r : solucion.getRutas()) todos.addAll(r.getSecuenciaPedidos());
        todos.addAll(solucion.getPedidosNoAsignados());
        return todos;
    }

    // Elimina pedidos duplicados entre rutas y reinserta los que quedaron sin asignar
    private void repararDuplicadosYFaltantes(Solucion solucion, List<Pedido> universoPedidos) {
        Set<Long> vistos = new HashSet<>();
        for (Ruta ruta : solucion.getRutas()) {
            ruta.getSecuenciaPedidos().removeIf(p -> !vistos.add(p.getIdPedido()));
        }

        List<Pedido> faltantes = new ArrayList<>();
        for (Pedido p : universoPedidos) {
            if (!vistos.contains(p.getIdPedido())) {
                faltantes.add(p);
                vistos.add(p.getIdPedido());
            }
        }

        List<Pedido> faltantesOrdenados = contextoOperativo == null
                ? ConstructorVoraz.ordenarPedidos(faltantes, random, true)
                : faltantes.stream().sorted(java.util.Comparator.comparingInt(
                        p -> ordenUrgente.getOrDefault(p.getIdPedido(), Integer.MAX_VALUE))).toList();

        List<Pedido> noAsignados = new ArrayList<>();
        ConstructorVoraz.insertarPedidos(solucion.getRutas(), faltantesOrdenados, noAsignados);

        solucion.setPedidosNoAsignados(noAsignados);
        for (Ruta r : solucion.getRutas()) r.recalcular();
    }

    private void mutar(Solucion s) {
        Solucion vecino=new Movimientos(random,parametros.movimientos).vecino(s);
        s.setRutas(vecino.getRutas());s.setPedidosNoAsignados(vecino.getPedidosNoAsignados());
    }
    private Solucion repararSolucion(Solucion s,ContextoPlanificacion c){
        return ConstructorVoraz.reparar(s,c,random);
    }
    private void registrar(int iteracion){
        double mejor = contextoOperativo == null
                ? poblacion.stream().mapToDouble(Individuo::getFitness).min().orElseThrow()
                : poblacion.stream().min(this::comparar).orElseThrow().getFitness();
        traza.add(new PuntoConvergencia(iteracion,evaluaciones,mejor));
    }
}
