package pe.edu.pucp.sisrap.simulacion.dominio;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;

import pe.edu.pucp.sisrap.flota.dominio.AveriaVehiculo;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Ruta;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Solucion;

public interface RepositorioSimulacion {

    /** Datos de un pedido importado durante una operación activa. La fecha de llegada
     * se determina en el backend para todo el lote, usando una única lectura del reloj. */
    record PedidoManualLote(
            String cliente,
            int cantidad,
            pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad prioridad,
            int x,
            int y
    ) { }

    void prepararEjecucion(ConfiguracionSimulacion configuracion);

    void publicarPedidosHasta(LocalDateTime reloj);

    /** Pedidos ya registrados en la corrida, sin consultar la base de datos. */
    List<PedidoCorrida> listarPedidosCorrida();

    List<Pedido> cargarPrevisionDiaria(LocalDate fecha, LocalDateTime disponibleDesde);


    pe.edu.pucp.sisrap.pedido.dominio.PedidoOperativo registrarPedidoManual(
            String cliente, int cantidad, pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad prioridad,
            int x, int y, LocalDateTime fecha);

    /** Registra un archivo completo con una misma fecha de llegada del reloj simulado. */
    List<pe.edu.pucp.sisrap.pedido.dominio.PedidoOperativo> registrarPedidosManualLote(
            List<PedidoManualLote> pedidos, LocalDateTime fecha);

    void registrarDiagnosticos(long idSimulacion, List<DiagnosticoPlanificacion> diagnosticos);

    void guardarPlan(long idSimulacion, LocalDateTime reloj, Solucion solucion,
                    List<Ruta> rutasAceptadas, double beta1, double beta2, double beta3);

    ResultadoCorrida consultarResultado(long idSimulacion);

    /** Guarda en lotes nodos recorridos y cambios de fase sin mezclarlos entre corridas. */
    void guardarRecorridos(long idSimulacion, List<RecorridoVehiculo.Registro> registros);

    List<RecorridoVehiculo.Resumen> resumirRecorridos(long idSimulacion);

    RecorridoVehiculo.Detalle consultarRecorrido(long idSimulacion, String idVehiculo);

    long crearEjecucion(
            ConfiguracionSimulacion configuracion,
            String algoritmo,
            String perfil);

    void actualizarEjecucion(
            long idSimulacion,
            EstadoSimulacion estado,
            LocalDateTime reloj);

    void finalizarEjecucion(
            long idSimulacion,
            EstadoSimulacion estado,
            LocalDateTime reloj,
            long tiempoRealMs);

    ContextoOperativo cargarContexto(
            String perfil,
            LocalDateTime reloj,
            LocalDateTime finVentana);

    /** Carga únicamente almacenes; evita construir vehículos y pedidos al cerrar una ruta. */
    List<pe.edu.pucp.sisrap.almacen.dominio.Almacen> cargarAlmacenesActuales();

    Set<String> cargarNodosBloqueados(LocalDateTime reloj);

    int contarBloqueosActivos(LocalDateTime reloj);

    Map<String, VehiculoPersistido> cargarVehiculosPersistidos();

    Map<String, AveriaVehiculo> cargarAveriasActivas(LocalDateTime reloj);

    List<VehiculoSnapshot> cargarVehiculosSnapshot();

    List<PerfilFlotaSimulacion> cargarPerfilesFlota();

    boolean activarIncidenciasProgramadas(LocalDateTime reloj);

    /** True when the vehicle's scheduled maintenance conflicts with this complete trip. */
    boolean tieneMantenimientoProgramado(String idVehiculo, LocalDateTime desde,
                                        LocalDateTime hasta);

    void sincronizarDisponibilidad(LocalDateTime reloj);

    /** Estado resultante de la misma sincronización, sin releer la flota en JDBC. */
    default Map<String, VehiculoPersistido> sincronizarYCargarDisponibilidad(LocalDateTime reloj) {
        sincronizarDisponibilidad(reloj);
        return cargarVehiculosPersistidos();
    }


    long idPedidoVisible(long idPedidoPlanificado);

    /** Divide una carga ya embarcada en entregas parciales para su trasvase. */
    List<Pedido> dividirPedidoEnRuta(Pedido pedido, int capacidadPorVehiculo);

    /** Divide una carga en ruta conservando explícitamente la custodia del vehículo. */
    default List<Pedido> dividirPedidoEnRuta(
            Pedido pedido, int capacidadPorVehiculo, String idVehiculo) {
        return dividirPedidoEnRuta(pedido, capacidadPorVehiculo);
    }

    /** Extrae una fracción de un pedido aún pendiente y deja el remanente en cola. */
    List<Pedido> dividirPedidoPendiente(Pedido pedido, int cantidadPrimeraParte);

    /** Cambia la custodia de los paquetes al vehículo que los recoge. */
    List<Pedido> registrarTrasvase(List<Pedido> pedidos, String idVehiculo);

    /**
     * Reasigna una fracción de producto P que ya está físicamente a bordo
     * desde un pedido menos urgente hacia otro pedido pendiente de igual cantidad.
     * La carga física no cambia; solo cambia el pedido/cliente al que se destina.
     * Devuelve la fracción del pedido destino que quedó asignada al vehículo.
     */
    Pedido reasignarCargaEnRuta(Pedido origen, Pedido destino, String idVehiculo, LocalDateTime reloj);

    void marcarPedidosEnRuta(Collection<Long> idsPedidos);

    void reencolarPedidos(Collection<Long> idsPedidos, LocalDateTime reloj);

    /** Confirma en persistencia la entrega; false si la fracción no estaba en ruta. */
    boolean entregarPedido(long idPedido, LocalDateTime fechaEntrega);

    void registrarArribo(long idPedido, LocalDateTime fechaArribo);

    void marcarPedidosRetrasados(LocalDateTime reloj);

    java.util.Optional<IncumplimientoPedido> primerVencimientoEntre(
            LocalDateTime desde, LocalDateTime hasta);

    java.util.Optional<IncumplimientoPedido> primerIncumplimiento(LocalDateTime reloj);

    void guardarColapso(long idSimulacion, IncumplimientoPedido incumplimiento);

    void actualizarPosiciones(Map<String, PuntoSimulacion> posiciones);

    void actualizarEstadoVehiculo(String idVehiculo, String estado);

    boolean consumirStock(String idAlmacen, int cantidad);

    void devolverStock(String idAlmacen, int cantidad);

    void recargarAlmacenesSiCorresponde(
            LocalDateTime desde,
            LocalDateTime hasta);

    ResumenPedidosSimulacion resumirPedidos(
            LocalDateTime inicio,
            LocalDateTime fin,
            LocalDateTime reloj);
    default List<pe.edu.pucp.sisrap.experimentacion.dominio.Bloqueo> cargarCalendarioBloqueos(
            LocalDateTime desde, LocalDateTime hasta) { return List.of(); }

    default LocalDateTime proximoEvento(LocalDateTime desde, LocalDateTime hasta) { return hasta; }

    /** Invalida calendarios operativos precargados cuando cambia una incidencia o mantenimiento. */
    default void invalidarCacheOperativo() { }
}
