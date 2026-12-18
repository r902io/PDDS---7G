package pe.edu.pucp.sisrap.simulacion.aplicacion;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import pe.edu.pucp.sisrap.almacen.dominio.Almacen;
import pe.edu.pucp.sisrap.planificador.dominio.construccion.ConstructorVoraz;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ContextoPlanificacion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Ruta;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Solucion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ValidadorSla;

/**
 * Ajusta retornos y consolida despachos antes de que las rutas sean confirmadas.
 * No cambia la función objetivo: solo acepta movimientos físicamente válidos
 * que no empeoran puntualidad ni costo y que mejoran el uso de la flota.
 */
public final class ConsolidadorDespachos {
    private static final double EPSILON = 1e-8;
    private static final double OCUPACION_MAXIMA_ORIGEN = 0.65;
    private static final long PRESUPUESTO_COMPACTACION_NS = 60_000_000L;
    private static final int MAX_RUTAS_ORIGEN = 16;
    private static final long PRESUPUESTO_COMPACTACION_OPERATIVA_NS = 80_000_000L;
    private static final int MAX_RUTAS_ORIGEN_OPERATIVA = 32;
    private static final int MAX_DESTINOS_POR_PEDIDO = 64;

    private ConsolidadorDespachos() { }

    private record Resumen(int tardios, double retrasoHoras, double costo,
                           int vehiculosActivos, int capacidadLibre, int problemasFisicos) { }

    private record OpcionInsercion(int indiceRuta, Ruta ruta,
                                   int tardios, double retrasoHoras,
                                   double incrementoCosto, double incrementoDistanciaKm,
                                   boolean nuevaParadaCliente, boolean destinoActivo,
                                   double ocupacion, double desplazamientoVacioNodos,
                                   double duracion) { }

    public static boolean convieneEsperar(List<Pedido> pedidos, ContextoPlanificacion contexto,
                                          LocalDateTime fin) {
        return false;
    }

    public static void consolidar(Solucion solucion, ContextoPlanificacion contexto,
                                  Map<String, Integer> reservas) {
        if (solucion == null || contexto == null) return;
        Map<String, Integer> cargasReservadas = reservas == null ? Map.of() : Map.copyOf(reservas);

        optimizarAlmacenesRetorno(solucion, contexto, cargasReservadas);
        compactarFlota(solucion, contexto, cargasReservadas);
    }

    /** Mantiene el retorno de menor costo real para cada ruta; duración desempata. */
    private static void optimizarAlmacenesRetorno(Solucion solucion,
                                                   ContextoPlanificacion contexto,
                                                   Map<String, Integer> reservas) {
        for (Ruta ruta : solucion.getRutas()) {
            if (ruta.getSecuenciaPedidos().isEmpty()) continue;
            prepararRuta(ruta, contexto);
            ruta.recalcular();

            Almacen mejor = ruta.getAlmacenRetorno();
            double mejorCosto = ruta.isIntransitable()
                    ? Double.POSITIVE_INFINITY : ruta.getCostoTotal();
            double mejorDuracion = ruta.isIntransitable()
                    ? Double.POSITIVE_INFINITY : ruta.getTiempoTotalHoras();
            for (Almacen retorno : contexto.getAlmacenes()) {
                if (!retorno.tieneStockDisponible()) continue;
                Ruta candidata = ruta.copiar();
                candidata.setAlmacenRetorno(retorno);
                prepararRuta(candidata, contexto);
                candidata.recalcular();
                if (!ValidadorSla.fisicamenteViable(candidata)
                        || !ValidadorSla.cumplePlazos(candidata)) continue;
                if (candidata.getCostoTotal() < mejorCosto - EPSILON
                        || (Math.abs(candidata.getCostoTotal() - mejorCosto) <= EPSILON
                            && candidata.getTiempoTotalHoras() + EPSILON < mejorDuracion)) {
                    mejor = retorno;
                    mejorCosto = candidata.getCostoTotal();
                    mejorDuracion = candidata.getTiempoTotalHoras();
                }
            }
            ruta.setAlmacenRetorno(mejor);
            ruta.recalcular();
        }
    }

    /**
     * Intenta vaciar rutas con baja ocupación trasladando sus pedidos a rutas
     * existentes o a unidades vacías de menor capacidad. Se acepta el cambio
     * solamente si no aumenta tardanzas, retraso, costo ni cantidad de unidades.
     */
    private static void compactarFlota(Solucion solucion, ContextoPlanificacion contexto,
                                       Map<String, Integer> reservas) {
        boolean modoOperativo = contexto.respetarPosicionVehiculo();
        long presupuesto = modoOperativo
                ? PRESUPUESTO_COMPACTACION_OPERATIVA_NS : PRESUPUESTO_COMPACTACION_NS;
        int maxFuentes = modoOperativo ? MAX_RUTAS_ORIGEN_OPERATIVA : MAX_RUTAS_ORIGEN;
        long fin = System.nanoTime() + presupuesto;
        int fuentesEvaluadas = 0;
        boolean huboMejora = true;

        while (huboMejora && System.nanoTime() < fin && fuentesEvaluadas < maxFuentes) {
            huboMejora = false;
            Resumen resumenBase = resumir(solucion, contexto, reservas);
            List<Integer> fuentes = rutasSubutilizadas(solucion, contexto);

            for (int indiceFuente : fuentes) {
                if (System.nanoTime() >= fin || fuentesEvaluadas >= maxFuentes) break;
                fuentesEvaluadas++;

                Ruta fuenteOriginal = solucion.getRutas().get(indiceFuente);
                if (fuenteOriginal.getSecuenciaPedidos().isEmpty()) continue;
                if (!fuenteOriginal.getVehiculo().isDisponible()) continue;

                Solucion candidata = solucion.copiar();
                Ruta fuente = candidata.getRutas().get(indiceFuente);
                String idVehiculoLiberado = fuente.getVehiculo().getIdVehiculo();
                List<Pedido> pedidosMover = new ArrayList<>(fuente.getSecuenciaPedidos());
                pedidosMover.sort(Comparator
                        .comparingInt(Pedido::getCantidadQq).reversed()
                        .thenComparing(Pedido::getFechaLimite)
                        .thenComparing(Pedido::getIdPedido));
                fuente.getSecuenciaPedidos().clear();
                fuente.recalcular();

                boolean todosReubicados = true;
                for (Pedido pedido : pedidosMover) {
                    if (System.nanoTime() >= fin
                            || !insertarEnOtraUnidad(candidata, indiceFuente,
                                    idVehiculoLiberado, pedido, contexto, reservas, fin)) {
                        todosReubicados = false;
                        break;
                    }
                }
                if (!todosReubicados) continue;

                Resumen resumenCandidato = resumir(candidata, contexto, reservas);
                if (!mejoraAceptable(resumenBase, resumenCandidato)) continue;

                solucion.setRutas(candidata.getRutas());
                solucion.setPedidosNoAsignados(candidata.getPedidosNoAsignados());
                huboMejora = true;
                break; // Recalcular la lista de rutas subutilizadas con el nuevo estado.
            }
        }
    }

    private static List<Integer> rutasSubutilizadas(Solucion solucion,
                                                      ContextoPlanificacion contexto) {
        List<Integer> indices = new ArrayList<>();
        int capacidadMaxima = contexto.getVehiculos().stream()
                .mapToInt(v -> v.getCapacidadPaquetes()).max().orElse(0);
        for (int i = 0; i < solucion.getRutas().size(); i++) {
            Ruta fuente = solucion.getRutas().get(i);
            if (fuente.getSecuenciaPedidos().isEmpty()) continue;
            int capacidad = Math.max(1, fuente.getVehiculo().getCapacidadPaquetes());
            double ocupacion = (double) fuente.cargaTotal() / capacidad;
            boolean subutilizada = ocupacion <= OCUPACION_MAXIMA_ORIGEN;

            // En Operaciones día a día también se intentan compactar motos y
            // bicicletas llenas dentro de autos que ya tienen una ruta abierta.
            // No se fuerza el traslado: el movimiento solo se confirma si conserva
            // los SLA, no aumenta el costo total y libera una unidad física.
            boolean consolidableEnUnidadMayor = contexto.respetarPosicionVehiculo()
                    && capacidad < capacidadMaxima
                    && solucion.getRutas().stream().anyMatch(destino -> destino != fuente
                        && !destino.getSecuenciaPedidos().isEmpty()
                        && destino.getVehiculo().isDisponible()
                        && destino.getVehiculo().getCapacidadPaquetes() > capacidad
                        && destino.getVehiculo().getCapacidadPaquetes() - destino.cargaTotal()
                            >= fuente.getSecuenciaPedidos().stream()
                                .mapToInt(Pedido::getCantidadQq).min().orElse(Integer.MAX_VALUE));
            if (subutilizada || consolidableEnUnidadMayor) indices.add(i);
        }
        indices.sort(Comparator
                .comparingDouble((Integer i) -> (double) solucion.getRutas().get(i).cargaTotal()
                        / Math.max(1, solucion.getRutas().get(i).getVehiculo().getCapacidadPaquetes()))
                .thenComparingInt(i -> solucion.getRutas().get(i).getVehiculo().getCapacidadPaquetes())
                .thenComparingInt(i -> solucion.getRutas().get(i).getSecuenciaPedidos().size()));
        return indices;
    }

    private static boolean insertarEnOtraUnidad(Solucion solucion, int indiceFuente,
                                                 String idVehiculoFuente, Pedido pedido,
                                                 ContextoPlanificacion contexto,
                                                 Map<String, Integer> reservas,
                                                 long finBusqueda) {
        List<Integer> destinos = new ArrayList<>();
        for (int i = 0; i < solucion.getRutas().size(); i++) {
            if (i == indiceFuente) continue;
            Ruta ruta = solucion.getRutas().get(i);
            if (!ruta.getVehiculo().isDisponible()
                    || ruta.getVehiculo().getIdVehiculo().equals(idVehiculoFuente)
                    || ruta.cargaTotal() + pedido.getCantidadQq()
                        > ruta.getVehiculo().getCapacidadPaquetes()) continue;
            destinos.add(i);
        }

        // En operación, ordenar la exploración por costo marginal geométrico
        // estimado, no por tarifa/capacidad ni por estar ya abierta. La ruta exacta
        // se calcula y valida más abajo; este orden evita que el presupuesto de
        // compactación examine primero desvíos largos solo por llenar capacidad.
        if (contexto.respetarPosicionVehiculo()) {
            destinos.sort(Comparator
                    .comparingDouble((Integer i) -> estimarCostoMarginalNodos(
                            solucion.getRutas().get(i), pedido, contexto))
                    .thenComparing((Integer i) -> solucion.getRutas().get(i).getSecuenciaPedidos().isEmpty())
                    .thenComparingDouble(i -> (double) (solucion.getRutas().get(i).getVehiculo()
                            .getCapacidadPaquetes() - solucion.getRutas().get(i).cargaTotal()
                            - pedido.getCantidadQq()) / Math.max(1,
                            solucion.getRutas().get(i).getVehiculo().getCapacidadPaquetes()))
                    .thenComparing(i -> solucion.getRutas().get(i).getVehiculo().getIdVehiculo()));
        } else {
            destinos.sort(Comparator
                    .comparing((Integer i) -> solucion.getRutas().get(i).getSecuenciaPedidos().isEmpty())
                    .thenComparingDouble(i -> {
                        Ruta r = solucion.getRutas().get(i);
                        return (double) (r.getVehiculo().getCapacidadPaquetes()
                                - r.cargaTotal() - pedido.getCantidadQq())
                                / Math.max(1, r.getVehiculo().getCapacidadPaquetes());
                    })
                    .thenComparingDouble(i -> solucion.getRutas().get(i).getVehiculo().getCostoPorKm())
                    .thenComparing(i -> solucion.getRutas().get(i).getVehiculo().getIdVehiculo()));
        }

        if (destinos.size() > MAX_DESTINOS_POR_PEDIDO) {
            destinos = new ArrayList<>(destinos.subList(0, MAX_DESTINOS_POR_PEDIDO));
        }

        OpcionInsercion mejor = null;
        for (int indiceDestino : destinos) {
            if (System.nanoTime() >= finBusqueda) break;
            Ruta destino = solucion.getRutas().get(indiceDestino);
            int cargaNueva = destino.cargaTotal() + pedido.getCantidadQq();
            if (cargaNueva > destino.getVehiculo().getCapacidadPaquetes()) continue;

            List<Almacen> origenes;
            if (!destino.getSecuenciaPedidos().isEmpty()) {
                // No cambiar el punto de carga de una ruta que ya consolidó pedidos.
                origenes = List.of(destino.getAlmacenOrigen());
            } else {
                // En una unidad vacía, acercarse primero al almacén más próximo.
                // El ahorro en el tramo cargado no debe inducir un desplazamiento
                // innecesario sin mercancía desde el almacén donde ya está estacionada.
                origenes = contexto.getAlmacenes().stream()
                        .filter(Almacen::tieneStockDisponible)
                        .sorted(Comparator
                                .comparingInt((Almacen a) -> destino.getVehiculo()
                                        .getPosicionActual().distanciaManhattan(a.getUbicacion()))
                                .thenComparingDouble(a -> a.getUbicacion()
                                        .distanciaManhattan(pedido.getUbicacion()))
                                .thenComparing(Almacen::getIdAlmacen))
                        .toList();
            }

            for (Almacen origen : origenes) {
                if (System.nanoTime() >= finBusqueda) break;
                for (int posicion = 0; posicion <= destino.getSecuenciaPedidos().size(); posicion++) {
                    if (System.nanoTime() >= finBusqueda) break;

                    Ruta rutaBase = destino.copiar();
                    rutaBase.setAlmacenOrigen(origen);
                    prepararRuta(rutaBase, contexto);
                    rutaBase.getSecuenciaPedidos().add(posicion, pedido);
                    rutaBase.recalcular();
                    if (!ValidadorSla.fisicamenteViable(rutaBase)) continue;
                    if (!stockDisponible(solucion, indiceDestino, rutaBase, origen, reservas)) continue;

                    List<Almacen> retornos = contexto.reglas().incluirRetorno()
                            ? contexto.getAlmacenes().stream().filter(Almacen::tieneStockDisponible).toList()
                            : List.of(rutaBase.getAlmacenRetorno());
                    for (Almacen retorno : retornos) {
                        if (System.nanoTime() >= finBusqueda) break;
                        Ruta prueba = rutaBase.copiar();
                        prueba.setAlmacenRetorno(retorno);
                        prepararRuta(prueba, contexto);
                        prueba.recalcular();
                        if (!ValidadorSla.fisicamenteViable(prueba)
                                || !ValidadorSla.cumplePlazos(prueba)) continue;
                        if (!stockDisponible(solucion, indiceDestino, prueba, origen, reservas)) continue;

                        ValidadorSla.Resultado sla = ValidadorSla.evaluar(prueba);
                        double incrementoCosto = prueba.getCostoTotal() - destino.getCostoTotal();
                        double ocupacion = (double) prueba.cargaTotal()
                                / Math.max(1, prueba.getVehiculo().getCapacidadPaquetes());
                        boolean destinoActivo = !destino.getSecuenciaPedidos().isEmpty();
                        double desplazamientoVacio = destinoActivo ? 0.0
                                : destino.getVehiculo().getPosicionActual()
                                        .distanciaManhattan(origen.getUbicacion());
                        double incrementoDistanciaKm = prueba.getDistanciaTotalKm()
                                - destino.getDistanciaTotalKm();
                        boolean nuevaParadaCliente = !ConstructorVoraz.yaVisitaParada(destino, pedido);
                        OpcionInsercion opcion = new OpcionInsercion(
                                indiceDestino, prueba, sla.pedidosTardios(), sla.retrasoTotalHoras(),
                                incrementoCosto, incrementoDistanciaKm, nuevaParadaCliente,
                                destinoActivo, ocupacion,
                                desplazamientoVacio, prueba.getTiempoTotalHoras());
                        if (mejor == null || comparar(opcion, mejor) < 0) mejor = opcion;
                    }
                }
            }
        }

        if (mejor == null) return false;
        solucion.getRutas().set(mejor.indiceRuta(), mejor.ruta());
        return true;
    }

    private static int comparar(OpcionInsercion a, OpcionInsercion b) {
        int c = Integer.compare(a.tardios(), b.tardios());
        if (c != 0) return c;
        c = Double.compare(a.retrasoHoras(), b.retrasoHoras());
        if (c != 0) return c;
        // La consolidación solo se acepta si el costo marginal real es menor.
        // La reutilización y el llenado de capacidad son desempates, no razones
        // para enviar mercancía a un cliente lejano y encarecer el despacho.
        c = Double.compare(a.incrementoCosto(), b.incrementoCosto());
        if (c != 0) return c;
        c = Double.compare(a.incrementoDistanciaKm(), b.incrementoDistanciaKm());
        if (c != 0) return c;
        c = Boolean.compare(a.nuevaParadaCliente(), b.nuevaParadaCliente());
        if (c != 0) return c;
        c = Boolean.compare(b.destinoActivo(), a.destinoActivo());
        if (c != 0) return c;
        c = Double.compare(b.ocupacion(), a.ocupacion());
        if (c != 0) return c;
        c = Double.compare(a.desplazamientoVacioNodos(), b.desplazamientoVacioNodos());
        if (c != 0) return c;
        return Double.compare(a.duracion(), b.duracion());
    }

    /** Estimación rápida de incremento de costo para ordenar la búsqueda acotada. */
    private static double estimarCostoMarginalNodos(Ruta ruta, Pedido pedido,
                                                     ContextoPlanificacion contexto) {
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
        double mejor = Double.POSITIVE_INFINITY;
        for (Almacen origen : contexto.getAlmacenes()) {
            if (!origen.tieneStockDisponible()) continue;
            double salida = ruta.getVehiculo().getPosicionActual()
                    .distanciaManhattan(origen.getUbicacion());
            double cargado = origen.getUbicacion().distanciaManhattan(destino);
            double retorno = contexto.getAlmacenes().stream()
                    .filter(Almacen::tieneStockDisponible)
                    .mapToDouble(a -> destino.distanciaManhattan(a.getUbicacion()))
                    .min().orElse(0.0);
            mejor = Math.min(mejor, salida + cargado + retorno);
        }
        return mejor * tarifa;
    }

    private static boolean stockDisponible(Solucion solucion, int indiceRuta,
                                           Ruta rutaPropuesta, Almacen origen,
                                           Map<String, Integer> reservas) {
        if (origen.getCapacidadMaxima() == null) return true;
        Integer stock = origen.getStockActual();
        if (stock == null || stock < 0) return false;

        int consumo = reservas.getOrDefault(origen.getIdAlmacen(), 0);
        for (int i = 0; i < solucion.getRutas().size(); i++) {
            Ruta ruta = i == indiceRuta ? rutaPropuesta : solucion.getRutas().get(i);
            if (!ruta.getSecuenciaPedidos().isEmpty()
                    && ruta.getAlmacenOrigen().getIdAlmacen().equals(origen.getIdAlmacen())) {
                consumo += ruta.cargaTotal();
            }
        }
        return consumo <= stock;
    }

    private static void prepararRuta(Ruta ruta, ContextoPlanificacion contexto) {
        ruta.setNodosBloqueados(contexto.nodosBloqueados());
        ruta.setCalendarioBloqueos(contexto.calendarioBloqueos());
        ruta.setDisponibleHasta(contexto.disponibleHasta().get(ruta.getVehiculo().getIdVehiculo()));
    }

    private static Resumen resumir(Solucion solucion, ContextoPlanificacion contexto,
                                   Map<String, Integer> reservas) {
        int tardios = 0;
        double retraso = 0.0;
        double costo = 0.0;
        int activos = 0;
        int capacidadLibre = 0;
        int problemasFisicos = 0;
        Map<String, Integer> consumoPorAlmacen = new HashMap<>();

        for (Ruta ruta : solucion.getRutas()) {
            if (ruta.getSecuenciaPedidos().isEmpty()) continue;
            prepararRuta(ruta, contexto);
            ruta.recalcular();
            activos++;
            capacidadLibre += Math.max(0,
                    ruta.getVehiculo().getCapacidadPaquetes() - ruta.cargaTotal());
            costo += ruta.getCostoTotal();
            if (!ValidadorSla.fisicamenteViable(ruta)) problemasFisicos++;
            ValidadorSla.Resultado sla = ValidadorSla.evaluar(ruta);
            tardios += sla.pedidosTardios();
            retraso += sla.retrasoTotalHoras();
            consumoPorAlmacen.merge(ruta.getAlmacenOrigen().getIdAlmacen(),
                    ruta.cargaTotal(), Integer::sum);
        }

        for (Almacen almacen : contexto.getAlmacenes()) {
            if (almacen.getCapacidadMaxima() == null) continue;
            int comprometido = reservas.getOrDefault(almacen.getIdAlmacen(), 0)
                    + consumoPorAlmacen.getOrDefault(almacen.getIdAlmacen(), 0);
            if (almacen.getStockActual() == null || comprometido > almacen.getStockActual()) {
                problemasFisicos++;
            }
        }
        return new Resumen(tardios, retraso, costo, activos, capacidadLibre, problemasFisicos);
    }

    private static boolean mejoraAceptable(Resumen base, Resumen candidata) {
        if (candidata.problemasFisicos() > 0) return false;
        if (candidata.tardios() > base.tardios()) return false;
        if (candidata.retrasoHoras() > base.retrasoHoras() + EPSILON) return false;
        if (candidata.vehiculosActivos() > base.vehiculosActivos()) return false;
        if (candidata.costo() > base.costo() + EPSILON) return false;

        return candidata.vehiculosActivos() < base.vehiculosActivos()
                || candidata.costo() < base.costo() - EPSILON
                || (candidata.vehiculosActivos() == base.vehiculosActivos()
                    && Math.abs(candidata.costo() - base.costo()) <= EPSILON
                    && candidata.capacidadLibre() < base.capacidadLibre());
    }
}
