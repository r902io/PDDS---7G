package pe.edu.pucp.sisrap.simulacion.aplicacion;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import pe.edu.pucp.sisrap.pedido.dominio.EstadoPedido;
import pe.edu.pucp.sisrap.simulacion.dominio.EnvioSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.EnvioSimulacion.Asignacion;
import pe.edu.pucp.sisrap.simulacion.dominio.EnvioSimulacion.EstadoAsignacion;
import pe.edu.pucp.sisrap.simulacion.dominio.PedidoCorrida;
import pe.edu.pucp.sisrap.simulacion.dominio.PuntoSimulacion;

/**
 * Qué unidad lleva cada pedido o fracción en la corrida actual.
 *
 * <p>Vive en memoria y se reinicia con cada corrida: anota lo que hace el
 * motor sin intervenir en la planificación. No es seguro entre hilos; el
 * motor lo usa siempre bajo su propio bloqueo.</p>
 *
 * <p>El caso no define identificadores de producto, así que cada paquete de
 * un pedido recibe un número estable entre 1 y su cantidad: se muestra como
 * idPedido-n y se conserva si el paquete pasa a otra unidad.</p>
 */
final class RegistroEnvios {

    /** Parte de una fracción que se divide durante un rescate. */
    record Parte(long idPlanificado, int cantidad) { }

    private static final class Linea {
        private long idPlanificado;
        private final String idVehiculo;
        private final int cantidad;
        private final List<Integer> productos;
        private EstadoAsignacion estado = EstadoAsignacion.PROGRAMADA;
        private LocalDateTime horaSalida;
        private LocalDateTime horaLlegada;
        private boolean llegadaReal;
        private LocalDateTime horaEntrega;
        private List<PuntoSimulacion> rutaRecorrida = List.of();
        private List<PuntoSimulacion> rutaPendiente = List.of();
        private List<PuntoSimulacion> rutaEstimada = List.of();

        private Linea(long idPlanificado, String idVehiculo, int cantidad, List<Integer> productos) {
            this.idPlanificado = idPlanificado;
            this.idVehiculo = idVehiculo;
            this.cantidad = cantidad;
            this.productos = productos;
        }

        /**
         * La línea representa custodia real o entrega histórica. Una reserva de
         * rescate no cuenta como propietario de los paquetes.
         */
        private boolean vigente() {
            return estado != EstadoAsignacion.REASIGNADA
                    && estado != EstadoAsignacion.TRASVASADA
                    && estado != EstadoAsignacion.RESERVADA_RESCATE;
        }

        /** Incluye reservas para poder cancelarlas, pero no estados terminales. */
        private boolean abierta() {
            return estado != EstadoAsignacion.REASIGNADA
                    && estado != EstadoAsignacion.TRASVASADA
                    && estado != EstadoAsignacion.ENTREGADA;
        }

        private boolean esReservaRescate() {
            return estado == EstadoAsignacion.RESERVADA_RESCATE;
        }

        private void limpiarEstimacion() {
            if (!llegadaReal) horaLlegada = null;
            rutaPendiente = List.of();
            rutaEstimada = List.of();
        }

        private Linea partir(Parte parte, List<Integer> productosParte) {
            Linea copia = new Linea(parte.idPlanificado(), idVehiculo, parte.cantidad(), productosParte);
            copia.estado = estado;
            copia.horaSalida = horaSalida;
            copia.horaLlegada = horaLlegada;
            copia.llegadaReal = llegadaReal;
            copia.rutaRecorrida = rutaRecorrida;
            copia.rutaPendiente = rutaPendiente;
            copia.rutaEstimada = rutaEstimada;
            return copia;
        }

        private ViajeUnidad viaje() {
            return new ViajeUnidad(idVehiculo, estado, horaSalida, horaLlegada, horaEntrega);
        }

        private Asignacion aAsignacion(long idPedido, int cantidadViaje, List<Integer> productosViaje) {
            // Los identificadores permanecen en la custodia física original hasta
            // recoger la carga. La reserva muestra solo la cantidad, evitando que
            // un mismo paquete aparezca listado en dos vehículos al mismo tiempo.
            List<String> idsVisibles = estado == EstadoAsignacion.RESERVADA_RESCATE
                    ? List.of() : identificadores(idPedido, productosViaje);
            return new Asignacion(idVehiculo, estado, cantidadViaje, idsVisibles,
                    rutaRecorrida, rutaPendiente, rutaEstimada,
                    horaSalida, horaLlegada, llegadaReal, horaEntrega);
        }
    }

    /** Las fracciones que viajan juntas en una unidad se muestran como una sola asignación. */
    private record ViajeUnidad(String idVehiculo, EstadoAsignacion estado, LocalDateTime horaSalida,
                               LocalDateTime horaLlegada, LocalDateTime horaEntrega) { }

    private static final class LineasDePedido {
        private final List<Linea> lineas = new ArrayList<>();
        private final Map<Long, List<Integer>> productosPorId = new HashMap<>();

        private Linea abierta(long idPlanificado, String idVehiculo) {
            for (Linea linea : lineas) {
                if (linea.idPlanificado == idPlanificado && linea.abierta()
                        && linea.idVehiculo.equals(idVehiculo)) return linea;
            }
            return null;
        }

        private List<Integer> productosPara(long idPlanificado, int cantidad) {
            List<Integer> previos = productosPorId.get(idPlanificado);
            if (previos != null && previos.size() == cantidad) return previos;
            List<Integer> nuevos = productosLibres(cantidad);
            productosPorId.put(idPlanificado, nuevos);
            return nuevos;
        }

        private List<Integer> productosLibres(int cantidad) {
            BitSet ocupados = new BitSet();
            for (Linea linea : lineas) {
                if (linea.vigente()) linea.productos.forEach(ocupados::set);
            }
            List<Integer> libres = new ArrayList<>(cantidad);
            for (int n = ocupados.nextClearBit(1); libres.size() < cantidad; n = ocupados.nextClearBit(n + 1)) {
                libres.add(n);
            }
            return List.copyOf(libres);
        }
    }

    private final Map<Long, LineasDePedido> porPedido = new HashMap<>();
    /** Pedido visible de cada identificador planificado, sea pedido o fracción. */
    private final Map<Long, Long> pedidoDe = new HashMap<>();

    void reiniciar() {
        porPedido.clear();
        pedidoDe.clear();
    }

    private LineasDePedido lineasDe(long idPlanificado) {
        Long idPedido = pedidoDe.get(idPlanificado);
        return idPedido == null ? null : porPedido.get(idPedido);
    }

    private Linea abierta(long idPlanificado, String idVehiculo) {
        LineasDePedido envios = lineasDe(idPlanificado);
        return envios == null ? null : envios.abierta(idPlanificado, idVehiculo);
    }

    /**
     * Registra una asignación física o una reserva de rescate.
     * Si otra unidad conserva la custodia, la segunda línea queda explícitamente
     * como RESERVADA_RESCATE: no suma cobertura, no puede entregar y no se
     * presenta como propietaria hasta que se confirme el trasvase.
     */
    void asignar(String idVehiculo, long idPlanificado, long idPedido, int cantidad) {
        if (idVehiculo == null || idVehiculo.isBlank() || cantidad <= 0) {
            throw new IllegalArgumentException("La asignación requiere vehículo y cantidad positiva");
        }
        Long pedidoPrevio = pedidoDe.get(idPlanificado);
        if (pedidoPrevio != null && pedidoPrevio.longValue() != idPedido) {
            throw new IllegalStateException("El identificador planificado " + idPlanificado
                    + " ya pertenece al pedido " + pedidoPrevio);
        }

        LineasDePedido envios = porPedido.computeIfAbsent(idPedido, id -> new LineasDePedido());
        Linea mismaUnidad = envios.abierta(idPlanificado, idVehiculo);
        if (mismaUnidad != null) {
            if (mismaUnidad.cantidad != cantidad) {
                throw new IllegalStateException("La asignación repetida cambia la cantidad de paquetes: "
                        + idPlanificado);
            }
            return;
        }

        boolean yaEntregada = envios.lineas.stream().anyMatch(linea ->
                linea.idPlanificado == idPlanificado && linea.estado == EstadoAsignacion.ENTREGADA);
        if (yaEntregada) {
            throw new IllegalStateException("No se puede volver a asignar el pedido/fracción ya entregado: "
                    + idPlanificado);
        }
        boolean yaTrasvasada = envios.lineas.stream().anyMatch(linea ->
                linea.idPlanificado == idPlanificado && linea.estado == EstadoAsignacion.TRASVASADA);
        if (yaTrasvasada) {
            throw new IllegalStateException("La fracción " + idPlanificado
                    + " ya fue trasvasada; debe utilizarse el nuevo identificador de carga");
        }

        List<Linea> abiertas = envios.lineas.stream()
                .filter(linea -> linea.idPlanificado == idPlanificado && linea.abierta())
                .toList();
        List<Linea> propietarios = abiertas.stream().filter(linea -> !linea.esReservaRescate()).toList();
        List<Linea> reservas = abiertas.stream().filter(Linea::esReservaRescate).toList();
        if (propietarios.size() > 1) {
            throw new IllegalStateException("La fracción " + idPlanificado
                    + " ya tiene más de una custodia física activa");
        }
        if (!reservas.isEmpty()) {
            throw new IllegalStateException("La fracción " + idPlanificado
                    + " ya tiene una unidad de rescate reservada");
        }

        List<Integer> productos = envios.productosPara(idPlanificado, cantidad);
        Linea nueva = new Linea(idPlanificado, idVehiculo, cantidad, productos);
        if (!propietarios.isEmpty()) {
            Linea propietario = propietarios.get(0);
            if (propietario.productos.size() != cantidad
                    || !propietario.productos.equals(productos)) {
                throw new IllegalStateException("La reserva de rescate no coincide con los paquetes "
                        + "bajo custodia de " + propietario.idVehiculo);
            }
            nueva.estado = EstadoAsignacion.RESERVADA_RESCATE;
        }
        pedidoDe.put(idPlanificado, idPedido);
        envios.lineas.add(nueva);
    }

    void registrarSalida(String idVehiculo, Collection<Long> ids, LocalDateTime instante) {
        for (long id : ids) {
            Linea linea = abierta(id, idVehiculo);
            if (linea == null || linea.estado != EstadoAsignacion.PROGRAMADA) continue;
            linea.estado = EstadoAsignacion.EN_RUTA;
            linea.horaSalida = instante;
        }
    }

    /** La unidad llegó al cliente: la hora y la ruta dejan de ser estimadas. */
    void registrarLlegada(String idVehiculo, long idPlanificado, LocalDateTime instante,
                          List<PuntoSimulacion> rutaRecorrida) {
        Linea linea = abierta(idPlanificado, idVehiculo);
        if (linea == null || linea.estado != EstadoAsignacion.EN_RUTA) return;
        linea.estado = EstadoAsignacion.EN_ATENCION;
        linea.horaLlegada = instante;
        linea.llegadaReal = true;
        linea.rutaRecorrida = rutaRecorrida;
        linea.rutaPendiente = List.of();
        linea.rutaEstimada = List.of();
    }

    /** La entrega solo puede confirmarse desde la unidad y línea que llegó al cliente. */
    boolean puedeRegistrarEntrega(String idVehiculo, long idPlanificado) {
        Linea linea = abierta(idPlanificado, idVehiculo);
        return linea != null && linea.estado == EstadoAsignacion.EN_ATENCION;
    }

    /**
     * Confirma la entrega efectiva de una fracción concreta. No acepta una línea
     * que siga programada o en ruta, ni una asignación de otro vehículo con el
     * mismo id (por ejemplo, una reserva de rescate).
     */
    boolean registrarEntrega(String idVehiculo, long idPlanificado, LocalDateTime instante) {
        Linea linea = abierta(idPlanificado, idVehiculo);
        if (linea == null || linea.estado != EstadoAsignacion.EN_ATENCION) return false;
        linea.estado = EstadoAsignacion.ENTREGADA;
        linea.horaEntrega = instante;
        return true;
    }

    /** El plan se canceló y los paquetes vuelven a la cola. */
    void registrarReasignacion(String idVehiculo, Collection<Long> ids,
                               List<PuntoSimulacion> rutaRecorrida) {
        for (long id : ids) {
            Linea linea = abierta(id, idVehiculo);
            if (linea == null) continue;
            linea.estado = EstadoAsignacion.REASIGNADA;
            linea.limpiarEstimacion();
            if (linea.horaSalida != null) linea.rutaRecorrida = rutaRecorrida;
        }
    }

    /** La unidad se detuvo con los paquetes a bordo: su llegada deja de ser conocida. */
    void registrarDetencion(String idVehiculo, Collection<Long> ids,
                            List<PuntoSimulacion> rutaRecorrida) {
        for (long id : ids) {
            Linea linea = abierta(id, idVehiculo);
            if (linea == null || linea.estado == EstadoAsignacion.EN_ATENCION
                    || linea.esReservaRescate()) continue;
            linea.limpiarEstimacion();
            if (linea.horaSalida != null) linea.rutaRecorrida = rutaRecorrida;
        }
    }

    /** Divide una línea abierta conservando los números de sus paquetes. */
    void dividir(long idPlanificado, List<Parte> partes) {
        dividir(idPlanificado, partes, null);
    }

    /**
     * Divide únicamente la carga que está bajo custodia de la unidad indicada.
     * Es importante en rescates: el vehículo averiado y el vehículo de rescate
     * pueden referenciar temporalmente el mismo idPlanificado y los mismos
     * paquetes, pero solo se debe fraccionar la línea del propietario físico.
     */
    void dividir(long idPlanificado, List<Parte> partes, String idVehiculo) {
        LineasDePedido envios = lineasDe(idPlanificado);
        if (envios == null) return;
        if (partes == null || partes.isEmpty()
                || partes.stream().anyMatch(p -> p == null || p.cantidad() <= 0)) {
            throw new IllegalArgumentException("Las partes de la división deben tener cantidades positivas");
        }

        List<Linea> candidatas = envios.lineas.stream()
                .filter(linea -> linea.idPlanificado == idPlanificado && linea.abierta())
                .filter(linea -> idVehiculo == null || linea.idVehiculo.equals(idVehiculo))
                .toList();

        // No se puede cambiar la identidad de las fracciones mientras exista
        // una reserva de rescate para el plan original: esa reserva representa
        // los mismos paquetes y quedaría apuntando a una fracción obsoleta.
        // El motor crea las reservas después de dividir la carga averiada; para
        // una división posterior primero debe cancelar el rescate pendiente.
        boolean tieneReservaRescate = envios.lineas.stream().anyMatch(linea ->
                linea.idPlanificado == idPlanificado && linea.esReservaRescate());
        if (tieneReservaRescate) {
            throw new IllegalStateException("No se puede dividir la fracción " + idPlanificado
                    + " mientras tenga un rescate reservado; cancele la reserva antes de dividir");
        }

        // El mismo plan puede aparecer temporalmente en una unidad averiada y
        // en una unidad de rescate. Si no se especifica propietario y hay varias
        // unidades, no se debe dividirlas en bloque ni duplicar sus productos.
        if (idVehiculo == null && candidatas.stream()
                .map(linea -> linea.idVehiculo).distinct().count() > 1) {
            throw new IllegalStateException("La fracción " + idPlanificado
                    + " está reservada por varias unidades; indique el vehículo propietario para dividirla");
        }
        boolean existeOtraCustodiaAbierta = envios.lineas.stream()
                .anyMatch(linea -> linea.idPlanificado == idPlanificado && linea.abierta())
                && candidatas.isEmpty();
        if (existeOtraCustodiaAbierta) {
            throw new IllegalStateException("No se encontró la custodia abierta de la fracción "
                    + idPlanificado + " para el vehículo " + idVehiculo);
        }
        if (candidatas.size() > 1) {
            throw new IllegalStateException("La fracción " + idPlanificado
                    + " tiene más de una línea abierta en la misma unidad");
        }

        int cantidadPartes = partes.stream().mapToInt(Parte::cantidad).sum();
        List<Integer> productos;
        Linea lineaOrigen = candidatas.isEmpty() ? null : candidatas.get(0);
        if (lineaOrigen != null) {
            if (lineaOrigen.esReservaRescate()) {
                throw new IllegalStateException("No se puede dividir una reserva antes de confirmar el trasvase");
            }
            if (cantidadPartes != lineaOrigen.cantidad) {
                throw new IllegalStateException("La división no conserva la cantidad de paquetes de la unidad propietaria");
            }
            productos = lineaOrigen.productos;
        } else {
            // Una división de pedido todavía pendiente no tiene línea física.
            // Se conserva el mapeo si existe; de lo contrario los ids se asignan
            // al crear cada nueva línea.
            productos = envios.productosPorId.getOrDefault(idPlanificado, List.of());
        }
        if (!productos.isEmpty() && productos.size() != cantidadPartes) {
            throw new IllegalStateException("La división no coincide con los identificadores de paquetes registrados");
        }

        Long idPedido = pedidoDe.get(idPlanificado);
        int desde = 0;
        for (Parte parte : partes) {
            int hasta = productos.isEmpty() ? desde : desde + parte.cantidad();
            List<Integer> idsParte = productos.isEmpty()
                    ? List.of()
                    : List.copyOf(productos.subList(desde, hasta));
            envios.productosPorId.put(parte.idPlanificado(), idsParte);
            pedidoDe.put(parte.idPlanificado(), idPedido);
            desde = hasta;
        }

        if (lineaOrigen != null) {
            int posicion = envios.lineas.indexOf(lineaOrigen);
            envios.lineas.remove(posicion);
            int insertar = posicion;
            for (Parte parte : partes) {
                envios.lineas.add(insertar++, lineaOrigen.partir(
                        parte, envios.productosPorId.get(parte.idPlanificado())));
            }
        }
        envios.productosPorId.remove(idPlanificado);
    }

    /**
     * Confirma el cambio físico de custodia. La reserva de rescate debe existir
     * y debe haber exactamente un propietario anterior. Se valida todo antes
     * de modificar estados para que un error no deje los paquetes sin dueño.
     */
    void registrarTrasvase(String idVehiculoDestino, long idOrigen, long idNuevo) {
        LineasDePedido envios = lineasDe(idOrigen);
        if (envios == null || idVehiculoDestino == null || idVehiculoDestino.isBlank()
                || idOrigen == idNuevo) {
            throw new IllegalStateException("No existe un identificador de origen/destino válido para el trasvase "
                    + idOrigen);
        }
        Long idPedidoVisible = pedidoDe.get(idOrigen);
        if (idPedidoVisible == null || pedidoDe.containsKey(idNuevo)
                || envios.lineas.stream().anyMatch(linea -> linea.idPlanificado == idNuevo)) {
            throw new IllegalStateException("El nuevo identificador de carga ya existe o no tiene trazabilidad: "
                    + idNuevo);
        }

        List<Linea> abiertas = envios.lineas.stream()
                .filter(linea -> linea.idPlanificado == idOrigen && linea.abierta())
                .toList();
        List<Linea> reservas = abiertas.stream()
                .filter(Linea::esReservaRescate)
                .filter(linea -> linea.idVehiculo.equals(idVehiculoDestino))
                .toList();
        List<Linea> propietarios = abiertas.stream()
                .filter(linea -> !linea.esReservaRescate())
                .filter(linea -> !linea.idVehiculo.equals(idVehiculoDestino))
                .toList();

        if (reservas.size() != 1 || propietarios.size() != 1) {
            throw new IllegalStateException("Trasvase no verificable para la fracción " + idOrigen
                    + ": se esperaba un propietario y una reserva del vehículo " + idVehiculoDestino);
        }
        Linea origen = propietarios.get(0);
        Linea destino = reservas.get(0);
        if (origen.estado != EstadoAsignacion.EN_RUTA
                || destino.estado != EstadoAsignacion.RESERVADA_RESCATE
                || origen.cantidad != destino.cantidad
                || !origen.productos.equals(destino.productos)) {
            throw new IllegalStateException("La custodia física no coincide con la reserva de rescate "
                    + idOrigen);
        }

        // La mutación se realiza únicamente después de validar ambas líneas.
        origen.estado = EstadoAsignacion.TRASVASADA;
        origen.limpiarEstimacion();
        destino.idPlanificado = idNuevo;
        destino.estado = EstadoAsignacion.PROGRAMADA;
        destino.horaSalida = null;
        destino.horaLlegada = null;
        destino.llegadaReal = false;
        destino.horaEntrega = null;
        destino.rutaRecorrida = List.of();
        destino.rutaPendiente = List.of();
        destino.rutaEstimada = List.of();
        envios.productosPorId.remove(idOrigen);
        envios.productosPorId.put(idNuevo, destino.productos);
        pedidoDe.put(idNuevo, idPedidoVisible);
    }

    /** Actualiza lo aún no ocurrido. Una unidad que ya llegó conserva su hora real. */
    void estimar(String idVehiculo, long idPlanificado, LocalDateTime llegada,
                 List<PuntoSimulacion> rutaRecorrida,
                 List<PuntoSimulacion> rutaPendiente,
                 List<PuntoSimulacion> rutaEstimada) {
        Linea linea = abierta(idPlanificado, idVehiculo);
        if (linea == null || linea.estado == EstadoAsignacion.EN_ATENCION
                || linea.esReservaRescate()) return;
        linea.horaLlegada = llegada;
        linea.rutaRecorrida = rutaRecorrida;
        linea.rutaPendiente = rutaPendiente;
        linea.rutaEstimada = rutaEstimada;
    }

    /** Copia inmutable de los pedidos registrados, del más reciente al más antiguo. */
    List<EnvioSimulacion> construir(List<PedidoCorrida> pedidos) {
        List<EnvioSimulacion> envios = new ArrayList<>(pedidos.size());
        for (PedidoCorrida pedido : pedidos) envios.add(construir(pedido));
        envios.sort(Comparator.comparingLong(EnvioSimulacion::idPedido).reversed());
        return List.copyOf(envios);
    }

    private EnvioSimulacion construir(PedidoCorrida pedido) {
        LineasDePedido envios = porPedido.getOrDefault(pedido.idPedido(), new LineasDePedido());
        Map<ViajeUnidad, List<Linea>> viajes = new LinkedHashMap<>();
        BitSet productosCubiertos = new BitSet();
        BitSet productosEntregados = new BitSet();
        for (Linea linea : envios.lineas) {
            viajes.computeIfAbsent(linea.viaje(), v -> new ArrayList<>()).add(linea);
            if (linea.vigente()) {
                for (int producto : linea.productos) {
                    if (producto <= 0 || producto > pedido.cantidad()) {
                        throw new IllegalStateException("Identificador de paquete fuera del pedido "
                                + pedido.idPedido() + ": " + producto);
                    }
                    if (productosCubiertos.get(producto)) {
                        throw new IllegalStateException("Paquete con doble custodia física: "
                                + pedido.idPedido() + "-" + producto);
                    }
                    productosCubiertos.set(producto);
                }
            }
            if (linea.estado == EstadoAsignacion.ENTREGADA) {
                for (int producto : linea.productos) productosEntregados.set(producto);
            }
        }
        int cubierta = productosCubiertos.cardinality();
        int entregada = productosEntregados.cardinality();
        List<Asignacion> asignaciones = new ArrayList<>();
        for (List<Linea> viaje : viajes.values()) {
            List<Integer> productos = viaje.stream().flatMap(l -> l.productos.stream()).sorted().toList();
            int cantidad = viaje.stream().mapToInt(l -> l.cantidad).sum();
            asignaciones.add(viaje.get(0).aAsignacion(pedido.idPedido(), cantidad, productos));
        }
        int sinUnidad = Math.max(0, pedido.cantidad() - cubierta);
        // La cabecera del pedido nunca puede ocultar paquetes sin cobertura.
        // Esto también permite detectar un estado ENTREGADO inconsistente.
        if (sinUnidad > 0) {
            asignaciones.add(new Asignacion(null, EstadoAsignacion.SIN_ASIGNAR, sinUnidad,
                    identificadores(pedido.idPedido(), envios.productosLibres(sinUnidad)),
                    List.of(), List.of(), List.of(), null, null, false, null));
        }
        EstadoPedido estadoVisible = pedido.estado();
        if (entregada >= pedido.cantidad()) {
            estadoVisible = EstadoPedido.ENTREGADO;
        } else if (estadoVisible == EstadoPedido.ENTREGADO) {
            boolean enProceso = envios.lineas.stream().anyMatch(linea -> linea.vigente()
                    && linea.estado != EstadoAsignacion.ENTREGADA);
            estadoVisible = enProceso ? EstadoPedido.EN_RUTA : EstadoPedido.PENDIENTE;
        }
        return new EnvioSimulacion(pedido.idPedido(), pedido.idCliente(),
                new PuntoSimulacion(pedido.x(), pedido.y()), pedido.horasLimite(),
                pedido.fechaRegistro(), pedido.fechaLimite(), estadoVisible, pedido.cantidad(),
                entregada, entregada > 0 && entregada < pedido.cantidad(), asignaciones);
    }

    private static List<String> identificadores(long idPedido, List<Integer> productos) {
        List<String> ids = new ArrayList<>(productos.size());
        for (int n : productos) ids.add(idPedido + "-" + n);
        return ids;
    }
}
