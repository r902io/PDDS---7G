package pe.edu.pucp.sisrap.simulacion.aplicacion;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;

import pe.edu.pucp.sisrap.almacen.dominio.Almacen;
import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.ParametrosAverias;
import pe.edu.pucp.sisrap.flota.dominio.AveriaVehiculo;
import pe.edu.pucp.sisrap.flota.dominio.TipoAveria;
import pe.edu.pucp.sisrap.flota.dominio.Vehiculo;
import pe.edu.pucp.sisrap.geografia.dominio.Nodo;
import pe.edu.pucp.sisrap.parametros.dominio.Configuracion;
import pe.edu.pucp.sisrap.parametros.dominio.ReglasPlanificacion;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.pedido.dominio.PedidoOperativo;
import pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ContextoPlanificacion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Ruta;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Solucion;
import pe.edu.pucp.sisrap.simulacion.dominio.ConfiguracionSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.ContextoOperativo;
import pe.edu.pucp.sisrap.simulacion.dominio.DiagnosticoPlanificacion;
import pe.edu.pucp.sisrap.simulacion.dominio.EstadoSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.IncumplimientoPedido;
import pe.edu.pucp.sisrap.simulacion.dominio.PedidoCorrida;
import pe.edu.pucp.sisrap.simulacion.dominio.PerfilFlotaSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.PuntoSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.RecorridoVehiculo;
import pe.edu.pucp.sisrap.simulacion.dominio.RepositorioSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.ResultadoCorrida;
import pe.edu.pucp.sisrap.simulacion.dominio.ResumenPedidosSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.VehiculoPersistido;
import pe.edu.pucp.sisrap.simulacion.dominio.VehiculoSnapshot;

/**
 * Repositorio de la corrida sin base de datos, para probar el motor.
 *
 * <p>Conserva el comportamiento de la versión JDBC que importa para la duración de
 * las averías: el calendario de incidencias y la flota publicada se guardan en caché,
 * y el estado de cada unidad solo se recalcula al sincronizar la disponibilidad.</p>
 */
final class RepositorioSimulacionEnMemoria implements RepositorioSimulacion {

    static final Nodo CENTRAL = new Nodo(25, 15);

    private record Mantenimiento(String idVehiculo, LocalDateTime inicio, LocalDateTime fin) { }

    private final Map<String, VehiculoPersistido> flota = new LinkedHashMap<>();
    private final List<AveriaVehiculo> averias = new ArrayList<>();
    private final List<Mantenimiento> mantenimientos = new ArrayList<>();
    private final ParametrosAverias parametros;
    private List<AveriaVehiculo> averiasEnCache;
    private List<VehiculoSnapshot> flotaEnCache;

    final List<Pedido> pendientes = new ArrayList<>();
    final Map<Long, LocalDateTime> entregados = new LinkedHashMap<>();
    final Set<Long> reencolados = new HashSet<>();

    RepositorioSimulacionEnMemoria(ParametrosAverias parametros) {
        this.parametros = parametros;
    }

    void agregarVehiculo(String id) {
        flota.put(id, new VehiculoPersistido(id, "DISPONIBLE", CENTRAL.getX(), CENTRAL.getY()));
    }

    void agregarMantenimiento(String id, LocalDateTime inicio, LocalDateTime fin) {
        mantenimientos.add(new Mantenimiento(id, inicio, fin));
    }

    /** Lo mismo que guarda JdbcVehiculos al registrar una avería: no avisa a las cachés de la corrida. */
    AveriaVehiculo guardarAveria(String id, TipoAveria tipo, LocalDateTime ocurrencia, LocalDateTime retorno) {
        VehiculoPersistido v = flota.get(id);
        AveriaVehiculo averia = new AveriaVehiculo(averias.size() + 1L, id, tipo, v.x(), v.y(), ocurrencia, retorno, true);
        averias.add(averia);
        flota.put(id, new VehiculoPersistido(id, "EN_AVERIA", v.x(), v.y()));
        return averia;
    }

    private List<AveriaVehiculo> calendarioAverias() {
        if (averiasEnCache == null) averiasEnCache = List.copyOf(averias);
        return averiasEnCache;
    }

    private NavigableSet<LocalDateTime> instantesDisponibilidad() {
        NavigableSet<LocalDateTime> instantes = new TreeSet<>();
        for (AveriaVehiculo a : calendarioAverias()) {
            instantes.add(a.fechaOcurrencia());
            instantes.add(a.horaRetornoEstimada());
            parametros.traslado(a.tipoAveria(), a.fechaOcurrencia()).ifPresent(instantes::add);
        }
        for (Mantenimiento m : mantenimientos) {
            instantes.add(m.inicio());
            instantes.add(m.fin());
        }
        return instantes;
    }

    @Override
    public void invalidarCacheOperativo() { averiasEnCache = null; }

    @Override
    public LocalDateTime proximoEvento(LocalDateTime desde, LocalDateTime hasta) {
        LocalDateTime siguiente = instantesDisponibilidad().higher(desde);
        return siguiente != null && siguiente.isBefore(hasta) ? siguiente : hasta;
    }

    @Override
    public boolean cambiaDisponibilidadEntre(LocalDateTime desde, LocalDateTime hasta) {
        LocalDateTime siguiente = instantesDisponibilidad().higher(desde);
        return siguiente != null && !siguiente.isAfter(hasta);
    }

    @Override
    public Map<String, AveriaVehiculo> cargarAveriasActivas(LocalDateTime reloj) {
        Map<String, AveriaVehiculo> activas = new HashMap<>();
        for (AveriaVehiculo a : calendarioAverias()) if (a.vigenteEn(reloj)) activas.put(a.idVehiculo(), a);
        return Map.copyOf(activas);
    }

    @Override
    public void sincronizarDisponibilidad(LocalDateTime reloj) { sincronizarYCargarDisponibilidad(reloj); }

    @Override
    public Map<String, VehiculoPersistido> sincronizarYCargarDisponibilidad(LocalDateTime reloj) {
        for (VehiculoPersistido v : List.copyOf(flota.values())) {
            AveriaVehiculo averia = averias.stream()
                    .filter(a -> a.idVehiculo().equals(v.idVehiculo()) && a.vigenteEn(reloj))
                    .findFirst().orElse(null);
            boolean mantenimiento = mantenimientos.stream().anyMatch(m -> m.idVehiculo().equals(v.idVehiculo())
                    && !m.inicio().isAfter(reloj) && m.fin().isAfter(reloj));
            VehiculoPersistido nuevo = v;
            if (averia != null) {
                boolean enTaller = parametros.traslado(averia.tipoAveria(), averia.fechaOcurrencia())
                        .filter(t -> !reloj.isBefore(t)).isPresent();
                nuevo = new VehiculoPersistido(v.idVehiculo(), "EN_AVERIA",
                        enTaller ? CENTRAL.getX() : averia.ubicacionX(),
                        enTaller ? CENTRAL.getY() : averia.ubicacionY());
            } else if (mantenimiento) {
                nuevo = new VehiculoPersistido(v.idVehiculo(), "EN_MANTENIMIENTO", v.x(), v.y());
            } else if (!"EN_RUTA".equals(v.estado())) {
                nuevo = new VehiculoPersistido(v.idVehiculo(), "DISPONIBLE", v.x(), v.y());
            }
            flota.put(v.idVehiculo(), nuevo);
        }
        flotaEnCache = null;
        return Map.copyOf(flota);
    }

    @Override
    public boolean tieneMantenimientoProgramado(String id, LocalDateTime desde, LocalDateTime hasta) {
        return mantenimientos.stream().anyMatch(m -> m.idVehiculo().equals(id)
                && m.inicio().isBefore(hasta) && m.fin().isAfter(desde));
    }

    @Override
    public List<VehiculoSnapshot> cargarVehiculosSnapshot() {
        if (flotaEnCache == null) {
            flotaEnCache = flota.values().stream().map(v -> new VehiculoSnapshot(
                    v.idVehiculo(), v.estado(), v.x(), v.y(), null, List.of(), 24, 0, 0, 0)).toList();
        }
        return flotaEnCache;
    }

    @Override
    public Map<String, VehiculoPersistido> cargarVehiculosPersistidos() { return Map.copyOf(flota); }

    @Override
    public void actualizarPosiciones(Map<String, PuntoSimulacion> posiciones) {
        posiciones.forEach((id, p) -> flota.computeIfPresent(id,
                (clave, v) -> new VehiculoPersistido(clave, v.estado(), p.x(), p.y())));
        flotaEnCache = null;
    }

    @Override
    public void actualizarEstadoVehiculo(String id, String estado) {
        flota.computeIfPresent(id, (clave, v) -> new VehiculoPersistido(clave, estado, v.x(), v.y()));
        flotaEnCache = null;
    }

    @Override
    public ContextoOperativo cargarContexto(String perfil, LocalDateTime reloj, LocalDateTime finVentana) {
        List<Vehiculo> vehiculos = flota.values().stream().map(v -> {
            Vehiculo vehiculo = new Vehiculo(v.idVehiculo(), 24, 40, 8, new Nodo(v.x(), v.y()));
            vehiculo.setDisponible("DISPONIBLE".equals(v.estado()));
            return vehiculo;
        }).toList();
        ReglasPlanificacion reglas = new ReglasPlanificacion(1, 1, false, true, 70, 50);
        return new ContextoOperativo(configuracion(), new ContextoPlanificacion(
                List.copyOf(pendientes), vehiculos, cargarAlmacenesActuales(), reloj, reglas,
                Set.of(), true, List.of(), Map.of()));
    }

    @Override
    public List<Almacen> cargarAlmacenesActuales() {
        return List.of(new Almacen("ALM-CENTRAL", CENTRAL, null, null));
    }

    @Override
    public void marcarPedidosEnRuta(Collection<Long> ids) {
        pendientes.removeIf(p -> ids.contains(p.getIdPedido()));
    }

    @Override
    public void reencolarPedidos(Collection<Long> ids, LocalDateTime reloj) { reencolados.addAll(ids); }

    @Override
    public void entregarPedido(long idPedido, LocalDateTime fechaEntrega) { entregados.put(idPedido, fechaEntrega); }

    @Override
    public List<PerfilFlotaSimulacion> cargarPerfilesFlota() {
        return flota.keySet().stream().map(id -> new PerfilFlotaSimulacion(id, "AUTO", 8)).toList();
    }

    @Override
    public ResumenPedidosSimulacion resumirPedidos(LocalDateTime inicio, LocalDateTime fin, LocalDateTime reloj) {
        return new ResumenPedidosSimulacion(0, 0, 0, 0, 0, 0, 0, 0, 0, 0);
    }

    // --- Operaciones sin efecto para estas pruebas ---

    @Override public void prepararEjecucion(ConfiguracionSimulacion configuracion) { averiasEnCache = null; flotaEnCache = null; }
    @Override public void publicarPedidosHasta(LocalDateTime reloj) { }
    @Override public List<PedidoCorrida> listarPedidosCorrida() { return List.of(); }
    @Override public List<Pedido> cargarPrevisionDiaria(LocalDate fecha, LocalDateTime desde) { return List.of(); }
    @Override public PedidoOperativo registrarPedidoManual(String cliente, int cantidad, TipoPrioridad prioridad,
                                                           int x, int y, LocalDateTime fecha) { return null; }
    @Override public void registrarDiagnosticos(long id, List<DiagnosticoPlanificacion> diagnosticos) { }
    @Override public void guardarPlan(long id, LocalDateTime reloj, Solucion solucion, List<Ruta> rutas,
                                      double beta1, double beta2, double beta3) { }
    @Override public ResultadoCorrida consultarResultado(long id) { return null; }
    @Override public void guardarRecorridos(long id, List<RecorridoVehiculo.Registro> registros) { }
    @Override public List<RecorridoVehiculo.Resumen> resumirRecorridos(long id) { return List.of(); }
    @Override public RecorridoVehiculo.Detalle consultarRecorrido(long id, String idVehiculo) { return null; }
    @Override public long crearEjecucion(ConfiguracionSimulacion c, String algoritmo, String perfil) { return 1L; }
    @Override public void actualizarEjecucion(long id, EstadoSimulacion estado, LocalDateTime reloj) { }
    @Override public void finalizarEjecucion(long id, EstadoSimulacion estado, LocalDateTime reloj, long ms) { }
    @Override public Set<String> cargarNodosBloqueados(LocalDateTime reloj) { return Set.of(); }
    @Override public int contarBloqueosActivos(LocalDateTime reloj) { return 0; }
    @Override public boolean activarIncidenciasProgramadas(LocalDateTime reloj) { return false; }
    @Override public long idPedidoVisible(long idPedido) { return idPedido; }
    @Override public List<Pedido> dividirPedidoEnRuta(Pedido pedido, int capacidad) { return List.of(pedido); }
    @Override public List<Pedido> registrarTrasvase(List<Pedido> pedidos, String idVehiculo) { return pedidos; }
    @Override public void registrarArribo(long idPedido, LocalDateTime fecha) { }
    @Override public void marcarPedidosRetrasados(LocalDateTime reloj) { }
    @Override public Optional<IncumplimientoPedido> primerVencimientoEntre(LocalDateTime a, LocalDateTime b) { return Optional.empty(); }
    @Override public Optional<IncumplimientoPedido> primerIncumplimiento(LocalDateTime reloj) { return Optional.empty(); }
    @Override public void guardarColapso(long id, IncumplimientoPedido incumplimiento) { }
    @Override public boolean consumirStock(String idAlmacen, int cantidad) { return true; }
    @Override public void devolverStock(String idAlmacen, int cantidad) { }
    @Override public void recargarAlmacenesSiCorresponde(LocalDateTime desde, LocalDateTime hasta) { }

    private static Configuracion configuracion() {
        Map<String, String> v = new HashMap<>();
        v.put("ga.poblacion", "60"); v.put("ga.generaciones", "150"); v.put("ga.cruzamiento", "0.9");
        v.put("ga.mutacion", "0.01"); v.put("ga.elitismo", "1"); v.put("ga.torneo", "2");
        v.put("ga.proporcionVoraz", "0.5"); v.put("sa.temperaturaInicial", "1000"); v.put("sa.temperaturaFinal", "1");
        v.put("sa.enfriamiento", "0.95"); v.put("sa.iteraciones", "40"); v.put("sa.recalentamiento", "0.3");
        v.put("sa.calibrar", "true"); v.put("sa.aceptacion", "0.6"); v.put("sa.muestras", "100");
        v.put("sa.maxNiveles", "1000"); v.put("busqueda.movimientos", "DOS_OPT,SWAP,RELOCATE,CROSS_ROUTE,VEHICLE_CHANGE");
        v.put("objetivo.beta1", "100"); v.put("objetivo.beta2", "1000"); v.put("objetivo.beta3", "10000");
        v.put("operacion.servicioHoras", "1"); v.put("operacion.servicioDentroPlazo", "true");
        v.put("operacion.distanciaNodoKm", "1"); v.put("operacion.incluirRetorno", "true");
        return new Configuracion(v);
    }
}
