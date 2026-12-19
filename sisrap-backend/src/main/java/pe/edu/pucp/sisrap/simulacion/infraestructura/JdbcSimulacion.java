package pe.edu.pucp.sisrap.simulacion.infraestructura;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Time;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.NavigableMap;
import java.util.NavigableSet;
import java.util.PriorityQueue;
import java.util.TreeMap;
import java.util.TreeSet;

import javax.sql.DataSource;

import org.springframework.stereotype.Repository;
import org.springframework.beans.factory.annotation.Value;
import pe.edu.pucp.sisrap.experimentacion.dominio.Bloqueo;

import pe.edu.pucp.sisrap.almacen.dominio.Almacen;
import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionOperativa;
import pe.edu.pucp.sisrap.flota.dominio.Vehiculo;
import pe.edu.pucp.sisrap.flota.dominio.AveriaVehiculo;
import pe.edu.pucp.sisrap.flota.dominio.TipoAveria;
import pe.edu.pucp.sisrap.geografia.dominio.Nodo;
import pe.edu.pucp.sisrap.parametros.dominio.Configuracion;
import pe.edu.pucp.sisrap.parametros.dominio.ReglasPlanificacion;
import pe.edu.pucp.sisrap.parametros.infraestructura.JdbcParametros;
import pe.edu.pucp.sisrap.pedido.dominio.EstadoPedido;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.pedido.dominio.PedidoOperativo;
import pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ContextoPlanificacion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Ruta;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Solucion;
import pe.edu.pucp.sisrap.simulacion.dominio.ConfiguracionSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.IncumplimientoPedido;
import pe.edu.pucp.sisrap.simulacion.dominio.ContextoOperativo;
import pe.edu.pucp.sisrap.simulacion.dominio.EstadoSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.EscenarioSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.PuntoSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.RepositorioSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.ResultadoCorrida;
import pe.edu.pucp.sisrap.simulacion.dominio.DiagnosticoPlanificacion;
import pe.edu.pucp.sisrap.simulacion.dominio.RecorridoVehiculo;
import pe.edu.pucp.sisrap.simulacion.dominio.ResumenPedidosSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.VehiculoPersistido;
import pe.edu.pucp.sisrap.simulacion.dominio.PedidoCorrida;
import pe.edu.pucp.sisrap.simulacion.dominio.VehiculoSnapshot;

@Repository
public class JdbcSimulacion implements RepositorioSimulacion {

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger(JdbcSimulacion.class);
    private static final long BLOQUE_IDS_SINTETICOS = 1_000_000L;

    private final DataSource fuente;
    private final pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario escenarios;
    private pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.ParametrosAverias parametrosAverias =
            pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.ParametrosAverias.predeterminados();

    @Value("${sisrap.simulacion.archivos-dir:${SISRAP_DATOS_DIR:datos-caso}}")
    private String directorioHistoricos = "";
    private ProgramadorIncidenciasHistoricas programadorIncidencias;
    private final PriorityQueue<Bloqueo> bloqueosProgramados = new PriorityQueue<>(
            Comparator.comparing(Bloqueo::inicio).thenComparing(Bloqueo::fin));
    private final PriorityQueue<ProgramadorIncidenciasHistoricas.MantenimientoProgramado>
            mantenimientosProgramados = new PriorityQueue<>(Comparator
                    .comparing(ProgramadorIncidenciasHistoricas.MantenimientoProgramado::inicio)
                    .thenComparing(ProgramadorIncidenciasHistoricas.MantenimientoProgramado::idVehiculo)
                    .thenComparing(ProgramadorIncidenciasHistoricas.MantenimientoProgramado::fin));
    private LocalDate ultimoDiaIncidencias;
    private ConfiguracionSimulacion configuracionIncidencias;
    private int anchoIncidencias;
    private int altoIncidencias;
    private Set<String> idsIncidencias = Set.of();

    /** Pedidos de la ejecución activa. Nunca se persisten en la tabla histórica. */
    private final Map<Long, PedidoSimulado> pedidosSimulados = new LinkedHashMap<>();
    /** Índice temporal: evita recorrer todos los pedidos en cada avance del reloj. */
    private final NavigableMap<LocalDateTime, Set<Long>> pedidosPorLlegada = new TreeMap<>();
    /** Índice temporal de vencimientos y pedidos asociados. */
    private final NavigableMap<LocalDateTime, Set<Long>> pedidosPorVencimiento = new TreeMap<>();
    /** Índice incremental: solo contiene pedidos/fracciones que pueden entrar al planificador. */
    private final Set<Long> idsPedidosPlanificables = new HashSet<>();
    private LocalDateTime ultimoVencimientoMarcado;
    private LocalDateTime ultimoVencimientoRevisado;
    private final Map<Long, FraccionPedido> fracciones = new LinkedHashMap<>();
    private long siguienteFraccion = -1L;
    private ConfiguracionSimulacion configuracionDemanda;
    private LocalDate ultimoDiaGenerado;
    private Map<LocalDate, Integer> demandaHistoricaPorFecha = Map.of();
    private Map<LocalDate, Long> paquetesHistoricosPorFecha = Map.of();
    private List<LocalDate> fechasHistoricasConDemanda = List.of();
    private LocalDate inicioCacheBloquePlantillas;
    private Map<LocalDate, List<PlantillaHistorica>> cachePlantillasBloque = Map.of();
    private pe.edu.pucp.sisrap.simulacion.dominio.ModeloDemandaColapso modeloColapso;

    @Value("${sisrap.colapso.tasa-aumento-respaldo:0.05}")
    private double tasaAumentoRespaldo = 0.05;
    @Value("${sisrap.colapso.probabilidad-aumento-respaldo:0.5}")
    private double probabilidadAumentoRespaldo = 0.5;
    private LocalDateTime turnoAsignado;

    private record ResumenCache(LocalDateTime inicio, LocalDateTime fin,
                                LocalDateTime reloj, LocalDateTime proximoVencimiento,
                                ResumenPedidosSimulacion valor) {}
    private ResumenCache resumenCache;

    private record MantenimientoCache(String idVehiculo, LocalDateTime inicio, LocalDateTime fin) {}
    private record CacheEventosOperativos(
            List<AveriaVehiculo> averias,
            List<MantenimientoCache> mantenimientos,
            List<Bloqueo> bloqueos,
            Map<Bloqueo, Set<String>> nodosPorBloqueo,
            NavigableSet<LocalDateTime> instantes,
            NavigableSet<LocalDateTime> instantesBloqueos) {}

    /** Datos inmutables de la corrida: se consultan una vez y se invalidan ante cambios operativos. */
    private CacheEventosOperativos cacheEventosOperativos;
    private LocalDateTime relojBloqueosCache;
    private Set<String> nodosBloqueadosCache = Set.of();
    private int cantidadBloqueosCache;
    private List<VehiculoSnapshot> vehiculosSnapshotCache;
    private record AlmacenCache(String idAlmacen, Nodo ubicacion,
                                Integer capacidadMaxima, Integer stockActual) {}
    private record DimensionesCache(int ancho, int alto) {}
    private List<AlmacenCache> almacenesCache;
    private DimensionesCache dimensionesCache;
    private Map<String, LocalTime> horariosRecarga;

    public JdbcSimulacion(DataSource fuente,
            pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario escenarios) {
        this.fuente = fuente;
        this.escenarios = escenarios;
    }

    @Override
    public synchronized void invalidarCacheOperativo() {
        cacheEventosOperativos = null;
        relojBloqueosCache = null;
        nodosBloqueadosCache = Set.of();
        cantidadBloqueosCache = 0;
    }

    private CacheEventosOperativos cacheEventos() {
        if (cacheEventosOperativos != null) return cacheEventosOperativos;
        if (configuracionIncidencias == null) {
            cacheEventosOperativos = new CacheEventosOperativos(
                    List.of(), List.of(), List.of(), Map.of(),
                    Collections.unmodifiableNavigableSet(new TreeSet<>()),
                    Collections.unmodifiableNavigableSet(new TreeSet<>()));
            return cacheEventosOperativos;
        }

        LocalDateTime inicio = configuracionIncidencias.fechaHoraInicio();
        LocalDateTime fin = configuracionIncidencias.fechaHoraFin();

        List<AveriaVehiculo> averias = new ArrayList<>();
        Map<String, MantenimientoCache> mantenimientos = new LinkedHashMap<>();
        Map<String, Bloqueo> bloqueos = new LinkedHashMap<>();
        NavigableSet<LocalDateTime> instantes = new TreeSet<>();
        NavigableSet<LocalDateTime> instantesBloqueos = new TreeSet<>();

        try (Connection cn = fuente.getConnection()) {
            try (PreparedStatement ps = cn.prepareStatement("""
                    SELECT i.id_incidencia, i.fecha_ocurrencia,
                           a.id_vehiculo, a.tipo_averia, a.ubicacion_x,
                           a.ubicacion_y, a.hora_retorno_estimada
                    FROM incidencia i
                    JOIN averia a ON a.id_incidencia = i.id_incidencia
                    WHERE i.activa = TRUE
                      AND i.fecha_ocurrencia <= ?
                      AND (a.hora_retorno_estimada IS NULL OR a.hora_retorno_estimada > ?)
                    ORDER BY i.fecha_ocurrencia DESC, i.id_incidencia DESC
                    """)) {
                ps.setTimestamp(1, Timestamp.valueOf(fin));
                ps.setTimestamp(2, Timestamp.valueOf(inicio));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Timestamp retorno = rs.getTimestamp("hora_retorno_estimada");
                        AveriaVehiculo averia = new AveriaVehiculo(
                                rs.getLong("id_incidencia"), rs.getString("id_vehiculo"),
                                TipoAveria.valueOf(rs.getString("tipo_averia")),
                                rs.getInt("ubicacion_x"), rs.getInt("ubicacion_y"),
                                rs.getTimestamp("fecha_ocurrencia").toLocalDateTime(),
                                retorno == null ? null : retorno.toLocalDateTime(), true);
                        averias.add(averia);
                        instantes.add(averia.fechaOcurrencia());
                        if (averia.horaRetornoEstimada() != null) instantes.add(averia.horaRetornoEstimada());
                        if (averia.tipoAveria() != TipoAveria.TIPO1_MENOR) {
                            instantes.add(averia.fechaOcurrencia().plusMinutes(Math.round(parametrosAverias.horasAntesTrasladoCentral() * 60)));
                        }
                    }
                }
            }

            try (PreparedStatement ps = cn.prepareStatement("""
                    SELECT id_vehiculo, fecha_inicio, fecha_fin
                    FROM mantenimiento_vehiculo
                    WHERE activo = TRUE AND fecha_inicio < ? AND fecha_fin > ?
                    ORDER BY fecha_inicio
                    """)) {
                ps.setTimestamp(1, Timestamp.valueOf(fin));
                ps.setTimestamp(2, Timestamp.valueOf(inicio));
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        MantenimientoCache m = new MantenimientoCache(
                                rs.getString(1), rs.getTimestamp(2).toLocalDateTime(),
                                rs.getTimestamp(3).toLocalDateTime());
                        mantenimientos.put(claveMantenimiento(m), m);
                        instantes.add(m.inicio());
                        instantes.add(m.fin());
                    }
                }
            }

            try (PreparedStatement ps = cn.prepareStatement("""
                    SELECT b.id_incidencia, b.fecha_inicio, b.fecha_fin, bn.x, bn.y
                    FROM bloqueo b
                    JOIN incidencia i ON i.id_incidencia = b.id_incidencia
                    JOIN bloqueo_nodo bn ON bn.id_incidencia = b.id_incidencia
                    WHERE i.activa = TRUE AND b.fecha_inicio <= ? AND b.fecha_fin > ?
                    ORDER BY b.id_incidencia, bn.orden
                    """)) {
                ps.setTimestamp(1, Timestamp.valueOf(fin));
                ps.setTimestamp(2, Timestamp.valueOf(inicio));
                Map<Long, List<Nodo>> nodos = new LinkedHashMap<>();
                Map<Long, LocalDateTime> inicios = new HashMap<>(), fines = new HashMap<>();
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long id = rs.getLong(1);
                        inicios.put(id, rs.getTimestamp(2).toLocalDateTime());
                        fines.put(id, rs.getTimestamp(3).toLocalDateTime());
                        nodos.computeIfAbsent(id, k -> new ArrayList<>())
                                .add(new Nodo(rs.getInt(4), rs.getInt(5)));
                    }
                }
                nodos.forEach((id, vertices) -> {
                    Bloqueo b = new Bloqueo(inicios.get(id), fines.get(id), vertices);
                    bloqueos.put(claveBloqueo(b), b);
                    instantes.add(b.inicio());
                    instantes.add(b.fin());
                    instantesBloqueos.add(b.inicio());
                    instantesBloqueos.add(b.fin());
                });
            }
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo precargar el calendario operativo", e);
        }

        // Los calendarios sintéticos son deterministas por semilla; se generan una sola vez por corrida.
        if (programadorIncidencias != null) {
            LocalDate desdeDia = inicio.toLocalDate().minusDays(
                    programadorIncidencias.diasAntelacionBloqueos());
            LocalDate hastaDia = fin.toLocalDate();
            for (LocalDate dia = desdeDia; !dia.isAfter(hastaDia); dia = dia.plusDays(1)) {
                var programacion = programadorIncidencias.generarDia(
                        configuracionIncidencias.fechaInicio(), dia,
                        configuracionIncidencias.semilla(), anchoIncidencias,
                        altoIncidencias, idsIncidencias);
                for (Bloqueo b : programacion.bloqueos()) {
                    if (b.fin().isAfter(inicio) && !b.inicio().isAfter(fin)) {
                        bloqueos.put(claveBloqueo(b), b);
                        instantes.add(b.inicio());
                        instantes.add(b.fin());
                        instantesBloqueos.add(b.inicio());
                        instantesBloqueos.add(b.fin());
                    }
                }
                for (var m : programacion.mantenimientos()) {
                    if (m.fin().isAfter(inicio) && m.inicio().isBefore(fin)) {
                        MantenimientoCache cache = new MantenimientoCache(
                                m.idVehiculo(), m.inicio(), m.fin());
                        mantenimientos.put(claveMantenimiento(cache), cache);
                        instantes.add(m.inicio());
                        instantes.add(m.fin());
                    }
                }
            }
        }

        List<Bloqueo> bloqueosOrdenados = bloqueos.values().stream()
                .sorted(Comparator.comparing(Bloqueo::inicio).thenComparing(Bloqueo::fin)).toList();
        Map<Bloqueo, Set<String>> nodosPorBloqueo = new HashMap<>();
        for (Bloqueo bloqueo : bloqueosOrdenados) {
            nodosPorBloqueo.put(bloqueo, Set.copyOf(
                    pe.edu.pucp.sisrap.planificador.dominio.modelo.BloqueosReticula
                            .cerrarTramos(bloqueo.vertices())));
        }
        cacheEventosOperativos = new CacheEventosOperativos(
                List.copyOf(averias), List.copyOf(mantenimientos.values()), bloqueosOrdenados,
                Map.copyOf(nodosPorBloqueo),
                Collections.unmodifiableNavigableSet(new TreeSet<>(instantes)),
                Collections.unmodifiableNavigableSet(new TreeSet<>(instantesBloqueos)));
        return cacheEventosOperativos;
    }

    @Override
    public synchronized void prepararEjecucion(ConfiguracionSimulacion configuracion) {
        resumenCache = null;
        vehiculosSnapshotCache = null;
        almacenesCache = null;
        dimensionesCache = null;
        invalidarCacheOperativo();
        horariosRecarga = null;
        if (configuracion == null) {
            throw new IllegalArgumentException("La configuración de simulación es obligatoria");
        }

        escenarios.asegurar();
        parametrosAverias = escenarios.consultar(configuracion.escenario()).parametrosAverias();
        try (Connection cn = fuente.getConnection()) {
            EsquemaDatosSimulacion.asegurar(cn);
            cn.setAutoCommit(false);
            try {
                // La jornada es común; el refrigerio se aplica en 5D/Colapso,
                // pero no detiene Operaciones Día a Día.
                cargarHorariosJornada(cn, configuracion);
                // El modelo se calcula antes de limpiar; si faltan insumos se aborta sin borrar.
                inicializarModeloDemanda(cn, configuracion);

                // Última ejecución: copia de seguridad idempotente por id_simulacion.
                Long anterior = null;
                try (PreparedStatement ps = cn.prepareStatement(
                        "SELECT id_simulacion FROM simulacion ORDER BY id_simulacion DESC LIMIT 1");
                     ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) anterior = rs.getLong(1);
                }
                if (anterior != null) {
                    try (PreparedStatement ps = cn.prepareStatement("""
                            UPDATE simulacion SET estado='ERROR', fecha_fin=COALESCE(fecha_fin,reloj_simulado)
                            WHERE id_simulacion=? AND estado IN ('EJECUTANDO','PAUSADA')
                            """)) {
                        ps.setLong(1, anterior);
                        ps.executeUpdate();
                    }
                    EsquemaDatosSimulacion.archivar(cn, anterior);
                }
                EsquemaDatosSimulacion.limpiarOperacion(cn);
                escenarios.aplicar(cn, configuracion.escenario());

                try (PreparedStatement ps = cn.prepareStatement("""
                        UPDATE almacen SET stock_actual=capacidad_maxima WHERE tipo='INTERMEDIO'
                        """)) {
                    ps.executeUpdate();
                }
                // Siempre reconstruye la flota DESDE LA PLANTILLA, nunca desde la
                // tabla vehiculo que pertenece a la corrida anterior.
                JdbcConfiguracionOperativa.regenerarVehiculos(cn);
                prepararModeloColapso(cn);
                prepararProgramadorIncidencias(cn, configuracion);
                cn.commit();
            } catch (RuntimeException | SQLException e) {
                cn.rollback();
                limpiarDemandaSimulada();
                if (e instanceof RuntimeException runtime) throw runtime;
                throw new IllegalStateException("No se pudo preparar la simulación", e);
            }
        } catch (SQLException e) {
            limpiarDemandaSimulada();
            throw new IllegalStateException("No se pudo preparar la simulación", e);
        }
    }

    private void cargarHorariosJornada(
            Connection cn, ConfiguracionSimulacion configuracion) throws SQLException {
        List<JornadaOperativa.HorarioTurno> turnos = new ArrayList<>();
        try (PreparedStatement ps = cn.prepareStatement("""
                SELECT hora_inicio, hora_fin, hora_alimentacion
                FROM turno
                ORDER BY hora_inicio
                """);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Time inicio = rs.getTime("hora_inicio");
                Time fin = rs.getTime("hora_fin");
                Time alimentacion = rs.getTime("hora_alimentacion");
                if (inicio == null || fin == null) {
                    throw new SQLException("Cada turno debe tener hora de inicio y fin configuradas");
                }
                turnos.add(new JornadaOperativa.HorarioTurno(
                        inicio.toLocalTime(),
                        fin.toLocalTime(),
                        alimentacion == null ? null : alimentacion.toLocalTime()));
            }
        }
        try {
            boolean aplicarRefrigerio = configuracion.escenario()
                    != pe.edu.pucp.sisrap.simulacion.dominio.EscenarioSimulacion.OPERACION_DIARIA;
            JornadaOperativa.configurar(turnos, aplicarRefrigerio);
        } catch (IllegalArgumentException ex) {
            throw new SQLException("La configuración de turnos o refrigerios no es válida: " + ex.getMessage(), ex);
        }
    }

    private void prepararProgramadorIncidencias(Connection cn,
                                             ConfiguracionSimulacion configuracion) throws SQLException {
        programadorIncidencias = null;
        configuracionIncidencias = configuracion;
        ultimoDiaIncidencias = null;
        bloqueosProgramados.clear();
        mantenimientosProgramados.clear();
        if (directorioHistoricos == null || directorioHistoricos.isBlank()) return;
        programadorIncidencias = ProgramadorIncidenciasHistoricas.cargar(
                pe.edu.pucp.sisrap.configuracionoperativa.aplicacion.CalendariosCasoService
                        .directorioEscenario(directorioHistoricos, configuracion.escenario()));
        try (PreparedStatement ps = cn.prepareStatement("SELECT ancho_km,alto_km FROM ciudad");
             ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) throw new SQLException("No se encontró la ciudad configurada");
            anchoIncidencias = rs.getInt(1);
            altoIncidencias = rs.getInt(2);
        }
        Set<String> ids = new HashSet<>();
        try (PreparedStatement ps = cn.prepareStatement("SELECT id_vehiculo FROM vehiculo");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) ids.add(rs.getString(1));
        }
        idsIncidencias = Set.copyOf(ids);
        programadorIncidencias.validarVehiculos(idsIncidencias,
                configuracion.fechaInicio(), configuracion.fechaHoraFin().toLocalDate());
        programadorIncidencias.validarMapa(anchoIncidencias, altoIncidencias,
                configuracion.fechaInicio().minusDays(programadorIncidencias.diasAntelacionBloqueos()), configuracion.fechaHoraFin().toLocalDate());
        for (LocalDate dia = configuracion.fechaInicio().minusDays(programadorIncidencias.diasAntelacionBloqueos());
             dia.isBefore(configuracion.fechaInicio()); dia = dia.plusDays(1)) {
            bloqueosProgramados.addAll(programadorIncidencias.generarDia(configuracion.fechaInicio(), dia,
                    configuracion.semilla(), anchoIncidencias, altoIncidencias, idsIncidencias)
                    .bloqueos().stream().filter(b -> b.fin().isAfter(configuracion.fechaHoraInicio())).toList());
        }
    }

    @Override
    public synchronized boolean activarIncidenciasProgramadas(LocalDateTime reloj) {
        if (programadorIncidencias == null || configuracionIncidencias == null
                || !reloj.isBefore(configuracionIncidencias.fechaHoraFin())) return false;
        LocalDate dia = reloj.toLocalDate();
        if (!dia.equals(ultimoDiaIncidencias)) {
            LocalDate siguiente = ultimoDiaIncidencias == null
                    ? configuracionIncidencias.fechaInicio() : ultimoDiaIncidencias.plusDays(1);
            while (!siguiente.isAfter(dia)) {
                var programacion = programadorIncidencias.generarDia(
                        configuracionIncidencias.fechaInicio(), siguiente,
                        configuracionIncidencias.semilla(), anchoIncidencias, altoIncidencias,
                        idsIncidencias);
                bloqueosProgramados.addAll(programacion.bloqueos());
                mantenimientosProgramados.addAll(programacion.mantenimientos());
                siguiente = siguiente.plusDays(1);
            }
            ultimoDiaIncidencias = dia;
        }
        // Las colas están ordenadas por inicio: solo se extraen incidencias que ya vencieron.
        List<Bloqueo> bloqueosDebidos = new ArrayList<>();
        while (!bloqueosProgramados.isEmpty()
                && !bloqueosProgramados.peek().inicio().isAfter(reloj)) {
            bloqueosDebidos.add(bloqueosProgramados.poll());
        }
        List<ProgramadorIncidenciasHistoricas.MantenimientoProgramado> mantenimientosDebidos =
                new ArrayList<>();
        while (!mantenimientosProgramados.isEmpty()
                && !mantenimientosProgramados.peek().inicio().isAfter(reloj)) {
            mantenimientosDebidos.add(mantenimientosProgramados.poll());
        }
        if (bloqueosDebidos.isEmpty() && mantenimientosDebidos.isEmpty()) return false;
        try (Connection cn = fuente.getConnection()) {
            cn.setAutoCommit(false);
            try {
                boolean cambios = false;
                for (Bloqueo bloqueo : bloqueosDebidos) {
                    if (bloqueo.fin().isAfter(reloj)) {
                        registrarBloqueoHistorico(cn, bloqueo);
                        cambios = true;
                    }
                }
                // Los mantenimientos previstos ocupan el día especificado por el profesor,
                // independientemente de la disponibilidad del vehículo. Las rutas nuevas
                // se validan contra el calendario antes del despacho.
                for (var mantenimiento : mantenimientosDebidos) {
                    if (mantenimiento.fin().isAfter(reloj)) {
                        try (PreparedStatement ps = cn.prepareStatement("""
                                INSERT INTO mantenimiento_vehiculo
                                  (id_vehiculo,tipo,fecha_inicio,fecha_fin,activo)
                                VALUES (?,'PREVENTIVO',?,?,TRUE)
                                """)) {
                            ps.setString(1, mantenimiento.idVehiculo());
                            ps.setTimestamp(2, Timestamp.valueOf(mantenimiento.inicio()));
                            ps.setTimestamp(3, Timestamp.valueOf(mantenimiento.fin()));
                            ps.executeUpdate();
                        }
                        cambios = true;
                    }
                }
                cn.commit();
                // Los elementos vencidos quedan consumidos; un mantenimiento futuro ya expirado
                // no se inserta, igual que en la lógica anterior.
                if (cambios) invalidarCacheOperativo();
                return cambios;
            } catch (RuntimeException | SQLException ex) {
                cn.rollback();
                bloqueosProgramados.addAll(bloqueosDebidos);
                mantenimientosProgramados.addAll(mantenimientosDebidos);
                if (ex instanceof RuntimeException r) throw r;
                throw new IllegalStateException("No se pudieron activar incidencias históricas", ex);
            }
        } catch (SQLException ex) {
            bloqueosProgramados.addAll(bloqueosDebidos);
            mantenimientosProgramados.addAll(mantenimientosDebidos);
            throw new IllegalStateException("No se pudieron activar incidencias históricas", ex);
        }
    }

    @Override
    public synchronized boolean tieneMantenimientoProgramado(String idVehiculo,
                                                               LocalDateTime desde,
                                                               LocalDateTime hasta) {
        if (idVehiculo == null || desde == null || hasta == null || hasta.isBefore(desde)) return false;
        return cacheEventos().mantenimientos().stream().anyMatch(m ->
                m.idVehiculo().equals(idVehiculo)
                        && m.inicio().isBefore(hasta)
                        && m.fin().isAfter(desde));
    }

    private boolean vehiculoDisponible(Connection cn, String idVehiculo, LocalDateTime reloj) throws SQLException {
        try (PreparedStatement ps = cn.prepareStatement("""
                SELECT v.estado FROM vehiculo v WHERE v.id_vehiculo=?
                AND NOT EXISTS (SELECT 1 FROM mantenimiento_vehiculo m
                   WHERE m.id_vehiculo=v.id_vehiculo AND m.activo=TRUE
                   AND m.fecha_inicio <= ? AND m.fecha_fin > ?)
                """)) {
            ps.setString(1, idVehiculo);
            ps.setTimestamp(2, Timestamp.valueOf(reloj));
            ps.setTimestamp(3, Timestamp.valueOf(reloj));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && "DISPONIBLE".equals(rs.getString(1));
            }
        }
    }

    private void registrarBloqueoHistorico(Connection cn, Bloqueo bloqueo) throws SQLException {
        long id;
        try (PreparedStatement ps = cn.prepareStatement("""
                INSERT INTO incidencia(tipo,fecha_ocurrencia,activa)
                VALUES('BLOQUEO',?,TRUE)
                """, Statement.RETURN_GENERATED_KEYS)) {
            ps.setTimestamp(1, Timestamp.valueOf(bloqueo.inicio()));
            ps.executeUpdate();
            try (ResultSet rs = ps.getGeneratedKeys()) {
                if (!rs.next()) throw new SQLException("No se generó ID de bloqueo");
                id = rs.getLong(1);
            }
        }
        try (PreparedStatement ps = cn.prepareStatement("""
                INSERT INTO bloqueo(id_incidencia,fecha_inicio,fecha_fin)
                VALUES(?,?,?)
                """)) {
            ps.setLong(1, id);
            ps.setTimestamp(2, Timestamp.valueOf(bloqueo.inicio()));
            ps.setTimestamp(3, Timestamp.valueOf(bloqueo.fin()));
            ps.executeUpdate();
        }
        try (PreparedStatement ps = cn.prepareStatement("""
                INSERT INTO bloqueo_nodo(id_incidencia,orden,x,y)
                VALUES(?,?,?,?)
                """)) {
            for (int i = 0; i < bloqueo.vertices().size(); i++) {
                var n = bloqueo.vertices().get(i);
                ps.setLong(1,id);
                ps.setInt(2,i);
                ps.setInt(3,n.getX());
                ps.setInt(4,n.getY());
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    @Override
    public long crearEjecucion(
            ConfiguracionSimulacion configuracion,
            String algoritmo,
            String perfil) {

        String sql = """
                INSERT INTO simulacion(
                    escenario,
                    algoritmo,
                    semilla_aleatoria,
                    fecha_inicio,
                    fecha_fin_programada,
                    estado,
                    reloj_simulado,
                    perfil
                )
                VALUES (
                    ?, ?, ?, ?, ?,
                    'EJECUTANDO', ?, ?
                )
                """;

        try (Connection cn = fuente.getConnection();
             PreparedStatement ps = cn.prepareStatement(
                     sql,
                     Statement.RETURN_GENERATED_KEYS
             )) {

            ps.setString(
                    1,
                    configuracion
                            .escenario()
                            .valorBaseDatos()
            );

            ps.setString(2, algoritmo);
            ps.setLong(3, configuracion.semilla());

            ps.setTimestamp(
                    4,
                    Timestamp.valueOf(
                            configuracion.fechaHoraInicio()
                    )
            );

            ps.setTimestamp(
                    5,
                    Timestamp.valueOf(
                            configuracion.fechaHoraFin()
                    )
            );

            ps.setTimestamp(
                    6,
                    Timestamp.valueOf(
                            configuracion.fechaHoraInicio()
                    )
            );

            cn.setAutoCommit(false);
            try {
                ps.setString(7, perfil);
                ps.executeUpdate();
                long id;
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (!rs.next()) throw new SQLException("No se generó id de simulación");
                    id = rs.getLong(1);
                }
                EsquemaDatosSimulacion.registrarRecursos(cn, id);
                cn.commit();
                return id;
            } catch (SQLException | RuntimeException e) {
                cn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo registrar la simulación", e);
        }
    }

    @Override
    public void actualizarEjecucion(
            long idSimulacion,
            EstadoSimulacion estado,
            LocalDateTime reloj) {

        try (Connection cn = fuente.getConnection();
             PreparedStatement ps = cn.prepareStatement("""
                     UPDATE simulacion
                     SET estado = ?,
                         reloj_simulado = ?
                     WHERE id_simulacion = ?
                     """)) {

            ps.setString(1, estado.name());
            ps.setTimestamp(2, reloj == null ? null : Timestamp.valueOf(reloj));
            ps.setLong(3, idSimulacion);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo actualizar la simulación", e);
        }
    }

    @Override
    public void finalizarEjecucion(
            long idSimulacion,
            EstadoSimulacion estado,
            LocalDateTime reloj,
            long tiempoRealMs) {

        try (Connection cn = fuente.getConnection()) {
            cn.setAutoCommit(false);
            try (PreparedStatement ps = cn.prepareStatement("""
                    UPDATE simulacion
                    SET estado=?, reloj_simulado=?, fecha_fin=?, tiempo_ejecucion_ms=?
                    WHERE id_simulacion=?
                    """)) {
                ps.setString(1, estado.name());
                ps.setTimestamp(2, reloj == null ? null : Timestamp.valueOf(reloj));
                ps.setTimestamp(3, reloj == null ? null : Timestamp.valueOf(reloj));
                ps.setLong(4, tiempoRealMs);
                ps.setLong(5, idSimulacion);
                ps.executeUpdate();
                EsquemaDatosSimulacion.archivar(cn, idSimulacion);
                archivarFracciones(cn, idSimulacion);
                cn.commit();
            } catch (RuntimeException | SQLException e) {
                cn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo finalizar/archivar la simulación", e);
        }
    }

    @Override
    public synchronized List<PedidoOperativo> registrarPedidosManualLote(
            List<RepositorioSimulacion.PedidoManualLote> solicitudes,
            LocalDateTime fecha) {
        resumenCache = null;
        if (configuracionDemanda == null) {
            throw new IllegalStateException("No existe una simulación preparada");
        }
        if (solicitudes == null || solicitudes.isEmpty()) {
            throw new IllegalArgumentException("El archivo no contiene pedidos para registrar");
        }
        if (solicitudes.size() > 500) {
            throw new IllegalArgumentException("El archivo no puede contener más de 500 pedidos por carga");
        }
        if (fecha == null) {
            throw new IllegalArgumentException("No se pudo obtener el reloj simulado para registrar el lote");
        }

        List<PedidoSimulado> insertados = new ArrayList<>(solicitudes.size());
        try (Connection cn = fuente.getConnection()) {
            cn.setAutoCommit(false);
            try {
                int[] dimensiones = leerDimensiones(cn);
                try (PreparedStatement ps = cn.prepareStatement("""
                        INSERT INTO pedido(id_cliente,cantidad_qq,prioridad,horas_limite,
                                           fecha_llegada,ubicacion_x,ubicacion_y,estado)
                        VALUES(?,?,?,?,?,?,?,'PENDIENTE')
                        """, Statement.RETURN_GENERATED_KEYS)) {
                    for (int indice = 0; indice < solicitudes.size(); indice++) {
                        RepositorioSimulacion.PedidoManualLote solicitud = solicitudes.get(indice);
                        if (solicitud == null) {
                            throw new IllegalArgumentException("La fila " + (indice + 1) + " está vacía");
                        }
                        String cliente = solicitud.cliente() == null ? "" : solicitud.cliente().trim();
                        int cantidad = solicitud.cantidad();
                        TipoPrioridad prioridad = solicitud.prioridad();
                        int x = solicitud.x();
                        int y = solicitud.y();
                        if (cliente.isBlank() || cliente.length() > 20) {
                            throw new IllegalArgumentException("Fila " + (indice + 1)
                                    + ": el identificador del cliente debe tener entre 1 y 20 caracteres");
                        }
                        if (cantidad <= 0 || cantidad > 100_000) {
                            throw new IllegalArgumentException("Fila " + (indice + 1)
                                    + ": la cantidad debe estar entre 1 y 100000");
                        }
                        if (prioridad == null) {
                            throw new IllegalArgumentException("Fila " + (indice + 1) + ": el plazo no es válido");
                        }
                        if (x < 0 || y < 0 || x > dimensiones[0] || y > dimensiones[1]) {
                            throw new IllegalArgumentException("Fila " + (indice + 1)
                                    + ": la ubicación del cliente está fuera de la ciudad");
                        }
                        int plazo = switch (prioridad) {
                            case REGULAR_36H -> 36;
                            case PRIORIZADO_18H -> 18;
                            case PRIORIZADO_12H -> 12;
                            case PRIORIZADO_8H -> 8;
                            case PRIORIZADO_4H -> 4;
                        };
                        ps.setString(1, cliente);
                        ps.setInt(2, cantidad);
                        ps.setString(3, prioridad.name());
                        ps.setInt(4, plazo);
                        ps.setTimestamp(5, Timestamp.valueOf(fecha));
                        ps.setInt(6, x);
                        ps.setInt(7, y);
                        ps.executeUpdate();
                        try (ResultSet rs = ps.getGeneratedKeys()) {
                            if (!rs.next()) {
                                throw new SQLException("No se generó el identificador del pedido de la fila "
                                        + (indice + 1));
                            }
                            long id = rs.getLong(1);
                            insertados.add(new PedidoSimulado(id, cliente, cantidad,
                                    prioridad, plazo, fecha, x, y));
                        }
                    }
                }
                cn.commit();
            } catch (RuntimeException | SQLException e) {
                try {
                    cn.rollback();
                } catch (SQLException rollbackError) {
                    e.addSuppressed(rollbackError);
                }
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo registrar el archivo de pedidos", e);
        }

        // Solo se publica el lote en los índices en memoria después de confirmar
        // toda la transacción en MySQL; un rechazo no deja filas parciales.
        List<PedidoOperativo> resultado = new ArrayList<>(insertados.size());
        for (PedidoSimulado pedido : insertados) {
            pedidosSimulados.put(pedido.id, pedido);
            indexarPedido(pedido);
            resultado.add(new PedidoOperativo(pedido.id, pedido.cliente, pedido.cantidad,
                    pedido.prioridad, pedido.horasLimite, pedido.fechaLlegada, null,
                    EstadoPedido.PENDIENTE, pedido.x, pedido.y));
        }
        return List.copyOf(resultado);
    }

    @Override
    public synchronized PedidoOperativo registrarPedidoManual(
            String cliente, int cantidad, TipoPrioridad prioridad, int x, int y,
            LocalDateTime fecha) {
        resumenCache = null;
        if (configuracionDemanda == null) {
            throw new IllegalStateException("No existe una simulación preparada");
        }
        if (cliente == null || cliente.isBlank() || cliente.length() > 20) {
            throw new IllegalArgumentException("El identificador del cliente debe tener entre 1 y 20 caracteres");
        }
        if (cantidad <= 0 || cantidad > 100_000) {
            throw new IllegalArgumentException("La cantidad de paquetes debe estar entre 1 y 100000");
        }
        if (prioridad == null || fecha == null) {
            throw new IllegalArgumentException("La prioridad y la fecha de registro son obligatorias");
        }
        int plazo = switch (prioridad) {
            case REGULAR_36H -> 36;
            case PRIORIZADO_18H -> 18;
            case PRIORIZADO_12H -> 12;
            case PRIORIZADO_8H -> 8;
            case PRIORIZADO_4H -> 4;
        };
        try (Connection cn = fuente.getConnection()) {
            int[] dimensiones = leerDimensiones(cn);
            if (x < 0 || y < 0 || x > dimensiones[0] || y > dimensiones[1]) {
                throw new IllegalArgumentException("La ubicación del cliente está fuera de la ciudad");
            }
            try (PreparedStatement ps = cn.prepareStatement("""
                    INSERT INTO pedido(id_cliente,cantidad_qq,prioridad,horas_limite,
                                       fecha_llegada,ubicacion_x,ubicacion_y,estado)
                    VALUES(?,?,?,?,?,?,?,'PENDIENTE')
                    """, Statement.RETURN_GENERATED_KEYS)) {
                ps.setString(1, cliente.trim());
                ps.setInt(2, cantidad);
                ps.setString(3, prioridad.name());
                ps.setInt(4, plazo);
                ps.setTimestamp(5, Timestamp.valueOf(fecha));
                ps.setInt(6, x);
                ps.setInt(7, y);
                ps.executeUpdate();
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    if (!rs.next()) throw new SQLException("No se generó el identificador del pedido");
                    long id = rs.getLong(1);
                    PedidoSimulado pedido = new PedidoSimulado(id, cliente.trim(), cantidad,
                            prioridad, plazo, fecha, x, y);
                    pedidosSimulados.put(id, pedido);
                    indexarPedido(pedido);
                    return new PedidoOperativo(id, cliente.trim(), cantidad, prioridad, plazo,
                            fecha, null, EstadoPedido.PENDIENTE, x, y);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo registrar el pedido", e);
        }
    }

    @Override
    public synchronized List<Pedido> cargarPrevisionDiaria(
            LocalDate fecha, LocalDateTime disponibleDesde) {
        resumenCache = null;
        if (configuracionDemanda == null || fecha == null || disponibleDesde == null) {
            throw new IllegalStateException("La simulación no está preparada");
        }
        asegurarDemandaGeneradaHasta(fecha);
        try (Connection cn = fuente.getConnection()) {
            int[] dimensiones = leerDimensiones(cn);
            int ancho = dimensiones[0];
            int alto = dimensiones[1];
            List<Pedido> previstos = new ArrayList<>();
            for (PedidoSimulado p : pedidosSimulados.values()) {
                if (!p.fechaLlegada.toLocalDate().equals(fecha)
                        || !p.fechaLlegada.isAfter(disponibleDesde)) {
                    continue;
                }
                previstos.add(p.aPedido(ancho, alto).disponibleDesde(disponibleDesde));
            }
            previstos.sort(Comparator.comparing(Pedido::getFechaLlegada)
                    .thenComparing(Pedido::getIdPedido));
            return List.copyOf(previstos);
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo consultar la demanda prevista", e);
        }
    }

    private void indexarPedido(PedidoSimulado pedido) {
        pedidosPorLlegada.computeIfAbsent(pedido.fechaLlegada, k -> new java.util.LinkedHashSet<>())
                .add(pedido.id);
        pedidosPorVencimiento.computeIfAbsent(pedido.fechaLimite(), k -> new java.util.LinkedHashSet<>())
                .add(pedido.id);
        if (ultimoVencimientoMarcado != null && !pedido.fechaLimite().isAfter(ultimoVencimientoMarcado)) {
            ultimoVencimientoMarcado = pedido.fechaLimite().minusNanos(1);
        }
        if (ultimoVencimientoRevisado != null && !pedido.fechaLimite().isAfter(ultimoVencimientoRevisado)) {
            ultimoVencimientoRevisado = pedido.fechaLimite().minusNanos(1);
        }
        actualizarIndicePlanificable(pedido);
    }

    private void actualizarIndicePlanificable(PedidoSimulado pedido) {
        if (pedido == null || pedido.id <= 0) {
            if (pedido != null) idsPedidosPlanificables.remove(pedido.id);
            return;
        }
        boolean elegible;
        if (pedido.fracciones.isEmpty()) {
            elegible = pendienteParaPlanificar(pedido.estado);
        } else {
            elegible = pedido.fracciones.stream().anyMatch(f -> pendienteParaPlanificar(f.estado));
        }
        if (elegible) idsPedidosPlanificables.add(pedido.id);
        else idsPedidosPlanificables.remove(pedido.id);
    }

    private void cambiarIdIndexado(long anterior, PedidoSimulado pedido) {
        idsPedidosPlanificables.remove(anterior);
        Set<Long> idsLlegada = pedidosPorLlegada.get(pedido.fechaLlegada);
        if (idsLlegada != null) {
            idsLlegada.remove(anterior);
            if (idsLlegada.isEmpty()) pedidosPorLlegada.remove(pedido.fechaLlegada);
        }
        pedidosPorLlegada.computeIfAbsent(pedido.fechaLlegada, k -> new java.util.LinkedHashSet<>())
                .add(pedido.id);

        Set<Long> idsVencimiento = pedidosPorVencimiento.get(pedido.fechaLimite());
        if (idsVencimiento != null) {
            idsVencimiento.remove(anterior);
            if (idsVencimiento.isEmpty()) pedidosPorVencimiento.remove(pedido.fechaLimite());
        }
        pedidosPorVencimiento.computeIfAbsent(pedido.fechaLimite(), k -> new java.util.LinkedHashSet<>())
                .add(pedido.id);
        if (ultimoVencimientoMarcado != null && !pedido.fechaLimite().isAfter(ultimoVencimientoMarcado)) {
            ultimoVencimientoMarcado = pedido.fechaLimite().minusNanos(1);
        }
        if (ultimoVencimientoRevisado != null && !pedido.fechaLimite().isAfter(ultimoVencimientoRevisado)) {
            ultimoVencimientoRevisado = pedido.fechaLimite().minusNanos(1);
        }
        actualizarIndicePlanificable(pedido);
        resumenCache = null;
    }

    /** Registra únicamente pedidos cuyo instante de llegada ya ocurrió. */
    @Override
    public synchronized void publicarPedidosHasta(LocalDateTime reloj) {
        asegurarDemandaGeneradaHasta(reloj.toLocalDate());
        List<PedidoSimulado> nuevos = new ArrayList<>();
        for (Set<Long> ids : pedidosPorLlegada.headMap(reloj, true).values()) {
            for (Long id : ids) {
                if (id < 0) {
                    PedidoSimulado pedido = pedidosSimulados.get(id);
                    if (pedido != null) nuevos.add(pedido);
                }
            }
        }
        nuevos.sort(Comparator.comparing((PedidoSimulado p) -> p.fechaLlegada)
                .thenComparingLong(p -> p.id));
        if (nuevos.isEmpty()) {
            pedidosPorLlegada.headMap(reloj, true).clear();
            return;
        }
        try (Connection cn = fuente.getConnection()) {
            cn.setAutoCommit(false);
            try (PreparedStatement ps = cn.prepareStatement("""
                    INSERT INTO pedido(id_cliente,cantidad_qq,prioridad,horas_limite,
                                       fecha_llegada,ubicacion_x,ubicacion_y,estado)
                    VALUES (?,?,?,?,?,?,?,'PENDIENTE')
                    """, Statement.RETURN_GENERATED_KEYS)) {
                for (PedidoSimulado pedido : nuevos) {
                    ps.setString(1, pedido.cliente);
                    ps.setInt(2, pedido.cantidad);
                    ps.setString(3, pedido.prioridad.name());
                    ps.setInt(4, pedido.horasLimite);
                    ps.setTimestamp(5, Timestamp.valueOf(pedido.fechaLlegada));
                    ps.setInt(6, pedido.x);
                    ps.setInt(7, pedido.y);
                    ps.addBatch();
                }
                ps.executeBatch();
                List<Long> claves = new ArrayList<>(nuevos.size());
                try (ResultSet rs = ps.getGeneratedKeys()) {
                    while (rs.next()) claves.add(rs.getLong(1));
                }
                if (claves.size() != nuevos.size()) {
                    throw new SQLException("No se generaron todos los identificadores de pedidos");
                }
                cn.commit();
                for (int i = 0; i < nuevos.size(); i++) {
                    PedidoSimulado pedido = nuevos.get(i);
                    long idAnterior = pedido.id;
                    pedidosSimulados.remove(idAnterior);
                    pedido.id = claves.get(i);
                    pedidosSimulados.put(pedido.id, pedido);
                    cambiarIdIndexado(idAnterior, pedido);
                }
                pedidosPorLlegada.headMap(reloj, true).clear();
            } catch (SQLException | RuntimeException e) {
                cn.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudieron registrar los pedidos sintéticos", e);
        }
    }

    @Override
    public synchronized List<PedidoCorrida> listarPedidosCorrida() {
        List<PedidoCorrida> pedidos = new ArrayList<>();
        for (PedidoSimulado p : pedidosSimulados.values()) {
            if (p.id < 0) continue;
            pedidos.add(new PedidoCorrida(p.id, p.cliente, p.cantidad, p.horasLimite,
                    p.fechaLlegada, p.fechaLimite(), p.x, p.y, p.estado, p.fechaEntregaReal));
        }
        return pedidos;
    }

    @Override
    public void guardarPlan(long idSimulacion, LocalDateTime reloj, Solucion solucion,
                            List<Ruta> rutasAceptadas, double beta1, double beta2, double beta3) {
        if (rutasAceptadas == null || rutasAceptadas.isEmpty()) return;
        try (Connection cn = fuente.getConnection()) {
            cn.setAutoCommit(false);
            try {
                long idSolucion;
                try (PreparedStatement ps = cn.prepareStatement("""
                        INSERT INTO solucion(
                          id_simulacion,valor_funcion_objetivo,costo_transporte,valor_r,
                          valor_u,valor_v,lambda1,lambda2,lambda3,es_factible,fecha_generacion)
                        VALUES(?,?,?,?,?,?,?,?,?,?,?)
                        """, Statement.RETURN_GENERATED_KEYS)) {
                    ps.setLong(1,idSimulacion);
                    ps.setDouble(2,solucion.getValorFuncionObjetivo());
                    ps.setDouble(3,solucion.getCostoTransporte());
                    ps.setDouble(4,solucion.getValorR());
                    ps.setDouble(5,solucion.getValorN());
                    ps.setDouble(6,solucion.getValorV());
                    ps.setDouble(7,beta1);
                    ps.setDouble(8,beta2);
                    ps.setDouble(9,beta3);
                    ps.setBoolean(10,solucion.isEsFactible());
                    ps.setTimestamp(11,Timestamp.valueOf(reloj));
                    ps.executeUpdate();
                    try(ResultSet rs=ps.getGeneratedKeys()) {
                        if(!rs.next()) throw new SQLException("No se creó id_solucion");
                        idSolucion=rs.getLong(1);
                    }
                }
                try (PreparedStatement psRuta = cn.prepareStatement("""
                        INSERT INTO ruta(id_solucion,id_vehiculo,id_almacen_origen,
                                         distancia_total_km,costo_total,hora_inicio)
                        VALUES(?,?,?,?,?,?)
                        """, Statement.RETURN_GENERATED_KEYS);
                     PreparedStatement psPedido = cn.prepareStatement("""
                        INSERT INTO ruta_pedido(id_ruta,id_pedido,orden_visita,hora_entrega_estimada)
                        VALUES(?,?,?,?)
                        """)) {
                    for (Ruta ruta : rutasAceptadas) {
                        psRuta.setLong(1,idSolucion);
                        psRuta.setString(2,ruta.getVehiculo().getIdVehiculo());
                        psRuta.setString(3,ruta.getAlmacenOrigen().getIdAlmacen());
                        psRuta.setDouble(4,ruta.getDistanciaTotalKm());
                        psRuta.setDouble(5,ruta.getCostoTotal());
                        psRuta.setTimestamp(6,Timestamp.valueOf(reloj));
                        psRuta.executeUpdate();
                        long idRuta;
                        try (ResultSet rs = psRuta.getGeneratedKeys()) {
                            if (!rs.next()) throw new SQLException("No se creó id_ruta");
                            idRuta = rs.getLong(1);
                        }
                        for (int i=0; i<ruta.getSecuenciaPedidos().size(); i++) {
                            psPedido.setLong(1,idRuta);
                            long idPedido = ruta.getSecuenciaPedidos().get(i).getIdPedido();
                            FraccionPedido fraccion = fracciones.get(idPedido);
                            psPedido.setLong(2, fraccion == null ? idPedido : fraccion.idPedido);
                            if (fraccion != null) fraccion.idVehiculo = ruta.getVehiculo().getIdVehiculo();
                            psPedido.setInt(3,i+1);
                            psPedido.setTimestamp(4,Timestamp.valueOf(reloj.plusNanos(
                                    Math.round(ruta.horaEntregaDe(i)*3_600_000_000_000.0))));
                            psPedido.addBatch();
                        }
                    }
                    psPedido.executeBatch();
                }
                cn.commit();
            } catch(SQLException | RuntimeException e) {
                cn.rollback();
                throw e;
            }
        } catch(SQLException e) {
            throw new IllegalStateException("No se pudo almacenar el plan generado",e);
        }
    }

    @Override
    public void registrarDiagnosticos(long idSimulacion,
                                     List<DiagnosticoPlanificacion> diagnosticos) {
        if (diagnosticos == null || diagnosticos.isEmpty()) return;

        // Los diagnósticos son información auxiliar de observabilidad. Se
        // descartan filas incompletas y su fallo de escritura no debe detener
        // la operación, ni siquiera durante el cierre y apertura de jornada.
        List<DiagnosticoPlanificacion> validos = diagnosticos.stream()
                .filter(java.util.Objects::nonNull)
                .filter(d -> d.instante() != null && d.idPedido() > 0
                        && d.motivo() != null && !d.motivo().isBlank())
                .toList();
        int omitidos = diagnosticos.size() - validos.size();
        if (omitidos > 0) {
            LOG.warn("DIAGNOSTICOS_INVALIDOS_OMITIDOS corrida={} cantidad={}",
                    idSimulacion, omitidos);
        }
        if (validos.isEmpty()) return;

        try (Connection cn = fuente.getConnection();
             PreparedStatement ps = cn.prepareStatement("""
                     INSERT IGNORE INTO simulacion_diagnostico
                       (id_simulacion,instante,id_pedido,motivo) VALUES (?,?,?,?)
                     """)) {
            for (DiagnosticoPlanificacion diagnostico : validos) {
                ps.setLong(1, idSimulacion);
                ps.setTimestamp(2, Timestamp.valueOf(diagnostico.instante()));
                ps.setLong(3, diagnostico.idPedido());
                ps.setString(4, diagnostico.motivo());
                ps.addBatch();
            }
            ps.executeBatch();
        } catch (SQLException | RuntimeException e) {
            LOG.warn("DIAGNOSTICOS_NO_PERSISTIDOS corrida={} cantidad={}; "
                            + "la operación continúa",
                    idSimulacion, validos.size(), e);
        }
    }

    @Override
    public void guardarRecorridos(long idSimulacion, List<RecorridoVehiculo.Registro> registros) {
        if (registros == null || registros.isEmpty()) return;
        try (Connection cn = fuente.getConnection()) {
            cn.setAutoCommit(false);
            try (PreparedStatement ps = cn.prepareStatement("""
                    INSERT INTO simulacion_recorrido
                      (id_simulacion,id_vehiculo,instante,ubicacion_x,ubicacion_y,
                       estado,fase,evento,carga_paquetes,id_pedido_objetivo,distancia_tramo_km)
                    VALUES (?,?,?,?,?,?,?,?,?,?,?)
                    """)) {
                int enLote = 0;
                for (RecorridoVehiculo.Registro registro : registros) {
                    RecorridoVehiculo.Punto punto = registro.punto();
                    ps.setLong(1, idSimulacion);
                    ps.setString(2, registro.idVehiculo());
                    ps.setTimestamp(3, Timestamp.valueOf(punto.instante()));
                    ps.setInt(4, punto.x());
                    ps.setInt(5, punto.y());
                    ps.setString(6, punto.estado());
                    ps.setString(7, punto.fase());
                    ps.setString(8, punto.evento());
                    ps.setInt(9, punto.cargaPaquetes());
                    if (punto.pedidoObjetivo() == null) ps.setNull(10, java.sql.Types.BIGINT);
                    else ps.setLong(10, punto.pedidoObjetivo());
                    ps.setDouble(11, punto.distanciaTramoKm());
                    ps.addBatch();
                    if (++enLote == 200) {
                        ps.executeBatch();
                        enLote = 0;
                    }
                }
                if (enLote != 0) ps.executeBatch();
                cn.commit();
            } catch (SQLException | RuntimeException e) {
                try {
                    cn.rollback();
                } catch (SQLException rollback) {
                    e.addSuppressed(rollback);
                }
                throw e;
            }
        } catch (SQLException e) {
            // Conservar el SQLState y el código permite localizar la causa en los logs.
            throw new IllegalStateException(
                    "No se pudo archivar el recorrido de los vehículos"
                    + " (SQLState=" + e.getSQLState() + ", código=" + e.getErrorCode()
                    + "): " + e.getMessage(), e);
        }
    }

    @Override
    public List<RecorridoVehiculo.Resumen> resumirRecorridos(long idSimulacion) {
        try (Connection cn = fuente.getConnection()) {
            EsquemaDatosSimulacion.asegurar(cn);
            try (PreparedStatement comprobar = cn.prepareStatement(
                    "SELECT 1 FROM simulacion WHERE id_simulacion=?")) {
                comprobar.setLong(1, idSimulacion);
                try (ResultSet rs = comprobar.executeQuery()) {
                    if (!rs.next()) throw new java.util.NoSuchElementException("Simulación no encontrada: " + idSimulacion);
                }
            }
            List<RecorridoVehiculo.Resumen> resumen = new ArrayList<>();
            try (PreparedStatement ps = cn.prepareStatement("""
                    SELECT v.id_vehiculo, v.tipo, COUNT(r.secuencia),
                           COALESCE(SUM(r.distancia_tramo_km),0),
                           MIN(r.instante), MAX(r.instante)
                    FROM simulacion_vehiculo v
                    LEFT JOIN simulacion_recorrido r
                      ON r.id_simulacion=v.id_simulacion AND r.id_vehiculo=v.id_vehiculo
                    WHERE v.id_simulacion=?
                    GROUP BY v.id_vehiculo,v.tipo ORDER BY v.id_vehiculo
                    """)) {
                ps.setLong(1, idSimulacion);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Timestamp inicio = rs.getTimestamp(5), fin = rs.getTimestamp(6);
                        resumen.add(new RecorridoVehiculo.Resumen(rs.getString(1), rs.getString(2),
                                rs.getInt(3), rs.getDouble(4),
                                inicio == null ? null : inicio.toLocalDateTime(),
                                fin == null ? null : fin.toLocalDateTime()));
                    }
                }
            }
            return resumen;
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo consultar el resumen de recorridos", e);
        }
    }

    @Override
    public RecorridoVehiculo.Detalle consultarRecorrido(long idSimulacion, String idVehiculo) {
        if (idVehiculo == null || !idVehiculo.matches("[A-Za-z0-9_-]{1,20}")) {
            throw new IllegalArgumentException("Código de vehículo inválido");
        }
        try (Connection cn = fuente.getConnection()) {
            EsquemaDatosSimulacion.asegurar(cn);
            String tipo;
            try (PreparedStatement ps = cn.prepareStatement("""
                    SELECT tipo FROM simulacion_vehiculo WHERE id_simulacion=? AND id_vehiculo=?
                    """)) {
                ps.setLong(1, idSimulacion);
                ps.setString(2, idVehiculo);
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) throw new java.util.NoSuchElementException(
                            "Vehículo no encontrado en la corrida: " + idVehiculo);
                    tipo = rs.getString(1);
                }
            }
            List<RecorridoVehiculo.Punto> puntos = new ArrayList<>();
            double distancia = 0;
            try (PreparedStatement ps = cn.prepareStatement("""
                    SELECT instante,ubicacion_x,ubicacion_y,estado,fase,evento,
                           carga_paquetes,id_pedido_objetivo,distancia_tramo_km
                    FROM simulacion_recorrido
                    WHERE id_simulacion=? AND id_vehiculo=? ORDER BY secuencia
                    """)) {
                ps.setLong(1, idSimulacion);
                ps.setString(2, idVehiculo);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        long objetivo = rs.getLong(8);
                        Long pedido = rs.wasNull() ? null : objetivo;
                        double tramo = rs.getDouble(9);
                        distancia += tramo;
                        puntos.add(new RecorridoVehiculo.Punto(rs.getTimestamp(1).toLocalDateTime(),
                                rs.getInt(2), rs.getInt(3), rs.getString(4), rs.getString(5),
                                rs.getString(6), rs.getInt(7), pedido, tramo));
                    }
                }
            }
            return new RecorridoVehiculo.Detalle(idSimulacion, idVehiculo, tipo, distancia, puntos);
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo consultar el trayecto del vehículo", e);
        }
    }

    @Override
    public ResultadoCorrida consultarResultado(long idSimulacion) {
        try (Connection cn=fuente.getConnection()) {
            EsquemaDatosSimulacion.asegurar(cn);
            String escenario, estado;
            LocalDateTime inicio, fin;
            long tiempo;
            try (PreparedStatement ps=cn.prepareStatement("""
                    SELECT escenario,estado,fecha_inicio,fecha_fin,tiempo_ejecucion_ms
                    FROM simulacion WHERE id_simulacion=?
                    """)) {
                ps.setLong(1,idSimulacion);
                try(ResultSet rs=ps.executeQuery()) {
                    if(!rs.next()) throw new java.util.NoSuchElementException(
                            "Simulación no encontrada: " + idSimulacion);
                    escenario=rs.getString(1);
                    estado=rs.getString(2);
                    inicio=rs.getTimestamp(3).toLocalDateTime();
                    fin=rs.getTimestamp(4)==null?null:rs.getTimestamp(4).toLocalDateTime();
                    tiempo=rs.getLong(5);
                }
            }
            List<ResultadoCorrida.PedidoRegistrado> pedidos=new ArrayList<>();
            int entregados=0,retrasados=0;
            try(PreparedStatement ps=cn.prepareStatement("""
                    SELECT id_pedido,id_cliente,cantidad_qq,prioridad,fecha_llegada,
                           fecha_entrega_real,estado,ubicacion_x,ubicacion_y,horas_limite,fecha_arribo
                    FROM simulacion_pedido WHERE id_simulacion=? ORDER BY id_pedido
                    """)) {
                ps.setLong(1,idSimulacion);
                try(ResultSet rs=ps.executeQuery()) {
                    while(rs.next()) {
                        LocalDateTime llegada=rs.getTimestamp(5).toLocalDateTime();
                        Timestamp entregaSql=rs.getTimestamp(6);
                        LocalDateTime entrega=entregaSql==null?null:entregaSql.toLocalDateTime();
                        String e=rs.getString(7);
                        Timestamp arriboSql=rs.getTimestamp(11);
                        LocalDateTime arribo=arriboSql==null?null:arriboSql.toLocalDateTime();
                        if("ENTREGADO".equals(e)) entregados++;
                        LocalDateTime limite = llegada.plusHours(rs.getInt(10));
                        boolean arriboFueraDePlazo = arribo != null && arribo.isAfter(limite);
                        boolean vencidoSinArribo = (arribo == null || arriboFueraDePlazo)
                                && fin != null && limite.isBefore(fin);
                        if (arriboFueraDePlazo || vencidoSinArribo) {
                            retrasados++;
                        }
                        pedidos.add(new ResultadoCorrida.PedidoRegistrado(
                                rs.getLong(1),rs.getString(2),rs.getInt(3),rs.getString(4),
                                llegada,arribo,entrega,e,rs.getInt(8),rs.getInt(9), limite,
                                Math.max(0.0, java.time.Duration.between(limite,
                                    arribo != null ? arribo : (fin != null ? fin : llegada)).toMillis()/60000.0)));
                    }
                }
            }
            Map<Long,List<ResultadoCorrida.Vertice>> nodos=new HashMap<>();
            try(PreparedStatement ps=cn.prepareStatement("""
                    SELECT id_incidencia,orden,x,y FROM simulacion_bloqueo_nodo
                    WHERE id_simulacion=? ORDER BY id_incidencia,orden
                    """)) {
                ps.setLong(1,idSimulacion);
                try(ResultSet rs=ps.executeQuery()) {
                    while(rs.next()) nodos.computeIfAbsent(rs.getLong(1),k->new ArrayList<>())
                            .add(new ResultadoCorrida.Vertice(rs.getInt(2),rs.getInt(3),rs.getInt(4)));
                }
            }
            List<ResultadoCorrida.IncidenciaRegistrada> incidencias=new ArrayList<>();
            try(PreparedStatement ps=cn.prepareStatement("""
                    SELECT id_incidencia,tipo,fecha_ocurrencia,activa,fecha_inicio,fecha_fin,
                           id_vehiculo,tipo_averia,ubicacion_x,ubicacion_y,hora_retorno_estimada
                    FROM simulacion_incidencia WHERE id_simulacion=? ORDER BY id_incidencia
                    """)) {
                ps.setLong(1,idSimulacion);
                try(ResultSet rs=ps.executeQuery()) {
                    while(rs.next()) {
                        Timestamp ti=rs.getTimestamp(5), tf=rs.getTimestamp(6), tr=rs.getTimestamp(11);
                        Integer x=(Integer)rs.getObject(9),y=(Integer)rs.getObject(10);
                        long id=rs.getLong(1);
                        incidencias.add(new ResultadoCorrida.IncidenciaRegistrada(
                                id,rs.getString(2),rs.getTimestamp(3).toLocalDateTime(),rs.getBoolean(4),
                                ti==null?null:ti.toLocalDateTime(),tf==null?null:tf.toLocalDateTime(),
                                rs.getString(7),rs.getString(8),x,y,
                                tr==null?null:tr.toLocalDateTime(),List.copyOf(nodos.getOrDefault(id,List.of()))));
                    }
                }
            }
            List<ResultadoCorrida.MantenimientoRegistrado> mantenimientos=new ArrayList<>();
            try(PreparedStatement ps=cn.prepareStatement("""
                    SELECT id_mantenimiento,id_vehiculo,tipo,fecha_inicio,fecha_fin,activo
                    FROM simulacion_mantenimiento WHERE id_simulacion=? ORDER BY id_mantenimiento
                    """)) {
                ps.setLong(1,idSimulacion);
                try(ResultSet rs=ps.executeQuery()) {
                    while(rs.next()) mantenimientos.add(new ResultadoCorrida.MantenimientoRegistrado(
                            rs.getLong(1),rs.getString(2),rs.getString(3),
                            rs.getTimestamp(4).toLocalDateTime(),rs.getTimestamp(5).toLocalDateTime(),
                            rs.getBoolean(6)));
                }
            }
            double costo=0,distancia=0;
            try(PreparedStatement ps=cn.prepareStatement("""
                    SELECT COALESCE(SUM(x.costo_total),0),COALESCE(SUM(x.distancia_total_km),0)
                    FROM (
                        SELECT costo_total,distancia_total_km FROM simulacion_ruta
                        WHERE id_simulacion=?
                        UNION ALL
                        SELECT r.costo_total,r.distancia_total_km
                        FROM ruta r JOIN solucion s ON s.id_solucion=r.id_solucion
                        WHERE s.id_simulacion=? AND NOT EXISTS (
                            SELECT 1 FROM simulacion_ruta a
                            WHERE a.id_simulacion=s.id_simulacion AND a.id_ruta=r.id_ruta
                        )
                    ) x
                    """)) {
                ps.setLong(1,idSimulacion);
                ps.setLong(2,idSimulacion);
                try(ResultSet rs=ps.executeQuery()) {
                    if(rs.next()) {costo=rs.getDouble(1);distancia=rs.getDouble(2);}
                }
            }
            List<ResultadoCorrida.VehiculoInicial> flotaInicial = new ArrayList<>();
            try (PreparedStatement ps = cn.prepareStatement("""
                    SELECT id_vehiculo,tipo,capacidad_paquetes,velocidad_kmh,costo_por_km
                    FROM simulacion_vehiculo WHERE id_simulacion=? ORDER BY id_vehiculo
                    """)) {
                ps.setLong(1,idSimulacion);
                try (ResultSet rs=ps.executeQuery()) {
                    while(rs.next()) flotaInicial.add(new ResultadoCorrida.VehiculoInicial(
                            rs.getString(1),rs.getString(2),rs.getInt(3),rs.getDouble(4),rs.getDouble(5)));
                }
            }
            List<ResultadoCorrida.AlmacenInicial> almacenesIniciales = new ArrayList<>();
            try (PreparedStatement ps = cn.prepareStatement("""
                    SELECT id_almacen,nombre,tipo,ubicacion_x,ubicacion_y,capacidad_maxima
                    FROM simulacion_almacen WHERE id_simulacion=? ORDER BY id_almacen
                    """)) {
                ps.setLong(1,idSimulacion);
                try (ResultSet rs=ps.executeQuery()) {
                    while(rs.next()) almacenesIniciales.add(new ResultadoCorrida.AlmacenInicial(
                            rs.getString(1),rs.getString(2),rs.getString(3),rs.getInt(4),rs.getInt(5),
                            (Integer)rs.getObject(6)));
                }
            }
            List<ResultadoCorrida.FraccionRegistrada> fraccionesHistoricas = new ArrayList<>();
            try (PreparedStatement ps = cn.prepareStatement("""
                    SELECT id_pedido,id_fraccion,cantidad_qq,id_vehiculo,estado,fecha_arribo,fecha_entrega
                    FROM simulacion_fraccion WHERE id_simulacion=? ORDER BY id_pedido,id_fraccion
                    """)) {
                ps.setLong(1, idSimulacion);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Timestamp arribo = rs.getTimestamp(6), entrega = rs.getTimestamp(7);
                        fraccionesHistoricas.add(new ResultadoCorrida.FraccionRegistrada(
                                rs.getLong(1),rs.getLong(2),rs.getInt(3),rs.getString(4),
                                rs.getString(5),arribo == null ? null : arribo.toLocalDateTime(),
                                entrega == null ? null : entrega.toLocalDateTime()));
                    }
                }
            }
            Long pedidoColapso = null;
            LocalDateTime instanteColapso = null;
            try (PreparedStatement ps = cn.prepareStatement("""
                    SELECT id_pedido,instante FROM simulacion_colapso WHERE id_simulacion=?
                    """)) {
                ps.setLong(1, idSimulacion);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        pedidoColapso = rs.getLong(1);
                        instanteColapso = rs.getTimestamp(2).toLocalDateTime();
                    }
                }
            }
            List<DiagnosticoPlanificacion> diagnosticos = new ArrayList<>();
            try (PreparedStatement ps = cn.prepareStatement("""
                    SELECT instante,id_pedido,motivo FROM simulacion_diagnostico
                    WHERE id_simulacion=? ORDER BY instante,id_pedido LIMIT 10000
                    """)) {
                ps.setLong(1, idSimulacion);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        Timestamp instanteDiagnostico = rs.getTimestamp(1);
                        long idPedidoDiagnostico = rs.getLong(2);
                        String motivoDiagnostico = rs.getString(3);
                        // Ignorar datos auxiliares inválidos que pudieran haber
                        // quedado almacenados por versiones anteriores.
                        if (instanteDiagnostico == null || idPedidoDiagnostico <= 0
                                || motivoDiagnostico == null || motivoDiagnostico.isBlank()) {
                            continue;
                        }
                        diagnosticos.add(new DiagnosticoPlanificacion(
                                instanteDiagnostico.toLocalDateTime(),
                                idPedidoDiagnostico, motivoDiagnostico));
                    }
                }
            }
            return new ResultadoCorrida(idSimulacion,escenario,estado,inicio,fin,tiempo,
                    pedidos.size(),entregados,retrasados,costo,distancia,
                    List.copyOf(pedidos),List.copyOf(incidencias),List.copyOf(mantenimientos),
                    List.copyOf(flotaInicial),List.copyOf(almacenesIniciales),
                    List.copyOf(fraccionesHistoricas), pedidoColapso, instanteColapso,
                    List.copyOf(diagnosticos));
        } catch(SQLException e) {
            throw new IllegalStateException("No se pudo consultar el resultado",e);
        }
    }

    @Override
    public synchronized ContextoOperativo cargarContexto(
            String perfil,
            LocalDateTime reloj,
            LocalDateTime finVentana) {

        asegurarDemandaGeneradaHasta(reloj.toLocalDate());

        try (Connection cn = fuente.getConnection()) {
            cn.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            cn.setAutoCommit(false);
            try {
                Configuracion configuracion = JdbcParametros.leer(cn, perfil, false);
                JdbcParametros.validar(configuracion);

                int[] dimensiones = dimensionesCacheadas(cn);
                int ancho = dimensiones[0];
                int alto = dimensiones[1];

                List<Almacen> almacenes = cargarAlmacenesCacheados(cn, ancho, alto);
                List<Vehiculo> vehiculos = leerVehiculos(cn, ancho, alto);
                int capacidadMaxima = vehiculos.stream().mapToInt(Vehiculo::getCapacidadPaquetes)
                        .max().orElseThrow(() -> new IllegalArgumentException("No hay flota configurada"));
                // Fraccionar solo cuando ningún vehículo disponible puede llevar el pedido completo.
                // Se usa la mayor capacidad disponible, no la menor.
                int capacidadDisponible = vehiculos.stream().filter(Vehiculo::isDisponible)
                        .mapToInt(Vehiculo::getCapacidadPaquetes).max().orElse(0);
                List<Pedido> pedidos = leerPedidosSimuladosPlanificables(
                        reloj, finVentana, ancho, alto, capacidadMaxima, capacidadDisponible,
                        vehiculos, configuracionDemanda != null
                                && configuracionDemanda.escenario() == EscenarioSimulacion.OPERACION_DIARIA);
                Set<String> bloqueados = cargarNodosBloqueados(reloj);

                ReglasPlanificacion reglas = ReglasPlanificacion.desde(
                        configuracion,
                        ancho,
                        alto);

                ContextoPlanificacion contexto = new ContextoPlanificacion(
                        pedidos,
                        vehiculos,
                        almacenes,
                        reloj,
                        reglas,
                        bloqueados,
                        true, cargarCalendarioBloqueos(reloj, reloj.plusHours(48)),
                        cargarDisponibilidadHasta(reloj, reloj.plusHours(48)));

                cn.commit();
                return new ContextoOperativo(configuracion, contexto);
            } catch (RuntimeException | SQLException e) {
                cn.rollback();
                if (e instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new IllegalStateException("No se pudo construir el contexto operativo", e);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo construir el contexto operativo", e);
        }
    }

    private Map<String, LocalDateTime> cargarDisponibilidadHasta(LocalDateTime desde, LocalDateTime hasta) {
        Map<String, LocalDateTime> limites = new HashMap<>();
        for (MantenimientoCache m : cacheEventos().mantenimientos()) {
            if (m.fin().isAfter(desde) && !m.inicio().isAfter(hasta)) {
                limites.merge(m.idVehiculo(), m.inicio(), (a, b) -> a.isBefore(b) ? a : b);
            }
        }
        return Map.copyOf(limites);
    }

    @Override
    public synchronized List<Bloqueo> cargarCalendarioBloqueos(LocalDateTime desde, LocalDateTime hasta) {
        if (desde == null || hasta == null || hasta.isBefore(desde)) return List.of();
        return cacheEventos().bloqueos().stream()
                .filter(b -> b.fin().isAfter(desde) && !b.inicio().isAfter(hasta))
                .toList();
    }

    private static String claveBloqueo(Bloqueo b) {
        return b.inicio()+"/"+b.fin()+"/"+b.vertices().stream()
                .map(n->n.getX()+","+n.getY()).collect(java.util.stream.Collectors.joining(";"));
    }

    private static String claveMantenimiento(MantenimientoCache m) {
        return m.idVehiculo() + "/" + m.inicio() + "/" + m.fin();
    }

    @Override
    public synchronized LocalDateTime proximoEvento(LocalDateTime desde, LocalDateTime hasta) {
        asegurarDemandaGeneradaHasta(hasta.toLocalDate());
        LocalDateTime siguiente = hasta;

        LocalDateTime llegadaSiguiente = pedidosPorLlegada.higherKey(desde);
        if (llegadaSiguiente != null && llegadaSiguiente.isBefore(siguiente)) siguiente = llegadaSiguiente;

        LocalDateTime vencimientoSiguiente = pedidosPorVencimiento.higherKey(desde);
        if (vencimientoSiguiente != null) {
            LocalDateTime instanteIncumplimiento = vencimientoSiguiente.plusNanos(1);
            if (instanteIncumplimiento.isBefore(siguiente)) siguiente = instanteIncumplimiento;
        }

        LocalDateTime eventoOperativo = cacheEventos().instantes().higher(desde);
        if (eventoOperativo != null && eventoOperativo.isBefore(siguiente)) siguiente = eventoOperativo;
        return siguiente;
    }

    private void actualizarCacheBloqueos(LocalDateTime reloj) {
        CacheEventosOperativos cache = cacheEventos();
        if (reloj == null) return;
        if (relojBloqueosCache != null && !reloj.isBefore(relojBloqueosCache)) {
            LocalDateTime siguienteCambio = cache.instantesBloqueos().higher(relojBloqueosCache);
            if (siguienteCambio == null || reloj.isBefore(siguienteCambio)) return;
        }
        Set<String> salida = new HashSet<>();
        int total = 0;
        for (Bloqueo bloqueo : cache.bloqueos()) {
            if (bloqueo.activoEn(reloj)) {
                total++;
                salida.addAll(cache.nodosPorBloqueo().getOrDefault(bloqueo, Set.of()));
            }
        }
        nodosBloqueadosCache = Set.copyOf(salida);
        cantidadBloqueosCache = total;
        relojBloqueosCache = reloj;
    }

    @Override
    public synchronized Set<String> cargarNodosBloqueados(LocalDateTime reloj) {
        actualizarCacheBloqueos(reloj);
        return nodosBloqueadosCache;
    }

    @Override
    public synchronized int contarBloqueosActivos(LocalDateTime reloj) {
        actualizarCacheBloqueos(reloj);
        return cantidadBloqueosCache;
    }

    @Override
    public synchronized List<Almacen> cargarAlmacenesActuales() {
        try (Connection cn = fuente.getConnection()) {
            int[] dimensiones = dimensionesCacheadas(cn);
            return cargarAlmacenesCacheados(cn, dimensiones[0], dimensiones[1]);
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudieron consultar los almacenes", e);
        }
    }

    /**
     * Dimensiones y metadatos de almacén son estables durante una corrida.
     * El stock se invalida en cada consumo, devolución o recarga.
     */
    private int[] dimensionesCacheadas(Connection cn) throws SQLException {
        if (dimensionesCache == null) {
            int[] dimensiones = leerDimensiones(cn);
            dimensionesCache = new DimensionesCache(dimensiones[0], dimensiones[1]);
        }
        return new int[]{dimensionesCache.ancho(), dimensionesCache.alto()};
    }

    private List<Almacen> cargarAlmacenesCacheados(Connection cn, int ancho, int alto)
            throws SQLException {
        if (almacenesCache == null) {
            almacenesCache = leerAlmacenes(cn, ancho, alto).stream()
                    .map(a -> new AlmacenCache(a.getIdAlmacen(), a.getUbicacion(),
                            a.getCapacidadMaxima(), a.getStockActual()))
                    .toList();
        }
        // Cada contexto recibe instancias independientes: Almacen mantiene stock mutable.
        return almacenesCache.stream()
                .map(a -> new Almacen(a.idAlmacen(), a.ubicacion(),
                        a.capacidadMaxima(), a.stockActual()))
                .toList();
    }

    private synchronized void invalidarCacheAlmacenes() {
        almacenesCache = null;
    }

    @Override
    public Map<String, VehiculoPersistido> cargarVehiculosPersistidos() {
        Map<String, VehiculoPersistido> salida = new HashMap<>();
        try (Connection cn = fuente.getConnection();
             PreparedStatement ps = cn.prepareStatement("""
                     SELECT id_vehiculo, estado, posicion_x, posicion_y, capacidad_paquetes
                     FROM vehiculo
                     ORDER BY id_vehiculo
                     """);
             ResultSet rs = ps.executeQuery()) {

            while (rs.next()) {
                VehiculoPersistido v = new VehiculoPersistido(
                        rs.getString("id_vehiculo"),
                        rs.getString("estado"),
                        rs.getInt("posicion_x"),
                        rs.getInt("posicion_y"));
                salida.put(v.idVehiculo(), v);
            }
            return Map.copyOf(salida);
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo consultar el estado de la flota", e);
        }
    }

    @Override
    public synchronized Map<String, AveriaVehiculo> cargarAveriasActivas(LocalDateTime reloj) {
        Map<String, AveriaVehiculo> resultado = new HashMap<>();
        for (AveriaVehiculo averia : cacheEventos().averias()) {
            LocalDateTime retorno = averia.horaRetornoEstimada();
            if (averia.fechaOcurrencia().isAfter(reloj)
                    || (retorno != null && !retorno.isAfter(reloj))) continue;
            resultado.putIfAbsent(averia.idVehiculo(), averia);
        }
        return Map.copyOf(resultado);
    }

    @Override
    public List<pe.edu.pucp.sisrap.simulacion.dominio.PerfilFlotaSimulacion> cargarPerfilesFlota() {
        List<pe.edu.pucp.sisrap.simulacion.dominio.PerfilFlotaSimulacion> perfiles = new ArrayList<>();
        try (Connection cn = fuente.getConnection();
             PreparedStatement ps = cn.prepareStatement("""
                     SELECT id_vehiculo, tipo, costo_por_km
                     FROM vehiculo ORDER BY id_vehiculo
                     """);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                perfiles.add(new pe.edu.pucp.sisrap.simulacion.dominio.PerfilFlotaSimulacion(
                        rs.getString(1), rs.getString(2), rs.getDouble(3)));
            }
            return List.copyOf(perfiles);
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudieron cargar los datos de la flota", e);
        }
    }

    @Override
    public synchronized List<VehiculoSnapshot> cargarVehiculosSnapshot() {
        if (vehiculosSnapshotCache != null) return vehiculosSnapshotCache;
        List<VehiculoSnapshot> salida = new ArrayList<>();
        try (Connection cn = fuente.getConnection();
             PreparedStatement ps = cn.prepareStatement("""
                     SELECT id_vehiculo, estado, posicion_x, posicion_y, capacidad_paquetes
                     FROM vehiculo
                     ORDER BY id_vehiculo
                     """);
             ResultSet rs = ps.executeQuery()) {

            while (rs.next()) {
                salida.add(new VehiculoSnapshot(
                        rs.getString("id_vehiculo"),
                        rs.getString("estado"),
                        rs.getInt("posicion_x"),
                        rs.getInt("posicion_y"),
                        null,
                        List.of(),
                        rs.getInt("capacidad_paquetes"),
                        0, 0, 0));
            }
            vehiculosSnapshotCache = List.copyOf(salida);
            return vehiculosSnapshotCache;
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo consultar la flota", e);
        }
    }

    @Override
    public synchronized void sincronizarDisponibilidad(LocalDateTime reloj) {
        sincronizarYCargarDisponibilidad(reloj);
    }

    @Override
    public synchronized Map<String, VehiculoPersistido> sincronizarYCargarDisponibilidad(LocalDateTime reloj) {
        try (Connection cn = fuente.getConnection()) {
            cn.setAutoCommit(false);
            try {
                LocalDateTime inicioTurno =
                        pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa.inicioTurno(reloj);
                if (!inicioTurno.equals(turnoAsignado)) {
                    int hora = inicioTurno.getHour();
                    int turno = hora == 7 ? 1 : hora == 15 ? 2 : 3;
                    try (PreparedStatement ps = cn.prepareStatement("""
                            UPDATE vehiculo
                            SET id_conductor_actual=CONCAT('SIS-',id_vehiculo,'-',?)
                            """)) {
                        ps.setInt(1, turno);
                        ps.executeUpdate();
                    }
                }
                finalizarAveriasConRetornoCumplido(cn, reloj);
                Map<String, PuntoSimulacion> averiados = leerAveriasActivas(cn, reloj);
                Set<String> mantenimientos = leerMantenimientosActivos(cn, reloj);
                Map<String, VehiculoPersistido> vehiculos = leerVehiculosPersistidos(cn);

                Map<String, VehiculoPersistido> actualizados = new HashMap<>();
                try (PreparedStatement psEstado = cn.prepareStatement("""
                             UPDATE vehiculo
                             SET estado = ?
                             WHERE id_vehiculo = ?
                             """);
                     PreparedStatement psAveria = cn.prepareStatement("""
                             UPDATE vehiculo
                             SET estado = 'EN_AVERIA',
                                 posicion_x = ?,
                                 posicion_y = ?
                             WHERE id_vehiculo = ?
                             """)) {

                    for (VehiculoPersistido v : vehiculos.values()) {
                        actualizados.put(v.idVehiculo(), v);
                        PuntoSimulacion ubicacionAveria = averiados.get(v.idVehiculo());
                        if (ubicacionAveria != null) {
                            actualizados.put(v.idVehiculo(), new VehiculoPersistido(v.idVehiculo(),
                                    "EN_AVERIA", ubicacionAveria.x(), ubicacionAveria.y()));
                            if (!"EN_AVERIA".equals(v.estado())
                                    || v.x() != ubicacionAveria.x()
                                    || v.y() != ubicacionAveria.y()) {
                                psAveria.setInt(1, ubicacionAveria.x());
                                psAveria.setInt(2, ubicacionAveria.y());
                                psAveria.setString(3, v.idVehiculo());
                                psAveria.addBatch();
                            }
                            continue;
                        }

                        if (mantenimientos.contains(v.idVehiculo())) {
                            actualizados.put(v.idVehiculo(), new VehiculoPersistido(v.idVehiculo(),
                                    "EN_MANTENIMIENTO", v.x(), v.y()));
                            if (!"EN_MANTENIMIENTO".equals(v.estado())) {
                                psEstado.setString(1, "EN_MANTENIMIENTO");
                                psEstado.setString(2, v.idVehiculo());
                                psEstado.addBatch();
                            }
                            continue;
                        }

                        if ("EN_AVERIA".equals(v.estado())
                                || "EN_MANTENIMIENTO".equals(v.estado())) {
                            actualizados.put(v.idVehiculo(), new VehiculoPersistido(v.idVehiculo(),
                                    "DISPONIBLE", v.x(), v.y()));
                            psEstado.setString(1, "DISPONIBLE");
                            psEstado.setString(2, v.idVehiculo());
                            psEstado.addBatch();
                        }
                    }

                    psAveria.executeBatch();
                    psEstado.executeBatch();
                }

                cn.commit();
                vehiculosSnapshotCache = null;
                turnoAsignado = pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa.inicioTurno(reloj);
                // Los eventos permanecen cacheados durante la corrida: las averías
                // con retorno cumplido se filtran por reloj en cargarAveriasActivas.
                return Map.copyOf(actualizados);
            } catch (RuntimeException | SQLException e) {
                cn.rollback();
                if (e instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new IllegalStateException("No se pudo sincronizar disponibilidad", e);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo sincronizar disponibilidad", e);
        }
    }

    @Override
    public synchronized long idPedidoVisible(long idPedidoPlanificado) {
        if (idPedidoPlanificado > 0) return idPedidoPlanificado;

        // Las fracciones pueden provenir de varias divisiones sucesivas. Resolver
        // toda la cadena hasta el pedido persistido original, evitando ciclos.
        long actual = idPedidoPlanificado;
        Set<Long> visitados = new HashSet<>();
        while (actual <= 0 && visitados.add(actual)) {
            FraccionPedido fraccion = fracciones.get(actual);
            if (fraccion == null || fraccion.idPedido == actual) return idPedidoPlanificado;
            actual = fraccion.idPedido;
        }
        return actual > 0 ? actual : idPedidoPlanificado;
    }

    @Override
    public synchronized List<Pedido> dividirPedidoEnRuta(Pedido pedido, int capacidadPorVehiculo) {
        return dividirPedidoEnRuta(pedido, capacidadPorVehiculo, null);
    }

    @Override
    public synchronized List<Pedido> dividirPedidoEnRuta(
            Pedido pedido, int capacidadPorVehiculo, String idVehiculo) {
        resumenCache = null;
        if (pedido == null || capacidadPorVehiculo <= 0) {
            throw new IllegalArgumentException("Pedido y capacidad de trasvase inválidos");
        }
        if (pedido.getCantidadQq() <= capacidadPorVehiculo) return List.of(pedido);

        FraccionPedido anterior = fracciones.get(pedido.getIdPedido());
        PedidoSimulado padre = pedidosSimulados.get(
                anterior == null ? pedido.getIdPedido() : anterior.idPedido);
        if (padre == null || padre.id < 0) {
            throw new IllegalArgumentException("Pedido de trasvase inexistente: "
                    + pedido.getIdPedido());
        }
        int cantidadOriginal = anterior == null ? padre.cantidad : anterior.cantidad;
        EstadoPedido estadoOriginal = anterior == null ? padre.estado : anterior.estado;
        if (cantidadOriginal != pedido.getCantidadQq()
                || (estadoOriginal != EstadoPedido.EN_RUTA
                    && estadoOriginal != EstadoPedido.RETRASADO)) {
            throw new IllegalStateException(
                    "Solo es posible fraccionar paquetes que permanecen en ruta");
        }
        if (anterior == null && !padre.fracciones.isEmpty()) {
            throw new IllegalStateException(
                    "El pedido ya se encuentra dividido en fracciones");
        }

        String vehiculoAnterior = anterior == null
                ? idVehiculo : (anterior.idVehiculo == null ? idVehiculo : anterior.idVehiculo);
        if (anterior != null) {
            padre.fracciones.remove(anterior);
            fracciones.remove(anterior.id);
        }
        int restante = cantidadOriginal;
        List<Pedido> partes = new ArrayList<>();
        while (restante > 0) {
            int cantidad = Math.min(restante, capacidadPorVehiculo);
            FraccionPedido parte = new FraccionPedido(siguienteFraccion--, padre.id, cantidad);
            parte.estado = estadoOriginal;
            parte.idVehiculo = vehiculoAnterior;
            padre.fracciones.add(parte);
            fracciones.put(parte.id, parte);
            partes.add(new Pedido(
                    parte.id, pedido.getIdCliente(), cantidad,
                    pedido.getPrioridad(), pedido.getUbicacion(),
                    pedido.getFechaLlegada(), pedido.getHorasLimite()));
            restante -= cantidad;
        }
        sincronizarPedidoAgrupado(padre);
        return List.copyOf(partes);
    }

    @Override
    public synchronized List<Pedido> dividirPedidoPendiente(
            Pedido pedido, int cantidadPrimeraParte) {
        resumenCache = null;
        if (pedido == null || cantidadPrimeraParte <= 0
                || cantidadPrimeraParte > pedido.getCantidadQq()) {
            throw new IllegalArgumentException("Cantidad de fracción pendiente inválida");
        }
        if (cantidadPrimeraParte == pedido.getCantidadQq()) return List.of(pedido);

        FraccionPedido anterior = fracciones.get(pedido.getIdPedido());
        PedidoSimulado padre = pedidosSimulados.get(
                anterior == null ? pedido.getIdPedido() : anterior.idPedido);
        if (padre == null || padre.id <= 0) {
            throw new IllegalArgumentException("Pedido pendiente inexistente: "
                    + pedido.getIdPedido());
        }

        EstadoPedido estadoOriginal;
        if (anterior == null) {
            if (!padre.fracciones.isEmpty() || padre.cantidad != pedido.getCantidadQq()
                    || !pendienteParaPlanificar(padre.estado)) {
                throw new IllegalStateException("El pedido ya no está disponible para dividirse");
            }
            estadoOriginal = padre.estado;
        } else {
            if (anterior.cantidad != pedido.getCantidadQq()
                    || !pendienteParaPlanificar(anterior.estado)
                    || anterior.idVehiculo != null || anterior.fechaArribo != null) {
                throw new IllegalStateException("La fracción ya no está pendiente de asignación");
            }
            estadoOriginal = anterior.estado;
            padre.fracciones.remove(anterior);
            fracciones.remove(anterior.id);
        }

        FraccionPedido primera = new FraccionPedido(
                siguienteFraccion--, padre.id, cantidadPrimeraParte);
        primera.estado = estadoOriginal;
        FraccionPedido restante = new FraccionPedido(
                siguienteFraccion--, padre.id, pedido.getCantidadQq() - cantidadPrimeraParte);
        restante.estado = estadoOriginal;
        padre.fracciones.add(primera);
        padre.fracciones.add(restante);
        fracciones.put(primera.id, primera);
        fracciones.put(restante.id, restante);
        sincronizarPedidoAgrupado(padre);

        return List.of(
                new Pedido(primera.id, padre.cliente, primera.cantidad,
                        padre.prioridad, pedido.getUbicacion(),
                        padre.fechaLlegada, padre.horasLimite),
                new Pedido(restante.id, padre.cliente, restante.cantidad,
                        padre.prioridad, pedido.getUbicacion(),
                        padre.fechaLlegada, padre.horasLimite));
    }

    @Override
    public synchronized List<Pedido> registrarTrasvase(
            List<Pedido> pedidos, String idVehiculo) {
        resumenCache = null;
        if (pedidos == null || idVehiculo == null || idVehiculo.isBlank()) {
            throw new IllegalArgumentException("Datos del trasvase inválidos");
        }
        List<Pedido> resultado = new ArrayList<>();
        for (Pedido pedido : pedidos) {
            FraccionPedido fraccion = fracciones.get(pedido.getIdPedido());
            if (fraccion != null) {
                fraccion.idVehiculo = idVehiculo;
                resultado.add(pedido);
                continue;
            }
            PedidoSimulado padre = pedidosSimulados.get(pedido.getIdPedido());
            if (padre == null || padre.id < 0 || !padre.fracciones.isEmpty()
                    || (padre.estado != EstadoPedido.EN_RUTA
                        && padre.estado != EstadoPedido.RETRASADO)) {
                throw new IllegalStateException(
                        "El pedido no está disponible para su trasvase: "
                                + pedido.getIdPedido());
            }
            FraccionPedido nueva = new FraccionPedido(
                    siguienteFraccion--, padre.id, pedido.getCantidadQq());
            nueva.estado = padre.estado;
            nueva.idVehiculo = idVehiculo;
            padre.fracciones.add(nueva);
            fracciones.put(nueva.id, nueva);
            resultado.add(new Pedido(nueva.id, pedido.getIdCliente(),
                    pedido.getCantidadQq(), pedido.getPrioridad(),
                    pedido.getUbicacion(), pedido.getFechaLlegada(),
                    pedido.getHorasLimite()));
        }
        return List.copyOf(resultado);
    }

    @Override
    public synchronized Pedido reasignarCargaEnRuta(
            Pedido origen, Pedido destino, String idVehiculo, LocalDateTime reloj) {
        resumenCache = null;
        if (origen == null || destino == null || idVehiculo == null || idVehiculo.isBlank()) {
            throw new IllegalArgumentException("Datos de reasignación de carga inválidos");
        }
        if (origen.getCantidadQq() != destino.getCantidadQq()) {
            throw new IllegalArgumentException("La reasignación debe conservar exactamente la cantidad física de carga");
        }

        FraccionPedido fraccionOrigen = fracciones.get(origen.getIdPedido());
        if (fraccionOrigen == null) {
            // Una ruta puede conservar el ID del pedido padre cuando su cantidad
            // cabe completa en un solo vehículo. Para poder reasignar esa carga
            // sin falsear su custodia, se materializa una única fracción a bordo.
            PedidoSimulado padreOrigenDirecto = pedidosSimulados.get(origen.getIdPedido());
            if (padreOrigenDirecto == null || !padreOrigenDirecto.fracciones.isEmpty()
                    || padreOrigenDirecto.cantidad != origen.getCantidadQq()
                    || (padreOrigenDirecto.estado != EstadoPedido.EN_RUTA
                        && padreOrigenDirecto.estado != EstadoPedido.RETRASADO)) {
                throw new IllegalStateException(
                        "La carga de origen ya no está asignada al vehículo indicado");
            }
            fraccionOrigen = new FraccionPedido(siguienteFraccion--,
                    padreOrigenDirecto.id, padreOrigenDirecto.cantidad);
            fraccionOrigen.estado = padreOrigenDirecto.estado;
            fraccionOrigen.idVehiculo = idVehiculo;
            padreOrigenDirecto.fracciones.add(fraccionOrigen);
            fracciones.put(fraccionOrigen.id, fraccionOrigen);
        }
        if (fraccionOrigen.cantidad != origen.getCantidadQq()
                || (fraccionOrigen.estado != EstadoPedido.EN_RUTA
                    && fraccionOrigen.estado != EstadoPedido.RETRASADO)
                || !idVehiculo.equals(fraccionOrigen.idVehiculo)) {
            throw new IllegalStateException("La carga de origen ya no está asignada al vehículo indicado");
        }

        FraccionPedido fraccionDestino = fracciones.get(destino.getIdPedido());
        PedidoSimulado padreDestino;
        Pedido pedidoAsignado;
        if (fraccionDestino != null) {
            padreDestino = pedidosSimulados.get(fraccionDestino.idPedido);
            if (padreDestino == null || fraccionDestino.cantidad != destino.getCantidadQq()
                    || !pendienteParaPlanificar(fraccionDestino.estado)) {
                throw new IllegalStateException("La fracción destino ya no está pendiente de asignación");
            }
            fraccionDestino.estado = EstadoPedido.EN_RUTA;
            fraccionDestino.idVehiculo = idVehiculo;
            pedidoAsignado = destino;
        } else {
            padreDestino = pedidosSimulados.get(destino.getIdPedido());
            if (padreDestino == null || padreDestino.id <= 0
                    || !padreDestino.fracciones.isEmpty()
                    || !pendienteParaPlanificar(padreDestino.estado)
                    || padreDestino.cantidad != destino.getCantidadQq()) {
                throw new IllegalStateException("El pedido destino ya no está disponible para reasignación directa");
            }
            FraccionPedido nueva = new FraccionPedido(siguienteFraccion--,
                    padreDestino.id, destino.getCantidadQq());
            nueva.estado = EstadoPedido.EN_RUTA;
            nueva.idVehiculo = idVehiculo;
            padreDestino.fracciones.add(nueva);
            fracciones.put(nueva.id, nueva);
            pedidoAsignado = new Pedido(nueva.id, padreDestino.cliente,
                    nueva.cantidad, padreDestino.prioridad, destino.getUbicacion(),
                    padreDestino.fechaLlegada, padreDestino.horasLimite);
        }

        PedidoSimulado padreOrigen = pedidosSimulados.get(fraccionOrigen.idPedido);
        fraccionOrigen.idVehiculo = null;
        fraccionOrigen.estado = padreOrigen != null && padreOrigen.fechaLimite().isBefore(reloj)
                ? EstadoPedido.RETRASADO : EstadoPedido.REASIGNADO;

        sincronizarPedidoAgrupado(padreOrigen);
        sincronizarPedidoAgrupado(padreDestino);
        return pedidoAsignado;
    }

    @Override
    public synchronized void marcarPedidosEnRuta(Collection<Long> idsPedidos) {
        resumenCache = null;
        if (idsPedidos == null || idsPedidos.isEmpty()) return;
        for (Long id : idsPedidos) {
            FraccionPedido fraccion = fracciones.get(id);
            if (fraccion != null) {
                if (pendienteParaPlanificar(fraccion.estado)) {
                    fraccion.estado = EstadoPedido.EN_RUTA;
                    sincronizarPedidoAgrupado(pedidosSimulados.get(fraccion.idPedido));
                }
                continue;
            }
            PedidoSimulado pedido = pedidosSimulados.get(id);
            if (pedido != null && pendienteParaPlanificar(pedido.estado)) {
                cambiarEstadoPedido(id, "EN_RUTA", null);
                pedido.estado = EstadoPedido.EN_RUTA;
                actualizarIndicePlanificable(pedido);
            }
        }
    }

    @Override
    public synchronized void reencolarPedidos(Collection<Long> idsPedidos, LocalDateTime reloj) {
        resumenCache = null;
        if (idsPedidos == null || idsPedidos.isEmpty()) return;
        for (Long id : idsPedidos) {
            FraccionPedido fraccion = fracciones.get(id);
            if (fraccion != null) {
                if (fraccion.estado == EstadoPedido.EN_RUTA) {
                    PedidoSimulado padre = pedidosSimulados.get(fraccion.idPedido);
                    fraccion.idVehiculo = null;
                    fraccion.estado = padre.fechaLimite().isBefore(reloj)
                            ? EstadoPedido.RETRASADO : EstadoPedido.REASIGNADO;
                    sincronizarPedidoAgrupado(padre);
                }
                continue;
            }
            PedidoSimulado pedido = pedidosSimulados.get(id);
            if (pedido == null || pedido.estado != EstadoPedido.EN_RUTA) continue;
            EstadoPedido nuevo = pedido.fechaLimite().isBefore(reloj)
                    ? EstadoPedido.RETRASADO : EstadoPedido.REASIGNADO;
            cambiarEstadoPedido(id, nuevo.name(), null);
            pedido.estado = nuevo;
            actualizarIndicePlanificable(pedido);
        }
    }

    @Override
    public synchronized boolean entregarPedido(long idPedido, LocalDateTime fechaEntrega) {
        FraccionPedido fraccion = fracciones.get(idPedido);
        if (fraccion != null) {
            if (fraccion.estado == EstadoPedido.ENTREGADO && fraccion.fechaEntrega != null) {
                return true; // Operación idempotente si se reintenta una confirmación.
            }
            if (fraccion.estado != EstadoPedido.EN_RUTA
                    && fraccion.estado != EstadoPedido.RETRASADO) {
                return false;
            }
            fraccion.estado = EstadoPedido.ENTREGADO;
            fraccion.fechaEntrega = fechaEntrega;
            sincronizarPedidoAgrupado(pedidosSimulados.get(fraccion.idPedido));
            resumenCache = null;
            return true;
        }
        PedidoSimulado pedido = pedidosSimulados.get(idPedido);
        if (pedido == null || pedido.id < 0) {
            throw new IllegalArgumentException("Pedido simulado inexistente: " + idPedido);
        }
        if (pedido.estado == EstadoPedido.ENTREGADO && pedido.fechaEntregaReal != null) {
            return true;
        }
        if (pedido.estado != EstadoPedido.EN_RUTA && pedido.estado != EstadoPedido.RETRASADO) {
            return false;
        }
        cambiarEstadoPedido(idPedido, "ENTREGADO", fechaEntrega);
        pedido.estado = EstadoPedido.ENTREGADO;
        pedido.fechaEntregaReal = fechaEntrega;
        actualizarIndicePlanificable(pedido);
        resumenCache = null;
        return true;
    }

    @Override
    public synchronized void registrarArribo(long idPedido, LocalDateTime fechaArribo) {
        resumenCache = null;
        FraccionPedido fraccion = fracciones.get(idPedido);
        PedidoSimulado pedido = fraccion != null
                ? pedidosSimulados.get(fraccion.idPedido) : pedidosSimulados.get(idPedido);
        if (pedido == null || pedido.id < 0) {
            throw new IllegalArgumentException("Pedido no disponible: " + idPedido);
        }
        if (fraccion != null && (fraccion.fechaArribo == null || fechaArribo.isBefore(fraccion.fechaArribo)))
            fraccion.fechaArribo = fechaArribo;
        LocalDateTime arriboPadre = fraccion == null ? fechaArribo :
                pedido.fracciones.stream().allMatch(f -> f.fechaArribo != null)
                ? pedido.fracciones.stream().map(f -> f.fechaArribo)
                        .max(LocalDateTime::compareTo).orElseThrow() : null;
        if (arriboPadre == null) return;
        try (Connection cn = fuente.getConnection();
             PreparedStatement ps = cn.prepareStatement("""
                     INSERT INTO pedido_arribo(id_pedido,fecha_arribo) VALUES(?,?)
                     ON DUPLICATE KEY UPDATE fecha_arribo=LEAST(fecha_arribo,VALUES(fecha_arribo))
                     """)) {
            ps.setLong(1,pedido.id);
            ps.setTimestamp(2,Timestamp.valueOf(arriboPadre));
            ps.executeUpdate();
            if (pedido.fechaArribo == null || pedido.fechaArribo.isAfter(arriboPadre)) {
                pedido.fechaArribo = arriboPadre;
            }
        } catch(SQLException e) {
            throw new IllegalStateException("No se pudo registrar el arribo del pedido",e);
        }
    }

    @Override
    public synchronized void marcarPedidosRetrasados(LocalDateTime reloj) {
        boolean huboCambios = false;
        NavigableMap<LocalDateTime, Set<Long>> vencidos = ultimoVencimientoMarcado == null
                ? pedidosPorVencimiento.headMap(reloj, false)
                : pedidosPorVencimiento.subMap(ultimoVencimientoMarcado, false, reloj, false);
        // El cursor representa la última fecha límite ya examinada, no el reloj.
        // Si un evento coincide exactamente con un vencimiento, se revisa en el siguiente avance.
        LocalDateTime ultimoVencimientoDisponible = pedidosPorVencimiento.lowerKey(reloj);
        if (vencidos.isEmpty()) {
            ultimoVencimientoMarcado = ultimoVencimientoDisponible;
            return;
        }

        List<PedidoSimulado> candidatos = new ArrayList<>();
        for (Set<Long> ids : vencidos.values()) {
            for (Long id : ids) {
                if (id == null || id < 0) continue;
                PedidoSimulado pedido = pedidosSimulados.get(id);
                if (pedido != null && (pedido.fechaArribo == null
                        || pedido.fechaArribo.isAfter(pedido.fechaLimite()))) {
                    candidatos.add(pedido);
                }
            }
        }
        ultimoVencimientoMarcado = ultimoVencimientoDisponible;

        for (PedidoSimulado pedido : candidatos) {
            boolean cambioPedido = false;
            if (!pedido.fracciones.isEmpty()) {
                for (FraccionPedido fraccion : pedido.fracciones) {
                    // EN_RUTA se conserva hasta que exista un evento de reencolado.
                    if (fraccion.fechaArribo == null
                            && fraccion.estado != EstadoPedido.ENTREGADO
                            && fraccion.estado != EstadoPedido.EN_RUTA
                            && fraccion.estado != EstadoPedido.RETRASADO) {
                        fraccion.estado = EstadoPedido.RETRASADO;
                        cambioPedido = true;
                    }
                }
                if (cambioPedido) sincronizarPedidoAgrupado(pedido);
            } else if (pedido.estado != EstadoPedido.ENTREGADO
                    && pedido.estado != EstadoPedido.EN_RUTA
                    && pedido.estado != EstadoPedido.RETRASADO) {
                cambiarEstadoPedido(pedido.id, "RETRASADO", null);
                pedido.estado = EstadoPedido.RETRASADO;
                actualizarIndicePlanificable(pedido);
                cambioPedido = true;
            }
            huboCambios |= cambioPedido;
        }
        if (huboCambios) resumenCache = null;
    }

    @Override
    public synchronized java.util.Optional<IncumplimientoPedido> primerVencimientoEntre(
            LocalDateTime desde, LocalDateTime hasta) {
        NavigableMap<LocalDateTime, Set<Long>> rango = pedidosPorVencimiento.subMap(
                desde, false, hasta, true);
        IncumplimientoPedido primero = null;
        for (var entrada : rango.entrySet()) {
            for (Long id : entrada.getValue()) {
                if (id == null || id <= 0) continue;
                PedidoSimulado pedido = pedidosSimulados.get(id);
                if (pedido == null || pedido.fechaLlegada.isAfter(hasta)
                        || (pedido.fechaArribo != null
                            && !pedido.fechaArribo.isAfter(pedido.fechaLimite()))) continue;
                IncumplimientoPedido candidato = new IncumplimientoPedido(
                        pedido.id, pedido.fechaLimite().plusNanos(1));
                if (primero == null || candidato.instante().isBefore(primero.instante())
                        || (candidato.instante().equals(primero.instante())
                            && candidato.idPedido() < primero.idPedido())) primero = candidato;
            }
        }
        return java.util.Optional.ofNullable(primero);
    }

    @Override
    public synchronized java.util.Optional<IncumplimientoPedido> primerIncumplimiento(
            LocalDateTime reloj) {
        NavigableMap<LocalDateTime, Set<Long>> vencidos = ultimoVencimientoRevisado == null
                ? pedidosPorVencimiento.headMap(reloj, false)
                : pedidosPorVencimiento.subMap(ultimoVencimientoRevisado, false, reloj, false);
        LocalDateTime ultimoVencimientoDisponible = pedidosPorVencimiento.lowerKey(reloj);
        IncumplimientoPedido primero = null;
        for (var entrada : vencidos.entrySet()) {
            for (Long id : entrada.getValue()) {
                if (id == null || id <= 0) continue;
                PedidoSimulado pedido = pedidosSimulados.get(id);
                if (pedido == null || pedido.fechaLlegada.isAfter(reloj)
                        || (pedido.fechaArribo != null
                            && !pedido.fechaArribo.isAfter(pedido.fechaLimite()))) continue;
                IncumplimientoPedido candidato = new IncumplimientoPedido(
                        pedido.id, pedido.fechaLimite().plusNanos(1));
                if (primero == null || candidato.instante().isBefore(primero.instante())
                        || (candidato.instante().equals(primero.instante())
                            && candidato.idPedido() < primero.idPedido())) primero = candidato;
            }
        }
        ultimoVencimientoRevisado = ultimoVencimientoDisponible;
        return java.util.Optional.ofNullable(primero);
    }

    @Override
    public void guardarColapso(long idSimulacion, IncumplimientoPedido incumplimiento) {
        try (Connection cn = fuente.getConnection();
             PreparedStatement ps = cn.prepareStatement("""
                     INSERT INTO simulacion_colapso (id_simulacion,id_pedido,instante)
                     VALUES(?,?,?)
                     ON DUPLICATE KEY UPDATE id_pedido=VALUES(id_pedido),instante=VALUES(instante)
                     """)) {
            ps.setLong(1, idSimulacion);
            ps.setLong(2, incumplimiento.idPedido());
            ps.setTimestamp(3, Timestamp.valueOf(incumplimiento.instante()));
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo registrar el colapso logístico", e);
        }
    }

    private void archivarFracciones(Connection cn, long idSimulacion) throws SQLException {
        try (PreparedStatement ps = cn.prepareStatement("""
                INSERT INTO simulacion_fraccion
                  (id_simulacion,id_pedido,id_fraccion,cantidad_qq,id_vehiculo,
                   estado,fecha_arribo,fecha_entrega)
                VALUES(?,?,?,?,?,?,?,?)
                ON DUPLICATE KEY UPDATE estado=VALUES(estado),
                  id_vehiculo=VALUES(id_vehiculo),fecha_arribo=VALUES(fecha_arribo),
                  fecha_entrega=VALUES(fecha_entrega)
                """)) {
            for (FraccionPedido fraccion : fracciones.values()) {
                ps.setLong(1, idSimulacion);
                ps.setLong(2, fraccion.idPedido);
                ps.setLong(3, fraccion.id);
                ps.setInt(4, fraccion.cantidad);
                ps.setString(5, fraccion.idVehiculo);
                ps.setString(6, fraccion.estado.name());
                ps.setTimestamp(7, fraccion.fechaArribo == null ? null
                        : Timestamp.valueOf(fraccion.fechaArribo));
                ps.setTimestamp(8, fraccion.fechaEntrega == null ? null
                        : Timestamp.valueOf(fraccion.fechaEntrega));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    private void cambiarEstadoPedido(long id, String estado, LocalDateTime entrega) {
        try (Connection cn = fuente.getConnection();
             PreparedStatement ps = cn.prepareStatement("""
                     UPDATE pedido SET estado=?,fecha_entrega_real=COALESCE(?,fecha_entrega_real)
                     WHERE id_pedido=?
                     """)) {
            ps.setString(1, estado);
            ps.setTimestamp(2, entrega == null ? null : Timestamp.valueOf(entrega));
            ps.setLong(3, id);
            if (ps.executeUpdate() != 1) {
                throw new IllegalStateException("Pedido operativo no encontrado: " + id);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo actualizar el pedido " + id, e);
        }
    }

    @Override
    public void actualizarPosiciones(Map<String, PuntoSimulacion> posiciones) {
        if (posiciones == null || posiciones.isEmpty()) {
            return;
        }
        try (Connection cn = fuente.getConnection();
             PreparedStatement ps = cn.prepareStatement("""
                     UPDATE vehiculo
                     SET posicion_x = ?,
                         posicion_y = ?
                     WHERE id_vehiculo = ?
                     """)) {
            for (var entry : posiciones.entrySet()) {
                ps.setInt(1, entry.getValue().x());
                ps.setInt(2, entry.getValue().y());
                ps.setString(3, entry.getKey());
                ps.addBatch();
            }
            ps.executeBatch();
            synchronized (this) { vehiculosSnapshotCache = null; }
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudieron actualizar posiciones", e);
        }
    }

    @Override
    public void actualizarEstadoVehiculo(String idVehiculo, String estado) {
        try (Connection cn = fuente.getConnection();
             PreparedStatement ps = cn.prepareStatement("""
                     UPDATE vehiculo
                     SET estado = ?
                     WHERE id_vehiculo = ?
                     """)) {
            ps.setString(1, estado);
            ps.setString(2, idVehiculo);
            if (ps.executeUpdate() == 0) {
                throw new IllegalArgumentException("Vehículo inexistente: " + idVehiculo);
            }
            synchronized (this) { vehiculosSnapshotCache = null; }
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo actualizar el vehículo", e);
        }
    }

    @Override
    public boolean consumirStock(String idAlmacen, int cantidad) {
        if (cantidad <= 0) {
            return true;
        }

        try (Connection cn = fuente.getConnection()) {
            cn.setAutoCommit(false);
            try {
                Integer capacidad;
                try (PreparedStatement ps = cn.prepareStatement("""
                        SELECT capacidad_maxima
                        FROM almacen
                        WHERE id_almacen = ?
                        FOR UPDATE
                        """)) {
                    ps.setString(1, idAlmacen);
                    try (ResultSet rs = ps.executeQuery()) {
                        if (!rs.next()) {
                            throw new IllegalArgumentException("Almacén inexistente: " + idAlmacen);
                        }
                        capacidad = (Integer) rs.getObject(1);
                    }
                }

                if (capacidad == null) {
                    cn.commit();
                    return true;
                }

                try (PreparedStatement ps = cn.prepareStatement("""
                        UPDATE almacen
                        SET stock_actual = stock_actual - ?
                        WHERE id_almacen = ?
                          AND stock_actual >= ?
                        """)) {
                    ps.setInt(1, cantidad);
                    ps.setString(2, idAlmacen);
                    ps.setInt(3, cantidad);
                    boolean consumido = ps.executeUpdate() == 1;
                    cn.commit();
                    if (consumido) invalidarCacheAlmacenes();
                    return consumido;
                }
            } catch (RuntimeException | SQLException e) {
                cn.rollback();
                if (e instanceof RuntimeException runtime) {
                    throw runtime;
                }
                throw new IllegalStateException("No se pudo consumir stock", e);
            }
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo consumir stock", e);
        }
    }

    @Override
    public void devolverStock(String idAlmacen, int cantidad) {
        if (cantidad <= 0) {
            return;
        }
        try (Connection cn = fuente.getConnection();
             PreparedStatement ps = cn.prepareStatement("""
                     UPDATE almacen
                     SET stock_actual = LEAST(capacidad_maxima, stock_actual + ?)
                     WHERE id_almacen = ?
                       AND capacidad_maxima IS NOT NULL
                     """)) {
            ps.setInt(1, cantidad);
            ps.setString(2, idAlmacen);
            int actualizados = ps.executeUpdate();
            if (actualizados > 0) invalidarCacheAlmacenes();
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo devolver stock", e);
        }
    }

    @Override
    public synchronized void recargarAlmacenesSiCorresponde(
            LocalDateTime desde,
            LocalDateTime hasta) {
        if (desde == null || hasta == null || !hasta.isAfter(desde)) return;

        if (horariosRecarga == null) {
            Map<String, LocalTime> horarios = new HashMap<>();
            try (Connection cn = fuente.getConnection();
                 PreparedStatement ps = cn.prepareStatement("""
                         SELECT id_almacen, hora_recarga
                         FROM almacen
                         WHERE tipo = 'INTERMEDIO' AND hora_recarga IS NOT NULL
                         """);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    Time hora = rs.getTime("hora_recarga");
                    if (hora != null) horarios.put(rs.getString("id_almacen"), hora.toLocalTime());
                }
                horariosRecarga = Map.copyOf(horarios);
            } catch (SQLException e) {
                throw new IllegalStateException("No se pudieron consultar los horarios de recarga", e);
            }
        }

        List<String> recargar = new ArrayList<>();
        for (var horario : horariosRecarga.entrySet()) {
            if (cruzaHora(desde, hasta, horario.getValue())) recargar.add(horario.getKey());
        }
        if (recargar.isEmpty()) return;

        try (Connection cn = fuente.getConnection();
             PreparedStatement update = cn.prepareStatement("""
                     UPDATE almacen
                     SET stock_actual = capacidad_maxima
                     WHERE id_almacen = ?
                     """)) {
            for (String id : recargar) {
                update.setString(1, id);
                update.addBatch();
            }
            update.executeBatch();
            invalidarCacheAlmacenes();
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudo recargar almacenes", e);
        }
    }

    @Override
    public synchronized ResumenPedidosSimulacion resumirPedidos(
            LocalDateTime inicio,
            LocalDateTime fin,
            LocalDateTime reloj) {

        if (resumenCache != null && resumenCache.inicio().equals(inicio)
                && resumenCache.fin().equals(fin)
                && !reloj.isBefore(resumenCache.reloj())
                && (resumenCache.proximoVencimiento() == null
                    || !reloj.isAfter(resumenCache.proximoVencimiento())))
            return resumenCache.valor();

        int total = 0;
        int futuros = 0;
        int pendientes = 0;
        int enRuta = 0;
        int reasignados = 0;
        int retrasados = 0;
        int entregados = 0;
        int retrasadosSinEntregar = 0;
        int retrasadosEntregados = 0;
        int retrasadosEnRuta = 0;
        int arribadosEnPlazo = 0;
        int sinArriboVigentes = 0;

        for (PedidoSimulado pedido : pedidosSimulados.values()) {
            if (pedido.id < 0 || pedido.fechaLlegada.isBefore(inicio)
                    || !pedido.fechaLlegada.isBefore(fin)) {
                continue;
            }
            total++;
            if (pedido.fechaLlegada.isAfter(reloj)) {
                futuros++;
                continue;
            }

            // El estado físico y el SLA son dos indicadores distintos.
            // Un pedido entregado tarde suma tanto en ENTREGADOS como en
            // FUERA DE PLAZO: no vuelve a figurar como pendiente de reparto.
            boolean fueraDePlazo = (pedido.fechaArribo != null
                    && pedido.fechaArribo.isAfter(pedido.fechaLimite()))
                    || (pedido.fechaLimite().isBefore(reloj)
                    && (pedido.fechaArribo == null
                    || pedido.fechaArribo.isAfter(pedido.fechaLimite())));
            if (pedido.fechaArribo != null && !pedido.fechaArribo.isAfter(pedido.fechaLimite())) arribadosEnPlazo++;
            else if (pedido.fechaArribo == null && !pedido.fechaLimite().isBefore(reloj)) sinArriboVigentes++;
            boolean entregado = pedido.estado == EstadoPedido.ENTREGADO;
            boolean enTraslado = pedido.estado == EstadoPedido.EN_RUTA
                    || pedido.fracciones.stream()
                            .anyMatch(f -> f.estado == EstadoPedido.EN_RUTA);

            if (entregado) entregados++;
            else switch (pedido.estado) {
                case PENDIENTE, RETRASADO -> {
                    if (enTraslado) enRuta++;
                    else pendientes++;
                }
                case EN_RUTA -> enRuta++;
                case REASIGNADO -> reasignados++;
                case ENTREGADO -> { /* ya contabilizado */ }
            }

            if (fueraDePlazo) {
                retrasados++;
                if (entregado) retrasadosEntregados++;
                else {
                    retrasadosSinEntregar++;
                    if (enTraslado) retrasadosEnRuta++;
                }
            }
        }

        var resumen = new ResumenPedidosSimulacion(
                total, futuros, pendientes, enRuta, reasignados,
                retrasados, entregados, retrasadosSinEntregar,
                retrasadosEntregados, retrasadosEnRuta, arribadosEnPlazo, sinArriboVigentes);
        // El resumen solo cambia por una mutación de estado/arribo/llegada o al
        // cruzar un vencimiento. Reutilizarlo entre snapshots evita escanear todo
        // el histórico de la corrida dos veces por segundo.
        LocalDateTime proximoVencimiento = pedidosPorVencimiento.ceilingKey(reloj);
        resumenCache = new ResumenCache(inicio, fin, reloj, proximoVencimiento, resumen);
        return resumen;
    }

    private List<Almacen> leerAlmacenes(Connection cn, int ancho, int alto) throws SQLException {
        List<Almacen> salida = new ArrayList<>();
        try (PreparedStatement ps = cn.prepareStatement("""
                SELECT id_almacen, ubicacion_x, ubicacion_y, capacidad_maxima, stock_actual
                FROM almacen
                ORDER BY id_almacen
                """);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Integer capacidad = (Integer) rs.getObject("capacidad_maxima");
                Integer stock = (Integer) rs.getObject("stock_actual");
                if (capacidad != null && (capacidad <= 0 || stock == null || stock < 0 || stock > capacidad)) {
                    throw new IllegalArgumentException("Stock/capacidad inválidos en " + rs.getString("id_almacen"));
                }
                salida.add(new Almacen(
                        rs.getString("id_almacen"),
                        nodo(rs.getInt("ubicacion_x"), rs.getInt("ubicacion_y"), ancho, alto),
                        capacidad,
                        stock));
            }
        }
        long centrales = salida.stream().filter(a -> a.getCapacidadMaxima() == null).count();
        if (centrales != 1) {
            throw new IllegalArgumentException("Se requiere exactamente un almacén central");
        }
        return List.copyOf(salida);
    }

    private List<Vehiculo> leerVehiculos(Connection cn, int ancho, int alto) throws SQLException {
        List<Vehiculo> salida = new ArrayList<>();
        try (PreparedStatement ps = cn.prepareStatement("""
                SELECT id_vehiculo, capacidad_paquetes, velocidad_kmh, costo_por_km,
                       estado, posicion_x, posicion_y
                FROM vehiculo
                ORDER BY id_vehiculo
                """);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                Vehiculo v = new Vehiculo(
                        rs.getString("id_vehiculo"),
                        rs.getInt("capacidad_paquetes"),
                        rs.getDouble("velocidad_kmh"),
                        rs.getDouble("costo_por_km"),
                        nodo(rs.getInt("posicion_x"), rs.getInt("posicion_y"), ancho, alto));
                v.setDisponible("DISPONIBLE".equals(rs.getString("estado")));
                salida.add(v);
            }
        }
        if (salida.isEmpty()) {
            throw new IllegalArgumentException("Flota vacía");
        }
        return List.copyOf(salida);
    }

    private synchronized List<Pedido> leerPedidosSimuladosPlanificables(
            LocalDateTime reloj,
            LocalDateTime finVentana,
            int ancho,
            int alto,
            int capacidadMaxima,
            int capacidadDisponible,
            List<Vehiculo> vehiculos,
            boolean consolidarCargaOperativa) {
        List<Pedido> salida = new ArrayList<>();
        // Recorre únicamente pedidos candidatos al planificador, no todos los
        // pedidos históricos ya entregados o comprometidos en rutas.
        for (Long idPedido : idsPedidosPlanificables) {
            PedidoSimulado pedido = pedidosSimulados.get(idPedido);
            if (pedido == null) continue;
            if (pedido.id < 0 || pedido.fechaLlegada.isAfter(reloj)
                    || !pedido.fechaLlegada.isBefore(finVentana)) {
                continue;
            }
            int capacidadParte = capacidadDisponible > 0 ? capacidadDisponible : capacidadMaxima;
            int capacidadMinima = vehiculos == null ? capacidadParte : vehiculos.stream()
                    .mapToInt(Vehiculo::getCapacidadPaquetes).filter(c -> c > 0).min()
                    .orElse(capacidadParte);
            if (consolidarCargaOperativa) {
                // En operación diaria, los fragmentos pendientes deben poder ser
                // transportados por cualquiera de las unidades que hoy están libres.
                // Usar la capacidad MÁXIMA disponible deja fragmentos de 8 paquetes
                // cuando solo hay motos de 8 y bicicletas de 4: las bicicletas quedan
                // excluidas aunque tengan espacio. Se fragmenta al menor tamaño de
                // vehículo realmente disponible; el constructor puede agrupar varios
                // fragmentos en motos/autos y así conserva su capacidad superior.
                int capacidadMinimaDisponible = vehiculos == null ? 0 : vehiculos.stream()
                        .filter(Vehiculo::isDisponible)
                        .mapToInt(Vehiculo::getCapacidadPaquetes)
                        .filter(c -> c > 0)
                        .min().orElse(0);
                if (capacidadMinimaDisponible > 0) {
                    capacidadParte = capacidadMinimaDisponible;
                    capacidadMinima = capacidadMinimaDisponible;
                } else {
                    // Si no hay unidades libres, no se inventa una capacidad futura.
                    // Se conserva una fragmentación compatible con la flota; al volver
                    // a existir unidades libres, las fracciones pendientes se adaptan.
                    capacidadParte = capacidadMaxima;
                    capacidadMinima = capacidadMaxima;
                }
            }
            if (capacidadParte <= 0) throw new IllegalStateException("No hay capacidad de carga válida");
            if (pedido.fracciones.isEmpty() && pendienteParaPlanificar(pedido.estado)
                    && pedido.fechaArribo == null && pedido.cantidad > capacidadParte) {
                if (consolidarCargaOperativa) {
                    crearFraccionesConsolidadas(pedido, pedido.cantidad, capacidadParte,
                            capacidadMinima, pedido.estado);
                } else {
                    crearFraccionesPendientes(pedido, pedido.cantidad, capacidadParte, pedido.estado);
                }
            } else if (!pedido.fracciones.isEmpty()) {
                for (FraccionPedido f : new ArrayList<>(pedido.fracciones)) {
                    if (pendienteParaPlanificar(f.estado) && f.fechaArribo == null
                            && f.idVehiculo == null && f.cantidad > capacidadParte) {
                        pedido.fracciones.remove(f); fracciones.remove(f.id);
                        if (consolidarCargaOperativa) {
                            crearFraccionesConsolidadas(pedido, f.cantidad, capacidadParte,
                                    capacidadMinima, f.estado);
                        } else {
                            crearFraccionesPendientes(pedido, f.cantidad, capacidadParte, f.estado);
                        }
                    }
                }
            }
            if (pedido.fracciones.isEmpty()) {
                if (pendienteParaPlanificar(pedido.estado)) salida.add(pedido.aPedido(ancho, alto));
            } else {
                for (FraccionPedido fraccion : pedido.fracciones) {
                    if (pendienteParaPlanificar(fraccion.estado)) {
                        salida.add(new Pedido(fraccion.id, pedido.cliente, fraccion.cantidad,
                                pedido.prioridad, nodo(pedido.x, pedido.y, ancho, alto),
                                pedido.fechaLlegada, pedido.horasLimite));
                    }
                }
            }
        }
        salida.sort(Comparator.comparing(Pedido::getFechaLimite)
                .thenComparing(Pedido::getIdPedido));
        return List.copyOf(salida);
    }


    /**
     * Fragmenta la demanda pendiente en unidades compatibles con la menor capacidad
     * disponible en el ciclo actual. Los vehículos mayores pueden consolidar varias
     * unidades en una misma ruta; los menores no quedan excluidos por recibir un
     * fragmento mayor que su capacidad.
     */
    private void crearFraccionesConsolidadas(PedidoSimulado pedido, int cantidad,
                                              int capacidadPrincipal, int capacidadMinima,
                                              EstadoPedido estado) {
        int restante = cantidad;
        while (restante > 0) {
            int unidades = restante >= capacidadPrincipal
                    ? capacidadPrincipal
                    : Math.min(restante, Math.max(1, capacidadMinima));
            FraccionPedido f = new FraccionPedido(siguienteFraccion--, pedido.id, unidades);
            f.estado = estado;
            pedido.fracciones.add(f);
            fracciones.put(f.id, f);
            restante -= unidades;
        }
        actualizarIndicePlanificable(pedido);
        resumenCache = null;
    }

    private void crearFraccionesPendientes(PedidoSimulado pedido, int cantidad,
                                           int capacidad, EstadoPedido estado) {
        for (int restante=cantidad; restante>0;) {
            int unidades=Math.min(restante,capacidad);
            FraccionPedido f=new FraccionPedido(siguienteFraccion--,pedido.id,unidades);
            f.estado=estado;
            pedido.fracciones.add(f); fracciones.put(f.id,f);
            restante-=unidades;
        }
        actualizarIndicePlanificable(pedido);
        resumenCache = null;
    }

    private static boolean pendienteParaPlanificar(EstadoPedido estado) {
        return estado == EstadoPedido.PENDIENTE || estado == EstadoPedido.REASIGNADO
                || estado == EstadoPedido.RETRASADO;
    }

    private void sincronizarPedidoAgrupado(PedidoSimulado pedido) {
        if (pedido.fracciones.isEmpty()) return;
        boolean todasEntregadas = pedido.fracciones.stream()
                .allMatch(f -> f.estado == EstadoPedido.ENTREGADO);
        EstadoPedido nuevo;
        if (todasEntregadas) nuevo = EstadoPedido.ENTREGADO;
        else if (pedido.fracciones.stream().anyMatch(f -> f.estado == EstadoPedido.RETRASADO))
            nuevo = EstadoPedido.RETRASADO;
        else if (pedido.fracciones.stream().anyMatch(f -> f.estado == EstadoPedido.EN_RUTA))
            nuevo = EstadoPedido.EN_RUTA;
        else if (pedido.fracciones.stream().anyMatch(f -> f.estado == EstadoPedido.REASIGNADO))
            nuevo = EstadoPedido.REASIGNADO;
        else nuevo = EstadoPedido.PENDIENTE;

        LocalDateTime ultimaEntrega = todasEntregadas ? pedido.fracciones.stream()
                .map(f -> f.fechaEntrega).max(LocalDateTime::compareTo).orElseThrow() : null;
        if (pedido.estado != nuevo || ultimaEntrega != null) {
            cambiarEstadoPedido(pedido.id, nuevo.name(), ultimaEntrega);
            pedido.estado = nuevo;
            if (ultimaEntrega != null) pedido.fechaEntregaReal = ultimaEntrega;
        }
        actualizarIndicePlanificable(pedido);
        resumenCache = null;
    }

    /**
     * Carga el histórico persistido y lo deja únicamente como fuente estadística.
     * Los pedidos de la simulación se mantienen separados, en memoria.
     */
    private void inicializarModeloDemanda(
            Connection cn,
            ConfiguracionSimulacion configuracion) throws SQLException {

        Map<LocalDate, Integer> demandaPorFecha = new TreeMap<>();
        Map<LocalDate, Long> paquetesPorFecha = new TreeMap<>();
        Set<java.time.YearMonth> periodosCargados = new HashSet<>();

        // Cada corrida comienza con un estado de demanda limpio. La ausencia de
        // históricos no debe impedir iniciar: en ese caso no se genera demanda
        // automática y la operación recibe pedidos manuales o por archivo.
        pedidosSimulados.clear();
        pedidosPorLlegada.clear();
        pedidosPorVencimiento.clear();
        idsPedidosPlanificables.clear();
        resumenCache = null;
        vehiculosSnapshotCache = null;
        ultimoVencimientoMarcado = null;
        ultimoVencimientoRevisado = null;
        fracciones.clear();
        siguienteFraccion = -1L;
        turnoAsignado = null;
        configuracionDemanda = configuracion;
        ultimoDiaGenerado = null;
        inicioCacheBloquePlantillas = null;
        cachePlantillasBloque = Map.of();
        modeloColapso = null;

        // Los históricos son opcionales en Operación día a día: si existen, se
        // conservan como fuente de demanda; si no existen, la operación inicia
        // vacía y los pedidos ingresan mediante registro manual o archivo.

        // Registra los meses importados para reconocer también los días que tuvieron
        // cero ventas. No se exige que el mes de inicio esté cargado: si falta,
        // se utilizará la fecha histórica temporalmente más cercana.
        try (PreparedStatement ps = cn.prepareStatement(
                "SELECT anio, mes FROM carga_pedidos_escenario WHERE escenario=? ORDER BY anio,mes")) {
            ps.setString(1, configuracion.escenario().name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    java.time.YearMonth periodo = java.time.YearMonth.of(rs.getInt("anio"), rs.getInt("mes"));
                    periodosCargados.add(periodo);
                    for (int dia = 1; dia <= periodo.lengthOfMonth(); dia++) {
                        LocalDate fecha = periodo.atDay(dia);
                        demandaPorFecha.put(fecha, 0);
                        paquetesPorFecha.put(fecha, 0L);
                    }
                }
            }
        }

        // No se exige un registro de periodo: también se aceptan escenarios sin
        // archivos históricos. Si existen pedidos históricos, la agregación SQL
        // inferior los recuperará directamente.

        // Una sola agregación SQL produce como máximo una fila por día (unos pocos
        // miles para cinco años), en lugar de cargar los cientos de miles de pedidos.
        try (PreparedStatement ps = cn.prepareStatement("""
                SELECT DATE(fecha_llegada) AS fecha,
                       COUNT(*) AS total_pedidos,
                       COALESCE(SUM(cantidad_qq), 0) AS total_unidades
                FROM pedido_historico_escenario
                WHERE escenario=?
                GROUP BY DATE(fecha_llegada)
                ORDER BY DATE(fecha_llegada)
                """)) {
            ps.setString(1, configuracion.escenario().name());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDate fecha = rs.getDate("fecha").toLocalDate();
                    demandaPorFecha.put(fecha, rs.getInt("total_pedidos"));
                    paquetesPorFecha.put(fecha, rs.getLong("total_unidades"));
                }
            }
        }

        List<LocalDate> fechasConDemanda = demandaPorFecha.entrySet().stream()
                .filter(e -> e.getValue() != null && e.getValue() > 0)
                .map(Map.Entry::getKey)
                .sorted()
                .toList();
        demandaHistoricaPorFecha = Map.copyOf(demandaPorFecha);
        paquetesHistoricosPorFecha = Map.copyOf(paquetesPorFecha);
        fechasHistoricasConDemanda = List.copyOf(fechasConDemanda);

        if (fechasHistoricasConDemanda.isEmpty()) {
            if (configuracion.escenario() == EscenarioSimulacion.OPERACION_DIARIA) {
                LOG.info("Operación día a día inicia sin pedidos históricos; se podrán registrar pedidos durante la operación.");
                return;
            }
            throw new IllegalArgumentException(
                    "No existen pedidos históricos para este escenario. Cargue al menos un archivo de ventas en sus Datos del caso");
        }
    }

    /**
     * Devuelve la fecha histórica exacta cuando tiene pedidos. Si no hay ventas
     * para esa fecha, busca la observación activa más próxima en el pasado o en
     * el futuro, priorizando el mismo día de la semana.
     */
    private LocalDate seleccionarFechaHistoricaCompatible(LocalDate fecha) {
        if (demandaHistoricaPorFecha.getOrDefault(fecha, 0) > 0) {
            return fecha;
        }

        if (fechasHistoricasConDemanda.isEmpty()) {
            throw new IllegalStateException("No existen fechas históricas con demanda");
        }

        List<LocalDate> mismoDiaSemana = fechasHistoricasConDemanda.stream()
                .filter(f -> f.getDayOfWeek() == fecha.getDayOfWeek())
                .toList();
        List<LocalDate> candidatas = mismoDiaSemana.isEmpty()
                ? fechasHistoricasConDemanda : mismoDiaSemana;

        return candidatas.stream()
                .min(Comparator
                        .comparingLong((LocalDate f) -> Math.abs(ChronoUnit.DAYS.between(fecha, f)))
                        // En caso de empate exacto, prioriza la observación futura,
                        // por ser la más reciente respecto de la fecha solicitada.
                        .thenComparing(Comparator.reverseOrder()))
                .orElseThrow(() -> new IllegalStateException(
                        "No existen fechas históricas compatibles para " + fecha));
    }

    /**
     * Recorta las plantillas únicamente cuando el horizonte configurado comienza
     * o termina a mitad de una jornada. Si la ejecución se detiene manualmente
     * antes del horizonte, el reloj virtual publica solo los pedidos cuya llegada
     * ya ocurrió; no se debe recortar por anticipado el resto de ese día.
     */
    private List<PlantillaHistorica> filtrarPlantillasPorIntervalo(
            List<PlantillaHistorica> plantillas, LocalDate fechaSimulada) {
        if (plantillas.isEmpty() || configuracionDemanda == null) return List.of();

        LocalDateTime inicioDia = fechaSimulada.atStartOfDay();
        LocalDateTime finDia = fechaSimulada.plusDays(1).atStartOfDay();
        LocalDateTime inicio = configuracionDemanda.fechaHoraInicio().isAfter(inicioDia)
                ? configuracionDemanda.fechaHoraInicio() : inicioDia;
        LocalDateTime fin = configuracionDemanda.fechaHoraFin().isBefore(finDia)
                ? configuracionDemanda.fechaHoraFin() : finDia;

        if (!inicio.isBefore(fin)) return List.of();
        if (inicio.equals(inicioDia) && fin.equals(finDia)) return plantillas;

        LocalTime horaInicio = inicio.toLocalTime();
        boolean terminaAlDiaSiguiente = fin.toLocalDate().isAfter(fechaSimulada);
        LocalTime horaFin = fin.toLocalTime();

        return plantillas.stream()
                .filter(p -> !p.horaLlegada().isBefore(horaInicio))
                .filter(p -> terminaAlDiaSiguiente || p.horaLlegada().isBefore(horaFin))
                .toList();
    }

    private List<PlantillaHistorica> cargarPlantillasFecha(LocalDate fecha) {
        return cargarPlantillasRango(fecha, fecha.plusDays(1)).getOrDefault(fecha, List.of());
    }

    private List<PlantillaHistorica> cargarPlantillasBloque(LocalDate fecha, int posicionEnSemana) {
        LocalDate inicioBloque = fecha.minusDays(posicionEnSemana);
        if (!inicioBloque.equals(inicioCacheBloquePlantillas)) {
            cachePlantillasBloque = cargarPlantillasRango(inicioBloque, inicioBloque.plusDays(7));
            inicioCacheBloquePlantillas = inicioBloque;
        }
        return cachePlantillasBloque.getOrDefault(fecha, List.of());
    }

    private Map<LocalDate, List<PlantillaHistorica>> cargarPlantillasRango(
            LocalDate desde, LocalDate hasta) {
        Map<LocalDate, List<PlantillaHistorica>> porFecha = new LinkedHashMap<>();
        if (configuracionDemanda == null) return Map.of();

        try (Connection cn = fuente.getConnection();
             PreparedStatement ps = cn.prepareStatement("""
                     SELECT cantidad_qq, prioridad, horas_limite, fecha_llegada,
                            ubicacion_x, ubicacion_y
                     FROM pedido_historico_escenario
                     WHERE escenario=? AND fecha_llegada>=? AND fecha_llegada<?
                     ORDER BY fecha_llegada, id_historico
                     """)) {
            ps.setString(1, configuracionDemanda.escenario().name());
            ps.setTimestamp(2, Timestamp.valueOf(desde.atStartOfDay()));
            ps.setTimestamp(3, Timestamp.valueOf(hasta.atStartOfDay()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    LocalDateTime llegada = rs.getTimestamp("fecha_llegada").toLocalDateTime();
                    PlantillaHistorica plantilla = new PlantillaHistorica(
                            rs.getInt("cantidad_qq"),
                            TipoPrioridad.valueOf(rs.getString("prioridad")),
                            rs.getInt("horas_limite"),
                            llegada.toLocalTime(),
                            rs.getInt("ubicacion_x"),
                            rs.getInt("ubicacion_y"));
                    porFecha.computeIfAbsent(llegada.toLocalDate(), ignorado -> new ArrayList<>())
                            .add(plantilla);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("No se pudieron consultar las plantillas históricas del " + desde, e);
        }

        Map<LocalDate, List<PlantillaHistorica>> salida = new LinkedHashMap<>();
        porFecha.forEach((fecha, pedidos) -> salida.put(fecha, List.copyOf(pedidos)));
        return Map.copyOf(salida);
    }

    /** Calibración analítica inicial usando la flota ya aplicada del escenario. */
    private void prepararModeloColapso(Connection cn) throws SQLException {
        if (configuracionDemanda.escenario() != EscenarioSimulacion.COLAPSO_LOGISTICO) return;
        if (fechasHistoricasConDemanda.isEmpty()) {
            modeloColapso = null;
            LOG.info("El escenario de colapso inicia sin históricos; no generará demanda sintética automática.");
            return;
        }
        List<int[]> almacenes = new ArrayList<>();
        try (var ps = cn.prepareStatement("SELECT ubicacion_x,ubicacion_y FROM almacen");
             var rs = ps.executeQuery()) {
            while (rs.next()) almacenes.add(new int[]{rs.getInt(1), rs.getInt(2)});
        }
        if (almacenes.isEmpty()) throw new IllegalStateException("Se requieren almacenes para estimar la capacidad");
        long totalPedidos = 0L;
        long totalUnidades = 0L;
        double distanciaPonderada = 0.0;
        try (var ps = cn.prepareStatement("""
                SELECT ubicacion_x, ubicacion_y, COUNT(*) AS pedidos,
                       COALESCE(SUM(cantidad_qq), 0) AS unidades
                FROM pedido_historico_escenario
                WHERE escenario=?
                GROUP BY ubicacion_x, ubicacion_y
                """)) {
            ps.setString(1, configuracionDemanda.escenario().name());
            try (var rs = ps.executeQuery()) {
                while (rs.next()) {
                    int x = rs.getInt("ubicacion_x");
                    int y = rs.getInt("ubicacion_y");
                    long pedidos = rs.getLong("pedidos");
                    long unidades = rs.getLong("unidades");
                    double distancia = Double.POSITIVE_INFINITY;
                    for (int[] almacen : almacenes) {
                        distancia = Math.min(distancia,
                                Math.abs(x - almacen[0]) + Math.abs(y - almacen[1]));
                    }
                    totalPedidos += pedidos;
                    totalUnidades += unidades;
                    distanciaPonderada += distancia * pedidos;
                }
            }
        }
        if (totalPedidos == 0L) {
            throw new IllegalStateException("El histórico no contiene pedidos para estimar la capacidad");
        }
        double distanciaMedia = distanciaPonderada / totalPedidos;
        double cantidadMedia = (double) totalUnidades / totalPedidos;
        // Aproximación de viajes de ida y vuelta con una hora por atención.
        // No representa al GA, bloqueos, mantenimiento, SLA ni rutas multi-entrega.
        // Solo orienta la intensidad inicial; nunca decide cuándo hubo colapso.
        double capacidadDiaria = 0;
        double horasEfectivas = pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa.horasEfectivas(
                configuracionDemanda.fechaInicio().atStartOfDay(),
                configuracionDemanda.fechaInicio().plusDays(1).atStartOfDay());
        try (var ps = cn.prepareStatement("SELECT capacidad_paquetes,velocidad_kmh FROM vehiculo");
             var rs = ps.executeQuery()) {
            while (rs.next()) {
                int capacidad = rs.getInt(1);
                double velocidad = rs.getDouble(2);
                if (capacidad <= 0 || !Double.isFinite(velocidad) || velocidad <= 0) {
                    throw new IllegalStateException("La flota contiene capacidad o velocidad inválida");
                }
                capacidadDiaria += horasEfectivas * Math.min(capacidad, cantidadMedia)
                        / (1 + 2 * distanciaMedia / velocidad);
            }
        }
        modeloColapso = new pe.edu.pucp.sisrap.simulacion.dominio.ModeloDemandaColapso(
                demandaHistoricaPorFecha, paquetesHistoricosPorFecha,
                configuracionDemanda.fechaInicio(), configuracionDemanda.semilla(),
                capacidadDiaria, configuracionDemanda.escenario().diasReferenciaTemporal(),
                tasaAumentoRespaldo, probabilidadAumentoRespaldo);
        LOG.info("Modelo colapso: capacidad aproximada={} qq/día, probabilidad aumento={}, "
                        + "intensidad={}, factor objetivo={}, referencia={} días / {} min reales",
                capacidadDiaria, modeloColapso.probabilidadAumento(), modeloColapso.intensidad(),
                modeloColapso.factorObjetivo(), configuracionDemanda.escenario().diasReferenciaTemporal(),
                configuracionDemanda.duracionRealObjetivo().toMinutes());
        if (!modeloColapso.objetivoAlcanzable()) {
            LOG.warn("Los aumentos históricos son demasiado infrecuentes para alcanzar la presión objetivo "
                    + "en el periodo de referencia sin saltos excesivos; la duración puede ser mayor");
        }
        if (modeloColapso.usaRespaldo()) {
            LOG.warn("El histórico no contiene aumentos semanales comparables: se utiliza el respaldo "
                            + "configurado (tasa={}, probabilidad={}), calibrado como presión de estrés",
                    tasaAumentoRespaldo, probabilidadAumentoRespaldo);
        }
        if (!modeloColapso.usaBloquesCompletos()) {
            LOG.warn("Sin bloques históricos completos de siete días; se remuestrean días compatibles disponibles");
        }
    }

    private synchronized void limpiarDemandaSimulada() {
        pedidosSimulados.clear();
        pedidosPorLlegada.clear();
        pedidosPorVencimiento.clear();
        ultimoVencimientoMarcado = null;
        ultimoVencimientoRevisado = null;
        fracciones.clear();
        siguienteFraccion = -1L;
        configuracionDemanda = null;
        ultimoDiaGenerado = null;
        demandaHistoricaPorFecha = Map.of();
        paquetesHistoricosPorFecha = Map.of();
        fechasHistoricasConDemanda = List.of();
        inicioCacheBloquePlantillas = null;
        cachePlantillasBloque = Map.of();
        modeloColapso = null;
        dimensionesCache = null;
        almacenesCache = null;
        invalidarCacheOperativo();
        horariosRecarga = null;
    }

    /** Genera, de forma determinista, los días que el reloj ya alcanzó. */
    private synchronized void asegurarDemandaGeneradaHasta(LocalDate fechaObjetivo) {
        if (configuracionDemanda == null || fechaObjetivo == null
                || fechasHistoricasConDemanda.isEmpty()) {
            return;
        }

        LocalDate inicio = configuracionDemanda.fechaInicio();
        LocalDate ultimoPermitido = configuracionDemanda.fechaHoraFin()
                .minusNanos(1).toLocalDate();

        if (fechaObjetivo.isBefore(inicio)) {
            return;
        }

        LocalDate limite = fechaObjetivo.isAfter(ultimoPermitido)
                ? ultimoPermitido
                : fechaObjetivo;

        LocalDate siguiente = ultimoDiaGenerado == null
                ? inicio
                : ultimoDiaGenerado.plusDays(1);

        while (!siguiente.isAfter(limite)) {
            generarDiaSimulado(siguiente);
            ultimoDiaGenerado = siguiente;
            siguiente = siguiente.plusDays(1);
        }
    }

    /**
     * El histórico sirve EXCLUSIVAMENTE para aprender el comportamiento.
     * Para una fecha cargada se utilizan sus propias ventas; si no existe una
     * observación exacta, se utiliza el día disponible más cercano en el pasado
     * o en el futuro, priorizando el mismo día de semana. Cada plantilla se usa
     * una sola vez en operación normal, conservando el volumen de unidades y la
     * distribución horaria y geográfica de la observación seleccionada.
     */
    private void generarDiaSimulado(LocalDate fecha) {
        if (fechasHistoricasConDemanda.isEmpty()) {
            // Sin históricos, la corrida permanece vacía hasta que se registren
            // pedidos operativos manualmente o mediante carga por archivo.
            return;
        }
        long indiceDia = ChronoUnit.DAYS.between(
                configuracionDemanda.fechaInicio(), fecha);
        Random random = new Random(
                mezclarSemilla(configuracionDemanda.semilla(), fecha.toEpochDay()));

        int cantidadObjetivo;
        LocalDate fechaMuestra;
        List<PlantillaHistorica> candidatas;
        pe.edu.pucp.sisrap.simulacion.dominio.ModeloDemandaColapso.Dia diaColapso = null;

        if (configuracionDemanda.escenario()
                == EscenarioSimulacion.COLAPSO_LOGISTICO) {
            if (modeloColapso == null) {
                throw new IllegalStateException("El modelo histórico de colapso no está preparado");
            }
            diaColapso = modeloColapso.dia(Math.toIntExact(indiceDia));
            cantidadObjetivo = diaColapso.pedidos();
            fechaMuestra = diaColapso.fechaHistorica();
            if (cantidadObjetivo >= BLOQUE_IDS_SINTETICOS) {
                throw new IllegalStateException("La demanda supera el límite de identificadores diarios de la simulación");
            }
            candidatas = modeloColapso.usaBloquesCompletos()
                    ? cargarPlantillasBloque(fechaMuestra, (int) (indiceDia % 7))
                    : cargarPlantillasFecha(fechaMuestra);
            LOG.info("Colapso día {}: fecha histórica={}, pedidos objetivo={}, presión={}",
                    indiceDia + 1, fechaMuestra, cantidadObjetivo, diaColapso.factorPresion());
        } else {
            // Para días observados se usa su volumen real. Para fechas sin dato
            // exacto se toma el día histórico disponible más cercano, en pasado
            // o futuro, priorizando el mismo día de semana.
            fechaMuestra = seleccionarFechaHistoricaCompatible(fecha);
            if (!fechaMuestra.equals(fecha)) {
                long distancia = Math.abs(ChronoUnit.DAYS.between(fecha, fechaMuestra));
                LOG.info("No hay pedidos observados para {}; se utiliza la fecha histórica más cercana {} ({} días de diferencia)",
                        fecha, fechaMuestra, distancia);
            }
            candidatas = cargarPlantillasFecha(fechaMuestra);
            cantidadObjetivo = candidatas.size();
        }

        // En ambos modelos se compara el mismo tramo horario del día histórico
        // con el tramo que realmente ejecutará la simulación.
        candidatas = filtrarPlantillasPorIntervalo(candidatas, fecha);

        if (diaColapso == null) {
            // No se aplica variación aleatoria al conteo diario: cada plantilla
            // histórica representa un pedido y conserva su cantidad original.
            // Así el total de unidades no queda por debajo del perfil observado
            // por una segunda aleatorización del número de pedidos.
            cantidadObjetivo = candidatas.size();
        }

        if (candidatas.isEmpty() || cantidadObjetivo <= 0) {
            LOG.info("Demanda del día {} basada en {}: 0 pedidos en el intervalo simulado",
                    fecha, fechaMuestra);
            return;
        }

        if (diaColapso != null && cantidadObjetivo >= BLOQUE_IDS_SINTETICOS) {
            throw new IllegalStateException("La demanda supera el límite de identificadores diarios de la simulación");
        }

        long unidadesObjetivoHistorico = candidatas.stream()
                .mapToLong(PlantillaHistorica::cantidad)
                .sum();
        LOG.info("Demanda día {} basada en {}: {} pedidos, {} unidades, intervalo {} a {}",
                fecha, fechaMuestra, cantidadObjetivo, unidadesObjetivoHistorico,
                configuracionDemanda.fechaHoraInicio().isAfter(fecha.atStartOfDay())
                        && configuracionDemanda.fechaHoraInicio().toLocalDate().equals(fecha)
                        ? configuracionDemanda.fechaHoraInicio().toLocalTime() : LocalTime.MIDNIGHT,
                configuracionDemanda.fechaHoraFin().toLocalDate().equals(fecha)
                        ? configuracionDemanda.fechaHoraFin().toLocalTime() : LocalTime.MAX);

        for (int i = 0; i < cantidadObjetivo; i++) {
            // En operación diaria se utiliza cada observación una sola vez. En
            // colapso se conserva el bloque histórico y solo se remuestrea cuando
            // la presión exige más pedidos que los observados.
            PlantillaHistorica muestra = diaColapso == null
                    ? candidatas.get(i)
                    : i < candidatas.size() ? candidatas.get(i)
                    : candidatas.get(random.nextInt(candidatas.size()));

            LocalDateTime llegada = fecha.atTime(muestra.horaLlegada());
            if (llegada.isBefore(configuracionDemanda.fechaHoraInicio())
                    || !llegada.isBefore(configuracionDemanda.fechaHoraFin())) continue;

            long idTemporal = -Math.addExact(
                    Math.multiplyExact(indiceDia + 1L, BLOQUE_IDS_SINTETICOS),
                    i + 1L);
            String clienteNuevo = "SIM-" + (indiceDia + 1L) + "-" + (i + 1L);
            PedidoSimulado nuevo = new PedidoSimulado(
                    idTemporal, clienteNuevo, muestra.cantidad(),
                    muestra.prioridad(), muestra.horasLimite(),
                    llegada, muestra.x(), muestra.y());
            pedidosSimulados.put(idTemporal, nuevo);
            indexarPedido(nuevo);
        }
    }

    private static long mezclarSemilla(long semilla, long valor) {
        long z = semilla ^ (valor + 0x9E3779B97F4A7C15L);
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    private record PlantillaHistorica(
            int cantidad,
            TipoPrioridad prioridad,
            int horasLimite,
            LocalTime horaLlegada,
            int x,
            int y
    ) {
    }

    private static final class PedidoSimulado {
        private long id;
        private final String cliente;
        private final int cantidad;
        private final TipoPrioridad prioridad;
        private final int horasLimite;
        private final LocalDateTime fechaLlegada;
        private final int x;
        private final int y;
        private EstadoPedido estado = EstadoPedido.PENDIENTE;
        private LocalDateTime fechaEntregaReal;
        private LocalDateTime fechaArribo;
        private final List<FraccionPedido> fracciones = new ArrayList<>();

        private PedidoSimulado(
                long id,
                String cliente,
                int cantidad,
                TipoPrioridad prioridad,
                int horasLimite,
                LocalDateTime fechaLlegada,
                int x,
                int y
        ) {
            this.id = id;
            this.cliente = cliente;
            this.cantidad = cantidad;
            this.prioridad = prioridad;
            this.horasLimite = horasLimite;
            this.fechaLlegada = fechaLlegada;
            this.x = x;
            this.y = y;
        }

        private LocalDateTime fechaLimite() {
            return fechaLlegada.plusHours(horasLimite);
        }

        private Pedido aPedido(int ancho, int alto) {
            return new Pedido(
                    id,
                    cliente,
                    cantidad,
                    prioridad,
                    nodo(x, y, ancho, alto),
                    fechaLlegada,
                    horasLimite
            );
        }
    }

    private static final class FraccionPedido {
        private final long id;
        private final long idPedido;
        private final int cantidad;
        private EstadoPedido estado = EstadoPedido.PENDIENTE;
        private String idVehiculo;
        private LocalDateTime fechaArribo;
        private LocalDateTime fechaEntrega;

        private FraccionPedido(long id, long idPedido, int cantidad) {
            this.id = id;
            this.idPedido = idPedido;
            this.cantidad = cantidad;
        }
    }

    private Set<String> leerNodosBloqueados(Connection cn, LocalDateTime reloj) throws SQLException {
        Map<Long, List<Nodo>> porBloqueo = new LinkedHashMap<>();
        try (PreparedStatement ps = cn.prepareStatement("""
                SELECT b.id_incidencia, bn.orden, bn.x, bn.y
                FROM incidencia i
                JOIN bloqueo b ON b.id_incidencia = i.id_incidencia
                JOIN bloqueo_nodo bn ON bn.id_incidencia = b.id_incidencia
                WHERE i.activa = TRUE
                  AND b.fecha_inicio <= ?
                  AND b.fecha_fin > ?
                ORDER BY b.id_incidencia, bn.orden
                """)) {
            Timestamp t = Timestamp.valueOf(reloj);
            ps.setTimestamp(1, t);
            ps.setTimestamp(2, t);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    porBloqueo
                            .computeIfAbsent(rs.getLong("id_incidencia"), k -> new ArrayList<>())
                            .add(new Nodo(rs.getInt("x"), rs.getInt("y")));
                }
            }
        }

        Set<String> salida = new HashSet<>();
        for (List<Nodo> vertices : porBloqueo.values()) {
            salida.addAll(pe.edu.pucp.sisrap.planificador.dominio.modelo.BloqueosReticula.cerrarTramos(vertices));
        }
        return Set.copyOf(salida);
    }

    private void finalizarAveriasConRetornoCumplido(
            Connection cn,
            LocalDateTime reloj) throws SQLException {

        try (PreparedStatement ps = cn.prepareStatement("""
                UPDATE incidencia i
                JOIN averia a ON a.id_incidencia = i.id_incidencia
                SET i.activa = FALSE
                WHERE i.activa = TRUE
                  AND i.fecha_ocurrencia <= ?
                  AND a.hora_retorno_estimada IS NOT NULL
                  AND a.hora_retorno_estimada <= ?
                """)) {

            Timestamp t = Timestamp.valueOf(reloj);
            ps.setTimestamp(1, t);
            ps.setTimestamp(2, t);
            ps.executeUpdate();
        }
    }

    private Map<String, PuntoSimulacion> leerAveriasActivas(
            Connection cn,
            LocalDateTime reloj) throws SQLException {

        int[] central = leerCentral(cn);
        Map<String, PuntoSimulacion> salida = new HashMap<>();
        try (PreparedStatement ps = cn.prepareStatement("""
                SELECT a.id_vehiculo, a.ubicacion_x, a.ubicacion_y,
                       a.tipo_averia, i.fecha_ocurrencia
                FROM incidencia i
                JOIN averia a ON a.id_incidencia = i.id_incidencia
                WHERE i.activa = TRUE
                  AND i.fecha_ocurrencia <= ?
                  AND (a.hora_retorno_estimada IS NULL OR a.hora_retorno_estimada > ?)
                ORDER BY i.fecha_ocurrencia DESC
                """)) {
            Timestamp t = Timestamp.valueOf(reloj);
            ps.setTimestamp(1, t);
            ps.setTimestamp(2, t);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    TipoAveria tipo = TipoAveria.valueOf(rs.getString("tipo_averia"));
                    LocalDateTime ocurrencia = rs.getTimestamp("fecha_ocurrencia")
                            .toLocalDateTime();
                    boolean trasladoCentral = tipo != TipoAveria.TIPO1_MENOR
                            && !reloj.isBefore(ocurrencia.plusMinutes(Math.round(parametrosAverias.horasAntesTrasladoCentral() * 60)));
                    int x = trasladoCentral ? central[0] : rs.getInt("ubicacion_x");
                    int y = trasladoCentral ? central[1] : rs.getInt("ubicacion_y");
                    salida.putIfAbsent(rs.getString("id_vehiculo"),
                            new PuntoSimulacion(x, y));
                }
            }
        }
        return salida;
    }

    private Set<String> leerMantenimientosActivos(
            Connection cn,
            LocalDateTime reloj) throws SQLException {

        Set<String> salida = new HashSet<>();
        try (PreparedStatement ps = cn.prepareStatement("""
                SELECT id_vehiculo
                FROM mantenimiento_vehiculo
                WHERE activo = TRUE
                  AND fecha_inicio <= ?
                  AND fecha_fin > ?
                """)) {
            Timestamp t = Timestamp.valueOf(reloj);
            ps.setTimestamp(1, t);
            ps.setTimestamp(2, t);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    salida.add(rs.getString("id_vehiculo"));
                }
            }
        }
        return salida;
    }

    private Map<String, VehiculoPersistido> leerVehiculosPersistidos(Connection cn) throws SQLException {
        Map<String, VehiculoPersistido> salida = new HashMap<>();
        try (PreparedStatement ps = cn.prepareStatement("""
                SELECT id_vehiculo, estado, posicion_x, posicion_y
                FROM vehiculo
                ORDER BY id_vehiculo
                """);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                VehiculoPersistido v = new VehiculoPersistido(
                        rs.getString("id_vehiculo"),
                        rs.getString("estado"),
                        rs.getInt("posicion_x"),
                        rs.getInt("posicion_y"));
                salida.put(v.idVehiculo(), v);
            }
        }
        return salida;
    }

    private int[] leerDimensiones(Connection cn) throws SQLException {
        try (PreparedStatement ps = cn.prepareStatement("""
                SELECT ancho_km, alto_km
                FROM ciudad
                ORDER BY id_ciudad
                """);
             ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
                throw new IllegalArgumentException("Falta ciudad");
            }
            int ancho = rs.getInt("ancho_km");
            int alto = rs.getInt("alto_km");
            if (rs.next()) {
                throw new IllegalArgumentException("El sistema requiere una sola ciudad");
            }
            return new int[]{ancho, alto};
        }
    }

    private int[] leerCentral(Connection cn) throws SQLException {
        try (PreparedStatement ps = cn.prepareStatement("""
                SELECT ubicacion_x, ubicacion_y
                FROM almacen
                WHERE tipo = 'CENTRAL'
                ORDER BY id_almacen
                """);
             ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
                throw new IllegalArgumentException("Falta almacén central");
            }
            int x = rs.getInt(1);
            int y = rs.getInt(2);
            if (rs.next()) {
                throw new IllegalArgumentException("Debe existir un único almacén central");
            }
            return new int[]{x, y};
        }
    }

    private static Nodo nodo(int x, int y, int ancho, int alto) {
        if (x < 0 || x > ancho || y < 0 || y > alto) {
            throw new IllegalArgumentException("Coordenada fuera de ciudad: " + x + "," + y);
        }
        return new Nodo(x, y);
    }

    private static String clave(Nodo nodo) {
        return nodo.getX() + "," + nodo.getY();
    }


    private static boolean cruzaHora(
            LocalDateTime desde,
            LocalDateTime hasta,
            LocalTime hora) {

        LocalDate dia = desde.toLocalDate();
        LocalDate fin = hasta.toLocalDate();

        while (!dia.isAfter(fin)) {
            LocalDateTime instante = dia.atTime(hora);
            if (instante.isAfter(desde) && !instante.isAfter(hasta)) {
                return true;
            }
            dia = dia.plusDays(1);
        }
        return false;
    }
}
