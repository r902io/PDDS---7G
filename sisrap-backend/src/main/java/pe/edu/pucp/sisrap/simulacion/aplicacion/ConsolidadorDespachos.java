package pe.edu.pucp.sisrap.simulacion.aplicacion;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import pe.edu.pucp.sisrap.almacen.dominio.Almacen;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.planificador.dominio.construccion.ConstructorVoraz;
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
    private static final int MAX_DESTINOS_POR_PEDIDO = 64;
    /** Margen operativo mínimo para iniciar un despacho antes del vencimiento. */
    private static final double MARGEN_BASE_SALIDA_HORAS = 1.5;
    /** La ETA optimista se amplía para absorber servicio, desvíos y replanificación. */
    private static final double FACTOR_COLCHON_ETA = 0.50;
    private static final double MARGEN_MAXIMO_SALIDA_HORAS = 6.0;

    private ConsolidadorDespachos() { }

    private record Resumen(int tardios, double retrasoHoras, double costo,
                           int vehiculosActivos, int capacidadLibre, int problemasFisicos) { }

    private record OpcionInsercion(int indiceRuta, Ruta ruta,
                                   int tardios, double retrasoHoras,
                                   double incrementoCosto, boolean destinoActivo,
                                   double ocupacion, double desplazamientoVacioNodos,
                                   double duracion) { }

    /**
     * Devuelve únicamente los pedidos cuya ventana segura de salida ya comenzó.
     * Los pedidos con holgura amplia permanecen pendientes: no consumen flota
     * antes de tiempo y dejan capacidad disponible para demanda urgente que
     * pueda ingresar durante la operación.
     *
     * La ETA usada aquí es una cota optimista (vehículo/almacén más conveniente).
     * Se amplía con un margen de seguridad para no despachar al límite exacto.
     * Si no existe una estimación factible, el pedido no se retiene: debe pasar
     * al planificador para que diagnostique la restricción real.
     */
    public static List<Pedido> seleccionarPedidosDespachables(
            List<Pedido> pedidos, ContextoPlanificacion contexto) {
        return seleccionarPedidosDespachables(pedidos, contexto, false);
    }

    /**
     * Selecciona pedidos por ventana segura de salida. El parámetro
     * despachoInmediato queda disponible para procesos que explícitamente
     * requieran liberar todo el lote; Operaciones Día a Día utiliza
     * PoliticaDespachoOperativo para escalonar los pedidos regulares.
     */
    public static List<Pedido> seleccionarPedidosDespachables(
            List<Pedido> pedidos, ContextoPlanificacion contexto,
            boolean despachoInmediato) {
        return seleccionarPedidosDespachables(pedidos, contexto, despachoInmediato, true);
    }

    /**
     * Variante conservadora para la cola regular de Operaciones Día a Día.
     * Una ETA no estimable no abre la ventana de despacho: el pedido permanece
     * pendiente y el supervisor/diagnóstico lo mantiene visible, en vez de
     * liberar de golpe toda la demanda regular por falta momentánea de unidades.
     */
    public static List<Pedido> seleccionarRegularesEnVentanaJit(
            List<Pedido> pedidos, ContextoPlanificacion contexto) {
        return seleccionarPedidosDespachables(pedidos, contexto, false, false);
    }

    private static List<Pedido> seleccionarPedidosDespachables(
            List<Pedido> pedidos, ContextoPlanificacion contexto,
            boolean despachoInmediato, boolean incluirSinEstimacion) {
        if (pedidos == null || pedidos.isEmpty() || contexto == null) return List.of();

        if (despachoInmediato) {
            return pedidos.stream()
                    .filter(pedido -> pedido != null && pedido.getCantidadQq() > 0)
                    .sorted(ConstructorVoraz.comparadorUrgencia())
                    .toList();
        }

        List<Pedido> listos = new ArrayList<>();
        for (Pedido pedido : pedidos) {
            if (pedido == null || pedido.getCantidadQq() <= 0) continue;

            double holgura = ConstructorVoraz.holguraOptimista(pedido, contexto);
            if (!Double.isFinite(holgura)) {
                // En simulación experimental se conserva el diagnóstico inmediato;
                // en operación real un ETA desconocido no justifica despachar ahora.
                if (incluirSinEstimacion) listos.add(pedido);
                continue;
            }

            double horasRestantes = Duration.between(contexto.instante(),
                    pedido.getFechaLimite()).toNanos() / 3_600_000_000_000.0;
            double etaOptimista = Math.max(0.0, horasRestantes - holgura);
            double margenSalida = Math.min(MARGEN_MAXIMO_SALIDA_HORAS,
                    Math.max(MARGEN_BASE_SALIDA_HORAS,
                            MARGEN_BASE_SALIDA_HORAS + etaOptimista * FACTOR_COLCHON_ETA));

            // Holgura <= margen significa que esperar más empieza a consumir
            // el colchón que protege el SLA. Un pedido tardío también se despacha:
            // nunca se abandona por haber perdido el plazo.
            if (holgura <= margenSalida) listos.add(pedido);
        }

        listos.sort(ConstructorVoraz.comparadorUrgencia());
        return List.copyOf(listos);
    }

    public static boolean convieneEsperar(List<Pedido> pedidos, ContextoPlanificacion contexto,
                                          LocalDateTime fin) {
        if (pedidos == null || pedidos.isEmpty()) return false;
        if (fin != null && !contexto.instante().isBefore(fin)) return false;
        return seleccionarPedidosDespachables(pedidos, contexto).isEmpty();
    }

    public static void consolidar(Solucion solucion, ContextoPlanificacion contexto,
                                  Map<String, Integer> reservas) {
        consolidar(solucion, contexto, reservas, false);
    }

    /**
     * Variante operativa: permite consolidar rutas que ya tienen tardanzas,
     * siempre que la compactación no aumente los incumplimientos ni el retraso.
     */
    public static void consolidar(Solucion solucion, ContextoPlanificacion contexto,
                                  Map<String, Integer> reservas, boolean permitirTardios) {
        if (solucion == null || contexto == null) return;
        Map<String, Integer> cargasReservadas = reservas == null ? Map.of() : Map.copyOf(reservas);

        optimizarAlmacenesRetorno(solucion, contexto, cargasReservadas, permitirTardios);
        compactarFlota(solucion, contexto, cargasReservadas, permitirTardios);
    }

    /** Mantiene el retorno de menor costo real para cada ruta; duración desempata. */
    private static void optimizarAlmacenesRetorno(Solucion solucion,
                                                   ContextoPlanificacion contexto,
                                                   Map<String, Integer> reservas,
                                                   boolean permitirTardios) {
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
                        || (!permitirTardios && !ValidadorSla.cumplePlazos(candidata))) continue;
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
                                       Map<String, Integer> reservas, boolean permitirTardios) {
        long fin = System.nanoTime() + PRESUPUESTO_COMPACTACION_NS;
        int fuentesEvaluadas = 0;
        boolean huboMejora = true;

        while (huboMejora && System.nanoTime() < fin && fuentesEvaluadas < MAX_RUTAS_ORIGEN) {
            huboMejora = false;
            Resumen resumenBase = resumir(solucion, contexto, reservas);
            List<Integer> fuentes = rutasSubutilizadas(solucion);

            for (int indiceFuente : fuentes) {
                if (System.nanoTime() >= fin || fuentesEvaluadas >= MAX_RUTAS_ORIGEN) break;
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
                                    idVehiculoLiberado, pedido, contexto, reservas, fin, permitirTardios)) {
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

    private static List<Integer> rutasSubutilizadas(Solucion solucion) {
        List<Integer> indices = new ArrayList<>();
        for (int i = 0; i < solucion.getRutas().size(); i++) {
            Ruta ruta = solucion.getRutas().get(i);
            if (ruta.getSecuenciaPedidos().isEmpty()) continue;
            int capacidad = Math.max(1, ruta.getVehiculo().getCapacidadPaquetes());
            double ocupacion = (double) ruta.cargaTotal() / capacidad;
            if (ocupacion <= OCUPACION_MAXIMA_ORIGEN) indices.add(i);
        }
        indices.sort(Comparator
                .comparingDouble((Integer i) -> (double) solucion.getRutas().get(i).cargaTotal()
                        / Math.max(1, solucion.getRutas().get(i).getVehiculo().getCapacidadPaquetes()))
                .thenComparingInt(i -> solucion.getRutas().get(i).getSecuenciaPedidos().size()));
        return indices;
    }

    private static boolean insertarEnOtraUnidad(Solucion solucion, int indiceFuente,
                                                 String idVehiculoFuente, Pedido pedido,
                                                 ContextoPlanificacion contexto,
                                                 Map<String, Integer> reservas,
                                                 long finBusqueda, boolean permitirTardios) {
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

        // El orden de exploración favorece primero la tarifa/km y la capacidad
        // más ajustada; una ruta abierta solo gana si el costo marginal real
        // también la favorece. Esto evita insertar un cliente remoto en una ruta
        // existente solo para no activar otra unidad.
        destinos.sort(Comparator
                .comparingDouble((Integer i) -> solucion.getRutas().get(i).getVehiculo().getCostoPorKm())
                .thenComparingDouble(i -> {
                    Ruta r = solucion.getRutas().get(i);
                    return (double) (r.getVehiculo().getCapacidadPaquetes()
                            - r.cargaTotal() - pedido.getCantidadQq())
                            / Math.max(1, r.getVehiculo().getCapacidadPaquetes());
                })
                .thenComparing((Integer i) -> solucion.getRutas().get(i).getSecuenciaPedidos().isEmpty())
                .thenComparing(i -> solucion.getRutas().get(i).getVehiculo().getIdVehiculo()));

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
                                || (!permitirTardios && !ValidadorSla.cumplePlazos(prueba))) continue;
                        if (!stockDisponible(solucion, indiceDestino, prueba, origen, reservas)) continue;

                        ValidadorSla.Resultado sla = ValidadorSla.evaluar(prueba);
                        double incrementoCosto = prueba.getCostoTotal() - destino.getCostoTotal();
                        double ocupacion = (double) prueba.cargaTotal()
                                / Math.max(1, prueba.getVehiculo().getCapacidadPaquetes());
                        boolean destinoActivo = !destino.getSecuenciaPedidos().isEmpty();
                        double desplazamientoVacio = destinoActivo ? 0.0
                                : destino.getVehiculo().getPosicionActual()
                                        .distanciaManhattan(origen.getUbicacion());
                        OpcionInsercion opcion = new OpcionInsercion(
                                indiceDestino, prueba, sla.pedidosTardios(), sla.retrasoTotalHoras(),
                                incrementoCosto, destinoActivo, ocupacion,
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
        // El costo marginal manda después de puntualidad. Reutilizar una ruta
        // o aumentar ocupación solo desempata: ninguna de esas ventajas justifica
        // un desvío que aumente el gasto operativo.
        c = Double.compare(a.incrementoCosto(), b.incrementoCosto());
        if (c != 0) return c;
        c = Double.compare(a.duracion(), b.duracion());
        if (c != 0) return c;
        c = Boolean.compare(b.destinoActivo(), a.destinoActivo());
        if (c != 0) return c;
        c = Double.compare(b.ocupacion(), a.ocupacion());
        if (c != 0) return c;
        return Double.compare(a.desplazamientoVacioNodos(), b.desplazamientoVacioNodos());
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
