package pe.edu.pucp.sisrap.simulacion.aplicacion;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import pe.edu.pucp.sisrap.almacen.dominio.Almacen;
import pe.edu.pucp.sisrap.flota.dominio.Vehiculo;
import pe.edu.pucp.sisrap.geografia.dominio.Nodo;
import pe.edu.pucp.sisrap.parametros.dominio.ReglasPlanificacion;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.DistanciaReticula;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Ruta;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ValidadorSla;

/**
 * Agenda blanda de capacidad futura. Proyecta ventanas de disponibilidad sin
 * reservar ni inmovilizar físicamente vehículos durante la operación actual.
 * Se usa para anticipar qué unidad podría atender cada pedido futuro.
 */
public final class AgendaCapacidadFlota {
    private static final double NANOS_HORA = 3_600_000_000_000.0;
    private static final int MAX_VENTANAS_EVALUADAS = 4;
    private static final int MAX_ALMACENES_ORIGEN = 3;

    public record Ventana(Vehiculo vehiculo, LocalDateTime disponibleDesde,
                          Nodo posicion, LocalDateTime disponibleHasta) {
        public Ventana {
            if (vehiculo == null || disponibleDesde == null || posicion == null) {
                throw new IllegalArgumentException("Ventana de vehículo incompleta");
            }
        }
    }

    public record Reserva(long idPedido, String idVehiculo, String idAlmacen,
                          LocalDateTime inicioPrevisto, LocalDateTime etaPrevista,
                          LocalDateTime libreDesde, double costoPrevisto,
                          double holguraMinutos) { }

    public record Resultado(List<Reserva> reservas, List<Long> sinVentana,
                            LocalDateTime horizonte) {
        public Resultado {
            reservas = List.copyOf(reservas);
            sinVentana = List.copyOf(sinVentana);
        }
    }

    private static final class VentanaMutable {
        final String id;
        final int capacidad;
        final double velocidad;
        final double costoKm;
        LocalDateTime libreDesde;
        Nodo posicion;
        LocalDateTime disponibleHasta;

        VentanaMutable(Ventana v) {
            id = v.vehiculo().getIdVehiculo();
            capacidad = v.vehiculo().getCapacidadPaquetes();
            velocidad = v.vehiculo().getVelocidadKmh();
            costoKm = v.vehiculo().getCostoPorKm();
            libreDesde = v.disponibleDesde();
            posicion = v.posicion();
            disponibleHasta = v.disponibleHasta();
        }

        Vehiculo vehiculo() {
            Vehiculo v = new Vehiculo(id, capacidad, velocidad, costoKm, posicion);
            v.setDisponible(true);
            return v;
        }
    }

    private record Candidato(VentanaMutable ventana, Almacen origen, Almacen retorno,
                             Ruta ruta, LocalDateTime eta, LocalDateTime fin,
                             double retrasoMinutos, double costo) { }

    private AgendaCapacidadFlota() { }

    public static Resultado programar(
            List<Pedido> pedidosFuturos,
            List<Ventana> ventanasIniciales,
            List<Almacen> almacenes,
            LocalDateTime ahora,
            LocalDateTime finHorizonte,
            ReglasPlanificacion reglas,
            Set<String> nodosBloqueados,
            List<pe.edu.pucp.sisrap.experimentacion.dominio.Bloqueo> calendarioBloqueos) {

        if (pedidosFuturos == null || ventanasIniciales == null || almacenes == null
                || ahora == null || finHorizonte == null || reglas == null) {
            throw new IllegalArgumentException("Datos incompletos para agenda de flota");
        }
        List<VentanaMutable> ventanas = ventanasIniciales.stream()
                .map(VentanaMutable::new)
                .sorted(Comparator.comparing(v -> v.libreDesde))
                .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        Map<String, Integer> stockReservado = new HashMap<>();
        List<Reserva> reservas = new ArrayList<>();
        List<Long> sinVentana = new ArrayList<>();

        List<Pedido> ordenados = pedidosFuturos.stream()
                .filter(p -> p.getFechaLlegada().isAfter(ahora)
                        && !p.getFechaLlegada().isAfter(finHorizonte))
                .sorted(Comparator.comparing(Pedido::getFechaLimite)
                        .thenComparing(Pedido::getFechaLlegada)
                        .thenComparing(Pedido::getIdPedido))
                .toList();

        for (Pedido pedido : ordenados) {
            Candidato mejor = buscarMejorCandidato(pedido, ventanas, almacenes,
                    reglas, nodosBloqueados, calendarioBloqueos, stockReservado);
            if (mejor == null) {
                sinVentana.add(pedido.getIdPedido());
                continue;
            }

            VentanaMutable ventana = mejor.ventana();
            reservas.add(new Reserva(pedido.getIdPedido(), ventana.id,
                    mejor.origen().getIdAlmacen(), ventana.libreDesde, mejor.eta(),
                    mejor.fin(), mejor.costo(),
                    Duration.between(mejor.eta(), pedido.getFechaLimite()).toNanos()
                            / 60_000_000_000.0));

            if (mejor.origen().getCapacidadMaxima() != null) {
                stockReservado.merge(mejor.origen().getIdAlmacen(), pedido.getCantidadQq(), Integer::sum);
            }
            ventana.libreDesde = mejor.fin();
            ventana.posicion = reglas.incluirRetorno()
                    ? mejor.retorno().getUbicacion() : pedido.getUbicacion();
        }

        return new Resultado(reservas, sinVentana, finHorizonte);
    }

    private static Candidato buscarMejorCandidato(
            Pedido pedido,
            List<VentanaMutable> ventanas,
            List<Almacen> almacenes,
            ReglasPlanificacion reglas,
            Set<String> bloqueos,
            List<pe.edu.pucp.sisrap.experimentacion.dominio.Bloqueo> calendario,
            Map<String, Integer> stockReservado) {

        List<VentanaMutable> compatibles = ventanas.stream()
                .filter(v -> v.capacidad >= pedido.getCantidadQq())
                .sorted(Comparator.comparing(v -> cotaEta(v, pedido, almacenes, reglas)))
                .toList();
        Candidato mejor = null;
        int ventanasFactiblesEvaluadas = 0;

        // No se limita a los cuatro vehículos más cercanos a ciegas: si sus
        // almacenes/rutas están bloqueados, continúa buscando hasta encontrar
        // cuatro ventanas realmente factibles. Así no informa falsamente que
        // un pedido no tiene unidad cuando otra combinación sí existe.
        for (VentanaMutable ventana : compatibles) {
            boolean ventanaFactible = false;
            List<Almacen> origenes = almacenes.stream()
                    .filter(a -> hayStock(a, pedido, stockReservado))
                    .sorted(Comparator.comparing(a -> cotaEtaAlmacen(ventana, pedido, a, reglas)))
                    .limit(MAX_ALMACENES_ORIGEN)
                    .toList();

            for (Almacen origen : origenes) {
                // Primero se posiciona la unidad en el almacén. Si el pedido aún
                // no ingresó, espera allí; nunca viaja al domicilio sin mercancía.
                var aproximacion = DistanciaReticula.trayectoTemporal(
                        ventana.posicion, origen.getUbicacion(), null, ventana.libreDesde,
                        ventana.velocidad, reglas.distanciaNodoKm(), bloqueos, calendario,
                        reglas.anchoCiudad(), reglas.altoCiudad());
                if (aproximacion.isEmpty()) continue;

                LocalDateTime llegadaAlmacen = JornadaOperativa.avanzar(
                        aproximacion.get().llegada(), 0.0);
                if (ventana.disponibleHasta != null
                        && !llegadaAlmacen.isBefore(ventana.disponibleHasta)) continue;
                LocalDateTime inicioServicio = llegadaAlmacen.isAfter(pedido.getFechaLlegada())
                        ? llegadaAlmacen : pedido.getFechaLlegada();
                inicioServicio = JornadaOperativa.avanzar(inicioServicio, 0.0);
                if (ventana.disponibleHasta != null
                        && !inicioServicio.isBefore(ventana.disponibleHasta)) continue;

                Vehiculo enAlmacen = new Vehiculo(ventana.id, ventana.capacidad,
                        ventana.velocidad, ventana.costoKm, origen.getUbicacion());
                enAlmacen.setDisponible(true);

                List<Almacen> retornos = reglas.incluirRetorno()
                        ? almacenes.stream()
                                .sorted(Comparator.comparingDouble(a ->
                                        pedido.getUbicacion().distanciaManhattan(a.getUbicacion())))
                                .toList()
                        : List.of(origen);

                double kmReposicion = aproximacion.get().nodos().size() * reglas.distanciaNodoKm();
                for (Almacen retorno : retornos) {
                    // La ruta empieza en el almacén y con el pedido ya disponible.
                    // pasarPorAlmacenOrigen=true conserva el cálculo temporal de
                    // bloqueos; el primer tramo almacén->almacén tiene distancia cero.
                    Ruta ruta = new Ruta(enAlmacen, origen, origen.getUbicacion(),
                            true, inicioServicio, reglas);
                    ruta.setNodosBloqueados(bloqueos);
                    ruta.setCalendarioBloqueos(calendario);
                    ruta.setDisponibleHasta(ventana.disponibleHasta);
                    ruta.setAlmacenRetorno(retorno);
                    ruta.getSecuenciaPedidos().add(pedido);
                    ruta.recalcular();
                    if (!ValidadorSla.fisicamenteViable(ruta)) continue;

                    double horasSla = ruta.horaCumplimientoSlaDe(0);
                    if (!Double.isFinite(horasSla)) continue;
                    LocalDateTime eta = inicioServicio.plusNanos(Math.round(horasSla * NANOS_HORA));
                    LocalDateTime fin = inicioServicio.plusNanos(
                            Math.round(ruta.getTiempoTotalHoras() * NANOS_HORA));
                    double retraso = Math.max(0.0, Duration.between(pedido.getFechaLimite(), eta)
                            .toNanos() / 60_000_000_000.0);
                    double costo = ruta.getCostoTotal() + kmReposicion * ventana.costoKm;
                    Candidato candidato = new Candidato(ventana, origen, retorno,
                            ruta, eta, fin, retraso, costo);
                    ventanaFactible = true;
                    if (mejor == null || comparar(candidato, mejor) < 0) mejor = candidato;
                }
            }
            if (ventanaFactible && ++ventanasFactiblesEvaluadas >= MAX_VENTANAS_EVALUADAS) {
                break;
            }
        }
        return mejor;
    }

    private static LocalDateTime cotaEtaAlmacen(VentanaMutable ventana, Pedido pedido,
                                                 Almacen almacen, ReglasPlanificacion reglas) {
        double pasosAAlmacen = ventana.posicion.distanciaManhattan(almacen.getUbicacion());
        double pasosACliente = almacen.getUbicacion().distanciaManhattan(pedido.getUbicacion());
        LocalDateTime llegadaAlmacen = JornadaOperativa.avanzar(ventana.libreDesde,
                pasosAAlmacen * reglas.distanciaNodoKm() / ventana.velocidad);
        LocalDateTime inicioServicio = llegadaAlmacen.isAfter(pedido.getFechaLlegada())
                ? llegadaAlmacen : pedido.getFechaLlegada();
        inicioServicio = JornadaOperativa.avanzar(inicioServicio, 0.0);
        LocalDateTime llegada = JornadaOperativa.avanzar(inicioServicio,
                pasosACliente * reglas.distanciaNodoKm() / ventana.velocidad
                        + (reglas.servicioDentroPlazo() ? reglas.servicioHoras() : 0.0));
        return llegada;
    }

    private static int comparar(Candidato a, Candidato b) {
        int c = Double.compare(a.retrasoMinutos(), b.retrasoMinutos());
        if (c != 0) return c;
        c = Double.compare(a.costo(), b.costo());
        if (c != 0) return c;
        c = a.eta().compareTo(b.eta());
        if (c != 0) return c;
        return a.ventana().id.compareTo(b.ventana().id);
    }

    private static boolean hayStock(Almacen almacen, Pedido pedido,
                                    Map<String, Integer> reservado) {
        if (almacen.getCapacidadMaxima() == null) return true;
        Integer stock = almacen.getStockActual();
        if (stock == null) return false;
        return reservado.getOrDefault(almacen.getIdAlmacen(), 0) + pedido.getCantidadQq() <= stock;
    }

    private static LocalDateTime cotaEta(VentanaMutable ventana, Pedido pedido,
                                         List<Almacen> almacenes, ReglasPlanificacion reglas) {
        LocalDateTime mejor = LocalDateTime.MAX;
        for (Almacen almacen : almacenes) {
            LocalDateTime eta = cotaEtaAlmacen(ventana, pedido, almacen, reglas);
            if (eta.isBefore(mejor)) mejor = eta;
        }
        return mejor;
    }
}
