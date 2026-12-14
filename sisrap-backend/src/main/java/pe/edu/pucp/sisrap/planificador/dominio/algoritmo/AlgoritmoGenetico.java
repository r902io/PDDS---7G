package pe.edu.pucp.sisrap.planificador.dominio.algoritmo;


import java.util.ArrayList;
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
        urgentes = ConstructorVoraz.ordenarPorUrgencia(contexto);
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
                                     double llegadaEstimadaHoras) { }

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
            // Cuando ambos cumplen, el costo manda; la rapidez solo desempata.
            if (aCumple) {
                c = Double.compare(a.costoEstimado(), b.costoEstimado());
                if (c != 0) return c;
                // Si el costo total estimado empata, desempata a favor de la
                // tarifa/km menor antes de privilegiar la rapidez del vehículo.
                c = Double.compare(a.tarifaPorKm(), b.tarifaPorKm());
                if (c != 0) return c;
                c = Double.compare(a.llegadaEstimadaHoras(), b.llegadaEstimadaHoras());
            } else {
                // Si ninguno cumple, minimizar primero el incumplimiento y después el costo.
                c = Double.compare(a.retrasoEstimadoHoras(), b.retrasoEstimadoHoras());
                if (c != 0) return c;
                c = Double.compare(a.costoEstimado(), b.costoEstimado());
                if (c != 0) return c;
                c = Double.compare(a.tarifaPorKm(), b.tarifaPorKm());
                if (c != 0) return c;
                c = Double.compare(a.llegadaEstimadaHoras(), b.llegadaEstimadaHoras());
            }
            return c != 0 ? c : Integer.compare(a.indice(), b.indice());
        });
        return prioridades.stream().map(PrioridadVehiculo::indice).toList();
    }

    /** Estimación barata usada únicamente para decidir qué candidatos evaluar primero. */
    private PrioridadVehiculo estimarPrioridadVehiculo(int indice, Ruta ruta, Pedido pedido) {
        Vehiculo vehiculo = ruta.getVehiculo();
        JornadaOperativa.Unidad jornada = JornadaOperativa.de(vehiculo.getIdVehiculo());
        if (!vehiculo.isDisponible()
                || ruta.cargaTotal() + pedido.getCantidadQq() > vehiculo.getCapacidadPaquetes()) {
            return new PrioridadVehiculo(indice, Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY, vehiculo.getCostoPorKm(), Double.POSITIVE_INFINITY);
        }

        double mejorRetraso = Double.POSITIVE_INFINITY;
        double mejorCosto = Double.POSITIVE_INFINITY;
        double mejorLlegada = Double.POSITIVE_INFINITY;
        double kmPorNodo = contextoOperativo.reglas().distanciaNodoKm();
        LocalDateTime instante = contextoOperativo.instante();

        if (ruta.getSecuenciaPedidos().isEmpty()) {
            for (Almacen almacen : contextoOperativo.getAlmacenes()) {
                if (!almacen.tieneStockDisponible()) continue;
                if (almacen.getCapacidadMaxima() != null
                        && (almacen.getStockActual() == null
                        || almacen.getStockActual() < pedido.getCantidadQq())) continue;

                double nodosHastaPedido = vehiculo.getPosicionActual()
                        .distanciaManhattan(almacen.getUbicacion())
                        + almacen.getUbicacion().distanciaManhattan(pedido.getUbicacion());
                double horasViaje = nodosHastaPedido * kmPorNodo / vehiculo.getVelocidadKmh();
                LocalDateTime llegada = jornada.avanzar(instante, horasViaje);
                if (llegada.isBefore(pedido.getFechaLlegada())) llegada = pedido.getFechaLlegada();
                LocalDateTime instanteSla = contextoOperativo.reglas().servicioDentroPlazo()
                        ? jornada.avanzar(llegada, contextoOperativo.reglas().servicioHoras())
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
                if (compararPrioridad(retraso, costo, llegadaHoras,
                        mejorRetraso, mejorCosto, mejorLlegada) < 0) {
                    mejorRetraso = retraso;
                    mejorCosto = costo;
                    mejorLlegada = llegadaHoras;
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
                    momento = jornada.avanzar(momento,
                            tramoInicial * kmPorNodo / vehiculo.getVelocidadKmh());
                }
                for (int j = 0; j < posicion; j++) {
                    Pedido previo = secuencia.get(j);
                    double tramo = anterior.distanciaManhattan(previo.getUbicacion());
                    distanciaPrefijoNodos += tramo;
                    momento = jornada.avanzar(momento,
                            tramo * kmPorNodo / vehiculo.getVelocidadKmh());
                    if (momento.isBefore(previo.getFechaLlegada())) momento = previo.getFechaLlegada();
                    momento = jornada.avanzar(momento, contextoOperativo.reglas().servicioHoras());
                    anterior = previo.getUbicacion();
                }
                double tramoNuevo = anterior.distanciaManhattan(pedido.getUbicacion());
                LocalDateTime llegada = jornada.avanzar(momento,
                        tramoNuevo * kmPorNodo / vehiculo.getVelocidadKmh());
                if (llegada.isBefore(pedido.getFechaLlegada())) llegada = pedido.getFechaLlegada();
                LocalDateTime instanteSla = contextoOperativo.reglas().servicioDentroPlazo()
                        ? jornada.avanzar(llegada, contextoOperativo.reglas().servicioHoras())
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
                if (compararPrioridad(retraso, costo, llegadaHoras,
                        mejorRetraso, mejorCosto, mejorLlegada) < 0) {
                    mejorRetraso = retraso;
                    mejorCosto = costo;
                    mejorLlegada = llegadaHoras;
                }
            }
        }

        if (!Double.isFinite(mejorRetraso)) {
            return new PrioridadVehiculo(indice, Double.POSITIVE_INFINITY,
                    Double.POSITIVE_INFINITY, vehiculo.getCostoPorKm(), Double.POSITIVE_INFINITY);
        }
        return new PrioridadVehiculo(indice, mejorRetraso, mejorCosto,
                vehiculo.getCostoPorKm(), mejorLlegada);
    }

    private static int compararPrioridad(double retrasoA, double costoA, double llegadaA,
                                         double retrasoB, double costoB, double llegadaB) {
        boolean cumpleA = retrasoA <= 1e-9;
        boolean cumpleB = retrasoB <= 1e-9;
        int c = Boolean.compare(cumpleB, cumpleA);
        if (c != 0) return c;
        if (cumpleA) {
            c = Double.compare(costoA, costoB);
            return c != 0 ? c : Double.compare(llegadaA, llegadaB);
        }
        c = Double.compare(retrasoA, retrasoB);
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

    private record VaciaEquivalente(int capacidad, double velocidad, double costoPorKm, boolean disponible,
                                    int x, int y, LocalDateTime disponibleHasta) { }

    /**
     * Unidades vacías que no hace falta probar: hay otra igual, en el mismo lugar, a la
     * que le falta más para su refrigerio. Cualquier ruta le toma el mismo tiempo o menos.
     */
    private Set<Integer> vaciasRepetidas(List<Ruta> rutas) {
        java.util.Map<VaciaEquivalente, Integer> elegidas = new java.util.HashMap<>();
        Set<Integer> repetidas = new HashSet<>();
        for (int i = 0; i < rutas.size(); i++) {
            if (!rutas.get(i).getSecuenciaPedidos().isEmpty()) continue;
            Vehiculo v = rutas.get(i).getVehiculo();
            var clave = new VaciaEquivalente(v.getCapacidadPaquetes(), v.getVelocidadKmh(), v.getCostoPorKm(),
                    v.isDisponible(), v.getPosicionActual().getX(), v.getPosicionActual().getY(),
                    contextoOperativo.disponibleHasta().get(v.getIdVehiculo()));
            Integer elegida = elegidas.putIfAbsent(clave, i);
            if (elegida == null) continue;
            boolean descansaDespues = horasHastaRefrigerio(v)
                    > horasHastaRefrigerio(rutas.get(elegida).getVehiculo());
            if (descansaDespues) elegidas.put(clave, i);
            repetidas.add(descansaDespues ? elegida : i);
        }
        return repetidas;
    }

    private double horasHastaRefrigerio(Vehiculo vehiculo) {
        return JornadaOperativa.de(vehiculo.getIdVehiculo()).horasHastaRefrigerio(contextoOperativo.instante());
    }

    /** Inserción en cualquier posición, validando todos los plazos del recorrido. */
    private boolean insertarSeguro(Solucion solucion, Pedido pedido) {
        Ruta mejorRuta = null;
        int indiceMejor = -1;
        double mejorLlegada = Double.POSITIVE_INFINITY;
        double mejorDuracion = Double.POSITIVE_INFINITY;
        double menorIncrementoCosto = Double.POSITIVE_INFINITY;
        double menorTarifaPorKm = Double.POSITIVE_INFINITY;
        double menorRetrasoIncremental = Double.POSITIVE_INFINITY;
        int menorTardanzaIncremental = Integer.MAX_VALUE;
        List<Ruta> rutas = solucion.getRutas();
        List<Integer> indices = ordenarRutasPorPlazoYCosto(rutas, pedido);
        Set<Integer> vaciasRepetidas = vaciasRepetidas(rutas);
        for (int ri : indices) {
            if (!quedaTiempo()) break;
            if (vaciasRepetidas.contains(ri)) continue;
            Ruta actual = rutas.get(ri);
            if (!actual.getVehiculo().isDisponible()
                    || actual.cargaTotal() + pedido.getCantidadQq() > actual.getVehiculo().getCapacidadPaquetes()) continue;
            actual.setNodosBloqueados(contextoOperativo.nodosBloqueados());
            actual.setCalendarioBloqueos(contextoOperativo.calendarioBloqueos());
            actual.setDisponibleHasta(contextoOperativo.disponibleHasta().get(actual.getVehiculo().getIdVehiculo()));
            actual.recalcular();
            double costoActual = actual.getCostoTotal();
            ResumenPlazos plazosBase = resumirPlazos(actual);
            var almacenesOrdenados = contextoOperativo.getAlmacenes().stream().sorted(
                    java.util.Comparator.comparingDouble(a -> actual.getVehiculo().getPosicionActual()
                            .distanciaManhattan(a.getUbicacion()) + a.getUbicacion().distanciaManhattan(pedido.getUbicacion()))).toList();
            for (var almacen : almacenesOrdenados) {
                if (!quedaTiempo()) break;
                if (!almacen.tieneStockDisponible()) continue;
                int consumo = actual.cargaTotal() + pedido.getCantidadQq();
                for (int j = 0; j < rutas.size(); j++) {
                    if (j != ri && rutas.get(j).getAlmacenOrigen().getIdAlmacen().equals(almacen.getIdAlmacen()))
                        consumo += rutas.get(j).cargaTotal();
                }
                if (almacen.getCapacidadMaxima() != null
                        && (almacen.getStockActual() == null || consumo > almacen.getStockActual())) continue;
                for (int posicion = 0; posicion <= actual.getSecuenciaPedidos().size() && quedaTiempo(); posicion++) {
                    Ruta candidata = actual.copiar();
                    candidata.setAlmacenOrigen(almacen);
                    candidata.setNodosBloqueados(contextoOperativo.nodosBloqueados());
                    candidata.setCalendarioBloqueos(contextoOperativo.calendarioBloqueos());
                    candidata.setDisponibleHasta(contextoOperativo.disponibleHasta().get(candidata.getVehiculo().getIdVehiculo()));
                    candidata.getSecuenciaPedidos().add(posicion, pedido);
                    candidata.recalcular();
                    Ruta retornoMejor = contextoOperativo.reglas().incluirRetorno() ? null : candidata;
                    double duracionRetorno = Double.POSITIVE_INFINITY;
                    for (var retorno : contextoOperativo.getAlmacenes()) {
                        if (!contextoOperativo.reglas().incluirRetorno()) break;
                        if (!retorno.tieneStockDisponible()) continue;
                        if (retorno.getCapacidadMaxima() != null) {
                            int usado = candidata.getAlmacenOrigen().getIdAlmacen().equals(retorno.getIdAlmacen())
                                    ? candidata.cargaTotal() : 0;
                            for (int j=0;j<rutas.size();j++) if (j!=ri
                                    && rutas.get(j).getAlmacenOrigen().getIdAlmacen().equals(retorno.getIdAlmacen()))
                                usado += rutas.get(j).cargaTotal();
                            if (retorno.getStockActual() == null || retorno.getStockActual() <= usado) continue;
                        }
                        Ruta pruebaRetorno = candidata.copiar();
                        pruebaRetorno.setAlmacenRetorno(retorno); pruebaRetorno.recalcular();
                        if (!pruebaRetorno.isIntransitable() && pruebaRetorno.getTiempoTotalHoras() < duracionRetorno) {
                            retornoMejor = pruebaRetorno; duracionRetorno = pruebaRetorno.getTiempoTotalHoras();
                        }
                    }
                    if (retornoMejor == null) continue;
                    candidata = retornoMejor;
                    if (candidata.isIntransitable() || candidata.isFueraDeTurno()) continue;
                    // No se conserva una solución que sepa de antemano que llegará tarde.
                    // La alternativa correcta es dejar el pedido pendiente y probar otro vehículo.
                    if (contextoOperativo.respetarPosicionVehiculo()
                            && !ValidadorSla.cumplePlazos(candidata)) continue;
                    ResumenPlazos plazosCandidata = resumirPlazos(candidata);
                    // Se compara el efecto marginal de insertar el pedido. Las
                    // tardanzas anteriores de la ruta no deben volver a penalizarse.
                    int tardanzaIncremental = plazosCandidata.pedidosTardios()
                            - plazosBase.pedidosTardios();
                    double retrasoIncremental = plazosCandidata.retrasoTotal()
                            - plazosBase.retrasoTotal();
                    double llegada = candidata.horaLlegadaDe(posicion);
                    double duracion = candidata.getTiempoTotalHoras();
                    double incrementoCosto = candidata.getCostoTotal() - costoActual;
                    int comparacion = Integer.compare(tardanzaIncremental, menorTardanzaIncremental);
                    if (comparacion == 0) comparacion = Double.compare(retrasoIncremental, menorRetrasoIncremental);
                    if (comparacion == 0) comparacion = Double.compare(incrementoCosto, menorIncrementoCosto);
                    if (comparacion == 0) comparacion = Double.compare(
                            candidata.getVehiculo().getCostoPorKm(), menorTarifaPorKm);
                    if (comparacion == 0) comparacion = Double.compare(duracion, mejorDuracion);
                    if (comparacion == 0) comparacion = Double.compare(llegada, mejorLlegada);
                    if (mejorRuta == null || comparacion < 0) {
                        mejorRuta = candidata; indiceMejor = ri;
                        menorTardanzaIncremental = tardanzaIncremental;
                        menorRetrasoIncremental = retrasoIncremental;
                        menorIncrementoCosto = incrementoCosto;
                        menorTarifaPorKm = candidata.getVehiculo().getCostoPorKm();
                        mejorLlegada = llegada; mejorDuracion = duracion;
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

    private Individuo evaluarOperativo(Solucion solucion) {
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
