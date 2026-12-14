package pe.edu.pucp.sisrap.simulacion.aplicacion;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.Optional;
import java.util.function.Function;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import pe.edu.pucp.sisrap.almacen.dominio.Almacen;
import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario;
import pe.edu.pucp.sisrap.configuracionoperativa.infraestructura.JdbcConfiguracionEscenario.ParametrosAverias;
import pe.edu.pucp.sisrap.control.aplicacion.GestionarControlSimulacion;
import pe.edu.pucp.sisrap.geografia.dominio.Nodo;
import pe.edu.pucp.sisrap.flota.dominio.AveriaVehiculo;
import pe.edu.pucp.sisrap.flota.dominio.TipoAveria;
import pe.edu.pucp.sisrap.flota.dominio.Vehiculo;
import pe.edu.pucp.sisrap.parametros.dominio.ParametrosAlgoritmo;
import pe.edu.pucp.sisrap.parametros.dominio.Configuracion;
import pe.edu.pucp.sisrap.pedido.dominio.Pedido;
import pe.edu.pucp.sisrap.planificador.dominio.algoritmo.AlgoritmoGenetico;
import pe.edu.pucp.sisrap.planificador.dominio.construccion.ConstructorVoraz;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ContextoPlanificacion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Ruta;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.JornadaOperativa;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.Solucion;
import pe.edu.pucp.sisrap.planificador.dominio.modelo.ValidadorSla;
import pe.edu.pucp.sisrap.planificador.dominio.objetivo.FuncionObjetivo;
import pe.edu.pucp.sisrap.simulacion.dominio.ConfiguracionSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.ContextoOperativo;
import pe.edu.pucp.sisrap.simulacion.dominio.VistaEnvios;
import pe.edu.pucp.sisrap.simulacion.dominio.EstadoSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.EscenarioSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.PuntoSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.RepositorioSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.RecorridoVehiculo;
import pe.edu.pucp.sisrap.simulacion.dominio.DiagnosticoPlanificacion;
import pe.edu.pucp.sisrap.simulacion.dominio.SnapshotSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.LoteMovimientosVehiculo;
import pe.edu.pucp.sisrap.simulacion.dominio.LoteRutasProgramadas;
import pe.edu.pucp.sisrap.simulacion.dominio.VehiculoPersistido;
import pe.edu.pucp.sisrap.simulacion.dominio.VehiculoSnapshot;
import pe.edu.pucp.sisrap.simulacion.infraestructura.SseSimulacion;
import pe.edu.pucp.sisrap.simulacion.infraestructura.ColaPersistenciaRecorridos;

@Service
public class MotorSimulacion {

    private static final Logger LOG = LoggerFactory.getLogger(MotorSimulacion.class);

    private static final long NANO_SEGUNDO = 1_000_000_000L;
    private static final double NANOS_POR_HORA = 3_600_000_000_000.0;
    private static final String ALGORITMO_OPERATIVO = "GENETICO";
    private static final int INTERVALO_PLANIFICACION_MIN = 5;
    /** Supervisión de SLA de asignaciones activas, en tiempo simulado. */
    private static final int INTERVALO_SUPERVISION_SLA_MIN = 1;
    /** Si quedan pedidos elegibles sin asignar, se vuelve a intentar antes del ciclo normal. */
    private static final int INTERVALO_REINTENTO_PENDIENTES_MIN = 2;
    /** Umbral de riesgo para activar prevención antes del incumplimiento. */
    private static final double MARGEN_ALERTA_SLA_HORAS = ValidadorSla.MARGEN_PREVENTIVO_HORAS;
    /** Límite de grupos activos que admite la búsqueda local de reordenamiento. */
    private static final int MAX_CANDIDATOS_REOPTIMIZACION_RUTA = 60;
    private static final long PRESUPUESTO_BASE_PLANIFICACION_MS = 200L;
    private static final long PRESUPUESTO_MAX_PLANIFICACION_MS = 800L;
    /** Cinco días de demanda más el SLA máximo de 36 h para liquidar pedidos ya generados. */
    private static final long HORAS_LIQUIDACION_CINCO_DIAS = 36L;
    private static final int MAX_PEDIDOS_ANTICIPADOS = 60;
    private static final long CONSULTA_ENVIOS_RECIENTE_NS = TimeUnit.SECONDS.toNanos(30);

    private final RepositorioSimulacion repositorio;
    private final GestionarControlSimulacion control;
    private final SseSimulacion sse;
    private final ColaPersistenciaRecorridos colaPersistenciaRecorridos;
    private final JdbcConfiguracionEscenario configuracionesEscenario;
    private ParametrosAverias parametrosAverias = ParametrosAverias.predeterminados();
    private final String perfil;
    private final long tickMs;

    private final ScheduledExecutorService ejecutor =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread t = new Thread(r, "sisrap-motor-simulacion");
                t.setDaemon(true);
                return t;
            });

    private final Map<String, PlanUnidad> planes = new LinkedHashMap<>();
    private final List<LoteMovimientosVehiculo.Movimiento> movimientosPendientesPublicacion =
            new ArrayList<>(256);
    private final Map<String, Long> secuenciasVisuales = new HashMap<>();
    /** Revision monotónica de las instrucciones de ruta enviadas por vehículo. */
    private final Map<String, Long> revisionesRutasVisuales = new HashMap<>();
    /** Última instrucción pendiente de publicar por vehículo (coalescida por clave). */
    private final Map<String, LoteRutasProgramadas.RutaProgramada> rutasVisualesPendientes = new LinkedHashMap<>();
    private final Map<String, PuntoSimulacion> posicionesPersistidas = new HashMap<>();
    private final Map<String, CargaAveriada> cargasAveriadas = new LinkedHashMap<>();
    /**
     * Incidencias activas por vehículo. No depende de cargasAveriadas:
     * una unidad puede averiarse sin llevar pedidos a bordo.
     */
    private Map<String, AveriaVehiculo> averiasActivasSnapshot = Map.of();
    private final List<EntregaEnCliente> entregasEnCliente = new ArrayList<>();
    private final AcumuladorIndicadores indicadores = new AcumuladorIndicadores();
    private final RegistroEnvios envios = new RegistroEnvios();
    private static final int MAX_LOTE_RECORRIDO = 500;
    private static final long REINTENTO_RECORRIDO_NS = TimeUnit.SECONDS.toNanos(5);
    private static final long LOG_RECORRIDO_NS = TimeUnit.MINUTES.toNanos(1);
    private static final long INTERVALO_PUNTO_ESTACIONARIO_MIN = 10;
    private final List<RecorridoVehiculo.Registro> registrosRecorrido = new ArrayList<>();
    private final Map<String, RecorridoVehiculo.Punto> ultimosPuntos = new HashMap<>();
    private long nanoUltimoArchivoRecorrido;
    private long nanoProximoReintentoRecorrido;
    private long nanoUltimoLogErrorRecorrido;
    private String advertenciaRecorrido;

    private volatile SnapshotSimulacion snapshotActual;
    private volatile VistaEnvios vistaEnvios;
    private volatile long nanoUltimaConsultaEnvios;
    private long nanoUltimaVistaEnvios;
    private EstadoSimulacion estado = EstadoSimulacion.DETENIDA;
    private ConfiguracionSimulacion configuracion;
    private Long idSimulacion;
    private LocalDateTime reloj;
    private Set<String> bloqueados = Set.of();
    private List<pe.edu.pucp.sisrap.experimentacion.dominio.Bloqueo> calendarioBloqueos = List.of();
    private long firmaCalendarioBloqueos = 0xcbf29ce484222325L;
    private long deudaVirtualNanos;
    private int publicadosUltimoCiclo;
    private final Map<Long,String> ultimoDiagnosticoRiesgo = new HashMap<>();
    private final Map<String, CacheDisponibilidadRiesgo> cacheDisponibilidadesRiesgo = new HashMap<>();

    private long nanoInicioReal;
    private long nanoUltimoTick;
    private long nanoUltimaPlanificacion;
    private long nanoUltimaPersistencia;
    private long nanoUltimaPublicacion;
    /** Cambia con cada operación forzada para refrescar catálogos en los clientes. */
    private long revisionOperativa;
    private long contadorPlanificaciones;
    private LocalDateTime proximaPlanificacionVirtual;
    private LocalDateTime proximaRevisionSlaVirtual;
    private final Map<String, String> ultimoEstadoSupervisorSla = new HashMap<>();
    private final Map<String, LocalDateTime> ultimaReoptimizacionSla = new HashMap<>();
    private boolean liquidacionIniciada;
    private String mensajeEstado;
    private boolean primerIncumplimientoRegistrado;
    private LocalDate fechaDemandaAnticipada;
    private LocalDateTime turnoAnticipado;
    private Map<String, Integer> ordenAnticipado = Map.of();
    private Map<String, String> vehiculoAnticipado = Map.of();
    private String firmaUltimaPlanificacion;
    private Map<String, VehiculoPersistido> estadosVehiculosCache = Map.of();
    private LocalDateTime turnoUltimaSincronizacion;
    /** Próxima muestra de vehículos estacionarios: no se recorre toda la flota en cada evento. */
    private LocalDateTime proximoRegistroEstadoEstacionario;

    // Diagnóstico de rendimiento temporal, acumulado por ventanas de 10 segundos reales.
    private long nanoUltimoDiagnosticoRitmo;
    private LocalDateTime relojUltimoDiagnosticoRitmo;
    private long pasosDiagnosticoRitmo;
    private long ticksDiagnosticoRitmo;
    private long tiempoAvancesDiagnosticoNs;
    private long tiempoPlanificacionDiagnosticoNs;
    private long tiempoSnapshotDiagnosticoNs;
    private long tiempoTickDiagnosticoNs;
    private long tiempoPlanesDiagnosticoNs;
    private long tiempoEntregasDiagnosticoNs;
    private long tiempoRepositorioDiagnosticoNs;
    private long tiempoPersistenciaDiagnosticoNs;
    private long tiempoSeleccionEventoDiagnosticoNs;

    /**
     * Relación interna entre tiempo simulado y tiempo real.
     *
     * <p>No es configurable ni se expone al frontend.</p>
     */
    private double factorTemporalInterno = 1.0;

    public MotorSimulacion(
            RepositorioSimulacion repositorio,
            GestionarControlSimulacion control,
            SseSimulacion sse,
            ColaPersistenciaRecorridos colaPersistenciaRecorridos,
            JdbcConfiguracionEscenario configuracionesEscenario,
            @Value("${sisrap.simulacion.perfil:BASE}") String perfil,
            @Value("${sisrap.simulacion.tick-ms:250}") long tickMs) {

        this.repositorio = repositorio;
        this.control = control;
        this.sse = sse;
        this.colaPersistenciaRecorridos = colaPersistenciaRecorridos;
        this.configuracionesEscenario = configuracionesEscenario;
        this.perfil = perfil == null || perfil.isBlank() ? "BASE" : perfil.trim();
        if (tickMs < 100 || tickMs > 2000) {
            throw new IllegalArgumentException("sisrap.simulacion.tick-ms debe estar entre 100 y 2000 ms");
        }
        this.tickMs = tickMs;
        this.snapshotActual = SnapshotSimulacion.detenida(ALGORITMO_OPERATIVO, this.perfil);
    }

    @PostConstruct
    void iniciarRelojInterno() {
        ejecutor.scheduleAtFixedRate(
                this::tickSeguro,
                tickMs,
                tickMs,
                TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void cerrar() {
        ejecutor.shutdownNow();
    }

    public synchronized SnapshotSimulacion iniciar(ConfiguracionSimulacion nuevaConfiguracion) {
        if (estado == EstadoSimulacion.EJECUTANDO || estado == EstadoSimulacion.PAUSADA) {
            throw new ConflictoSimulacionException("Ya existe una simulación activa");
        }

        parametrosAverias = configuracionesEscenario.consultar(nuevaConfiguracion.escenario()).parametrosAverias();
        repositorio.prepararEjecucion(nuevaConfiguracion);
        repositorio.activarIncidenciasProgramadas(nuevaConfiguracion.fechaHoraInicio());
        repositorio.sincronizarDisponibilidad(nuevaConfiguracion.fechaHoraInicio());

        long id = repositorio.crearEjecucion(
                nuevaConfiguracion,
                ALGORITMO_OPERATIVO,
                perfil);

        planes.clear();
        cacheDisponibilidadesRiesgo.clear();
        envios.reiniciar();
        vistaEnvios = null;
        secuenciasVisuales.clear();
        revisionesRutasVisuales.clear();
        rutasVisualesPendientes.clear();
        movimientosPendientesPublicacion.clear();
        posicionesPersistidas.clear();
        cargasAveriadas.clear();
        entregasEnCliente.clear();
        registrosRecorrido.clear();
        ultimosPuntos.clear();
        configuracion = nuevaConfiguracion;
        idSimulacion = id;
        revisionOperativa = 0L;
        reloj = nuevaConfiguracion.fechaHoraInicio();
        averiasActivasSnapshot = Map.copyOf(repositorio.cargarAveriasActivas(reloj));
        indicadores.iniciar(reloj, repositorio.cargarPerfilesFlota());
        bloqueados = repositorio.cargarNodosBloqueados(reloj);
        estado = EstadoSimulacion.EJECUTANDO;

        factorTemporalInterno =
                nuevaConfiguracion.factorTemporalInterno();

        mensajeEstado =
                "Simulación iniciada: "
                        + nuevaConfiguracion.escenario().name()
                        + " (duración real objetivo ~"
                        + nuevaConfiguracion
                                .duracionRealObjetivo()
                                .toMinutes()
                        + " min)";

        long ahora = System.nanoTime();
        nanoInicioReal = ahora;
        nanoUltimoTick = ahora;
        nanoUltimaPlanificacion = 0L;
        nanoUltimaPersistencia = 0L;
        nanoUltimaPublicacion = 0L;
        contadorPlanificaciones = 0L;
        primerIncumplimientoRegistrado = false;
        deudaVirtualNanos = 0; publicadosUltimoCiclo = 0; ultimoDiagnosticoRiesgo.clear();
        proximaPlanificacionVirtual = reloj;
        proximaRevisionSlaVirtual = reloj.plusMinutes(INTERVALO_SUPERVISION_SLA_MIN);
        ultimoEstadoSupervisorSla.clear();
        ultimaReoptimizacionSla.clear();
        liquidacionIniciada = false;
        fechaDemandaAnticipada = null;
        turnoAnticipado = null;
        ordenAnticipado = Map.of();
        vehiculoAnticipado = Map.of();
        firmaUltimaPlanificacion = null;
        actualizarCalendarioBloqueos(repositorio.cargarCalendarioBloqueos(reloj, reloj.plusHours(48)));
        nanoUltimoArchivoRecorrido = System.nanoTime();
        nanoProximoReintentoRecorrido = 0L;
        nanoUltimoLogErrorRecorrido = 0L;
        advertenciaRecorrido = null;
        registrosRecorrido.clear();
        ultimosPuntos.clear();
        repositorio.publicarPedidosHasta(reloj);
        estadosVehiculosCache = repositorio.sincronizarYCargarDisponibilidad(reloj);
        turnoUltimaSincronizacion = JornadaOperativa.inicioTurno(reloj);
        proximoRegistroEstadoEstacionario = reloj.plusMinutes(INTERVALO_PUNTO_ESTACIONARIO_MIN);
        nanoUltimoDiagnosticoRitmo = System.nanoTime();
        relojUltimoDiagnosticoRitmo = reloj;
        pasosDiagnosticoRitmo = 0L;
        ticksDiagnosticoRitmo = 0L;
        tiempoAvancesDiagnosticoNs = 0L;
        tiempoPlanificacionDiagnosticoNs = 0L;
        tiempoSnapshotDiagnosticoNs = 0L;
        tiempoTickDiagnosticoNs = 0L;
        tiempoPlanesDiagnosticoNs = 0L;
        tiempoEntregasDiagnosticoNs = 0L;
        tiempoRepositorioDiagnosticoNs = 0L;
        tiempoPersistenciaDiagnosticoNs = 0L;
        tiempoSeleccionEventoDiagnosticoNs = 0L;
        intentarPlanificar();
        if (proximaPlanificacionVirtual == null || !proximaPlanificacionVirtual.isAfter(reloj)) {
            proximaPlanificacionVirtual = reloj.plusMinutes(INTERVALO_PLANIFICACION_MIN);
        }
        nanoUltimoTick = System.nanoTime();
        registrarEstadoRecorrido("INICIO");
        vaciarRecorridos();

        publicarSnapshot(true);
        return snapshotActual;
    }

    public synchronized SnapshotSimulacion pausar() {
        exigirEstado(EstadoSimulacion.EJECUTANDO, "La simulación no está ejecutándose");
        estado = EstadoSimulacion.PAUSADA;
        vaciarRecorridos();
        mensajeEstado = "Simulación pausada";
        repositorio.actualizarEjecucion(
                idSimulacion,
                estado,
                reloj);
        publicarSnapshot(true);
        return snapshotActual;
    }

    public synchronized SnapshotSimulacion reanudar() {
        exigirEstado(EstadoSimulacion.PAUSADA, "La simulación no está pausada");
        estado = EstadoSimulacion.EJECUTANDO;
        nanoUltimoTick = System.nanoTime();
        mensajeEstado = "Simulación reanudada";
        repositorio.actualizarEjecucion(
                idSimulacion,
                estado,
                reloj);
        publicarSnapshot(true);
        return snapshotActual;
    }

    public synchronized SnapshotSimulacion detener() {
        if (estado != EstadoSimulacion.EJECUTANDO && estado != EstadoSimulacion.PAUSADA) {
            throw new ConflictoSimulacionException("No existe una simulación activa");
        }
        finalizar(false, "Simulación detenida por el controlador");
        return snapshotActual;
    }

    public SnapshotSimulacion estadoActual() {
        return snapshotActual;
    }

    /** Calcula la fecha de retorno conforme a los parámetros del escenario activo. */
    public synchronized LocalDateTime calcularRetornoAveria(TipoAveria tipo, LocalDateTime ocurrencia) {
        if (tipo == null || ocurrencia == null) {
            throw new IllegalArgumentException("El tipo y la fecha de ocurrencia de la avería son obligatorios");
        }
        return switch (tipo) {
            case TIPO1_MENOR -> ocurrencia.plusSeconds(Math.round(parametrosAverias.horasTipo1() * 3600));
            case TIPO2_INTERMEDIA -> JornadaOperativa.finTurno(ocurrencia)
                    .plusMinutes(Math.round(parametrosAverias.horasDespuesFinTurnoTipo2() * 60));
            case TIPO3_MAYOR -> {
                LocalDateTime plazo = ocurrencia.plusDays(parametrosAverias.diasTipo3());
                LocalDateTime retorno = plazo.toLocalDate().atTime(LocalTime.parse(parametrosAverias.horaRetornoTipo3()));
                if (retorno.isBefore(plazo)) retorno = retorno.plusDays(1);
                yield retorno;
            }
        };
    }

    /**
     * Envíos de la corrida actual o de la última terminada. Mientras alguien
     * los consulte, la vista se renueva al publicar el estado: así la lectura
     * no espera a que termine un ciclo de planificación.
     */
    public VistaEnvios consultarEnvios() {
        nanoUltimaConsultaEnvios = System.nanoTime();
        VistaEnvios vista = vistaEnvios;
        if (vista != null) return vista;
        synchronized (this) {
            if (vistaEnvios == null) vistaEnvios = construirVistaEnvios();
            return vistaEnvios;
        }
    }

    /** Registra la avería bajo el mismo bloqueo del motor que avanza el reloj. */
    public synchronized AveriaVehiculo registrarAveriaVehiculo(
            String idVehiculo, Function<LocalDateTime, AveriaVehiculo> guardarAveria) {
        if (estado != EstadoSimulacion.EJECUTANDO && estado != EstadoSimulacion.PAUSADA) {
            throw new IllegalArgumentException("Debe existir una simulación activa");
        }
        PlanUnidad plan = planes.get(idVehiculo);
        if (plan != null) {
            repositorio.actualizarPosiciones(Map.of(idVehiculo,
                    new PuntoSimulacion(plan.posicion.getX(), plan.posicion.getY())));
        }
        AveriaVehiculo averia = guardarAveria.apply(reloj);
        if (plan != null) {
            // Conservar el evento de recorrido antes de sincronizar la flota.
            // La sincronización interrumpirá el plan usando la avería recién
            // persistida y su tipo real (sin depender de las cachés anteriores).
            registrarEventoRecorrido(plan, "AVERIA");
        }
        programarPlanificacionInmediata();
        mensajeEstado = "Avería " + averia.tipoAveria()
                + " en " + idVehiculo + ": revisión de pedidos a bordo";

        // La avería se guarda desde JdbcVehiculos, mientras el motor conserva
        // cachés propias de eventos y snapshots. Invalidarlas y sincronizar aquí
        // garantiza que el primer snapshot publicado ya incluya EN_AVERIA y
        // el tipo correcto, también cuando el vehículo no tenía un plan activo.
        sincronizarEventosOperativos();
        return averia;
    }

    /** Aplica velocidades a las rutas activas, incluso las que cruzan cambios de turno. */
    public synchronized void aplicarVelocidadesVehiculos(Map<String, Double> velocidades) {
        if (estado != EstadoSimulacion.EJECUTANDO && estado != EstadoSimulacion.PAUSADA) {
            throw new ConflictoSimulacionException("No existe una simulación activa");
        }
        for (PlanUnidad plan : planes.values()) {
            Double nueva = velocidades.get(indicadores.tipoVehiculo(plan.idVehiculo));
            if (nueva != null && Double.compare(plan.velocidadKmh, nueva) != 0) {
                plan.creditoHoras *= plan.velocidadKmh/nueva;
                plan.velocidadKmh = nueva;
                cancelarRutaProgramada(plan);
                plan.camino.clear(); plan.salidasCamino.clear();
                registrarEventoRecorrido(plan, "VELOCIDAD");
            }
        }
        programarPlanificacionInmediata();
        mensajeEstado = "Velocidades actualizadas para la flota en esta corrida";
        publicarSnapshot(true);
    }

    public synchronized void sincronizarBloqueos() {
        if (estado != EstadoSimulacion.EJECUTANDO && estado != EstadoSimulacion.PAUSADA) {
            return;
        }

        /*
         * Los bloqueos manuales se escriben mediante JdbcBloqueos, mientras que
         * el motor lee el calendario desde JdbcSimulacion. Ambos comparten la
         * base de datos, pero JdbcSimulacion conserva una caché operativa propia.
         * Sin invalidarla aquí, el mapa muestra el bloqueo recién insertado pero
         * el planificador y el movimiento siguen usando el calendario anterior.
         */
        long firmaAnterior = firmaCalendarioBloqueos;
        repositorio.invalidarCacheOperativo();

        actualizarCalendarioBloqueos(
                repositorio.cargarCalendarioBloqueos(reloj, reloj.plusHours(48)));

        boolean cambioActivos = actualizarBloqueosActivos();
        boolean cambioCalendario = firmaAnterior != firmaCalendarioBloqueos;

        /*
         * Un bloqueo futuro o uno que se superpone con otro puede cambiar el
         * calendario sin cambiar el conjunto de nodos bloqueados en este instante.
         * La planificación pendiente debe conocer también esos cambios.
         */
        int rutasDesviadas = 0;
        if (cambioCalendario && !cambioActivos) {
            // También hay que recalcular las rutas frente a bloqueos futuros:
            // el conjunto de nodos bloqueados ahora puede no haber cambiado,
            // pero una ruta prevista puede cruzar el tramo cuando el cierre
            // entre en vigor.
            rutasDesviadas = recalcularRutasActivasPorBloqueos();
            programarPlanificacionInmediata();
        }

        mensajeEstado = cambioActivos || cambioCalendario
                ? (rutasDesviadas > 0
                    ? "Bloqueo actualizado: " + rutasDesviadas + " ruta(s) desviada(s) anticipadamente"
                    : "Bloqueos viales actualizados; rutas activas verificadas")
                : "Calendario de bloqueos actualizado";
        publicarSnapshot(true);
    }

    /**
     * Sincroniza los cambios operativos realizados por el usuario durante una corrida.
     *
     * <p>Se invoca después de resolver averías o registrar/cancelar mantenimientos.
     * Invalida los calendarios cacheados, actualiza la disponibilidad de la flota,
     * interrumpe planes incompatibles y solicita una replanificación inmediata.
     * No cambia el reloj simulado ni altera los parámetros del algoritmo.</p>
     */
    public synchronized void sincronizarEventosOperativos() {
        if (estado != EstadoSimulacion.EJECUTANDO && estado != EstadoSimulacion.PAUSADA) {
            return;
        }
        repositorio.invalidarCacheOperativo();
        estadosVehiculosCache = repositorio.sincronizarYCargarDisponibilidad(reloj);
        turnoUltimaSincronizacion = JornadaOperativa.inicioTurno(reloj);
        cancelarPlanesInterrumpidos(estadosVehiculosCache);
        actualizarCargasAveriadas(estadosVehiculosCache);
        registrarEstadoRecorrido("CAMBIO_OPERATIVO", estadosVehiculosCache);
        actualizarCalendarioBloqueos(repositorio.cargarCalendarioBloqueos(reloj, reloj.plusHours(48)));
        actualizarBloqueosActivos();
        programarPlanificacionInmediata();
        publicarSnapshot(true);
    }

    public synchronized pe.edu.pucp.sisrap.pedido.dominio.PedidoOperativo registrarPedidoManual(
            String cliente, int cantidad,
            pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad prioridad, int x, int y) {
        if (estado != EstadoSimulacion.EJECUTANDO && estado != EstadoSimulacion.PAUSADA) {
            throw new ConflictoSimulacionException("La simulación debe estar activa para registrar pedidos");
        }
        var pedido = repositorio.registrarPedidoManual(cliente, cantidad, prioridad, x, y, reloj);
        proximaPlanificacionVirtual = reloj;
        nanoUltimaPlanificacion = 0L;
        firmaUltimaPlanificacion = null;
        publicarSnapshot(true);
        return pedido;
    }

    private void tickSeguro() {
        synchronized (this) {
            try {
                tick();
            } catch (Throwable e) {
                fallar(e);
            }
        }
    }

    private void tick() {
        long inicioTickNs = System.nanoTime();
        if(estado!=EstadoSimulacion.EJECUTANDO) {
            if(estado==EstadoSimulacion.PAUSADA) publicarSnapshot(false);
            return;
        }
        long ahora=System.nanoTime();
        ticksDiagnosticoRitmo++;
        long delta=Math.max(0,ahora-nanoUltimoTick); nanoUltimoTick=ahora;
        long disponibles=Duration.between(reloj,fechaHoraFinOperativa()).toNanos();
        deudaVirtualNanos=Math.min(disponibles,Math.addExact(deudaVirtualNanos,
                Math.max(1,Math.round(delta*factorTemporalInterno))));
        if (debeIntentarPlanificar(ahora)) {
            long inicioPlanificacionNs = System.nanoTime();
            cancelarPlanesInterrumpidos(estadosVehiculosCache);
            actualizarCargasAveriadas(estadosVehiculosCache);
            intentarPlanificar();
            tiempoPlanificacionDiagnosticoNs += System.nanoTime() - inicioPlanificacionNs;
            nanoUltimaPlanificacion=ahora;
            LocalDateTime revision=reloj.plusMinutes(INTERVALO_PLANIFICACION_MIN);
            if(proximaPlanificacionVirtual==null || !proximaPlanificacionVirtual.isAfter(reloj)
                    || proximaPlanificacionVirtual.isAfter(revision)) proximaPlanificacionVirtual=revision;
        }
        int pasos=0;
        long inicioAvances = System.nanoTime();
        // Se reserva aproximadamente el 10% del intervalo del scheduler para
        // peticiones HTTP, SSE y persistencia. Antes se consumía como máximo
        // 200 ms incluso cuando el tick estaba configurado en 250 ms.
        long presupuestoTickNanos = Math.max(50_000_000L,
                Math.min(230_000_000L, TimeUnit.MILLISECONDS.toNanos(tickMs) - 20_000_000L));
        // La deuda se procesa sin saltarse eventos operativos; el presupuesto
        // se adapta al intervalo configurado para aprovechar mejor el hilo.
        while(deudaVirtualNanos>0 && estado==EstadoSimulacion.EJECUTANDO && pasos<4096
                && (pasos == 0 || System.nanoTime() - inicioAvances < presupuestoTickNanos)) {
            pasos++;
            long inicioSeleccionEventoNs = System.nanoTime();
            LocalDateTime hasta=reloj.plusNanos(deudaVirtualNanos);
            LocalDateTime evento=repositorio.proximoEvento(reloj,hasta);
            if(evento.isBefore(hasta)) hasta=evento;
            LocalDateTime finDemanda = configuracion.fechaHoraFin();
            if (finDemanda.isAfter(reloj) && finDemanda.isBefore(hasta)) hasta = finDemanda;
            LocalDateTime turno=JornadaOperativa.inicioTurno(reloj);
            for(LocalDateTime limite:List.of(JornadaOperativa.inicioRefrigerio(turno),
                    JornadaOperativa.finRefrigerio(turno), JornadaOperativa.finTurno(turno),
                    reloj.toLocalDate().atTime(23,59,59),reloj.toLocalDate().plusDays(1).atStartOfDay())) {
                if(limite.isAfter(reloj)&&limite.isBefore(hasta)) hasta=limite;
            }
            if(proximaPlanificacionVirtual!=null && proximaPlanificacionVirtual.isAfter(reloj)
                    && proximaPlanificacionVirtual.isBefore(hasta)) hasta=proximaPlanificacionVirtual;
            if(proximaRevisionSlaVirtual!=null && proximaRevisionSlaVirtual.isAfter(reloj)
                    && proximaRevisionSlaVirtual.isBefore(hasta)) hasta=proximaRevisionSlaVirtual;
            if(!JornadaOperativa.refrigerio(reloj)) {
                for(PlanUnidad p:planes.values()) {
                    double horas=p.trasvaseRestanteHoras>0 ? p.trasvaseRestanteHoras
                            : p.fase==FaseUnidad.ATENDIENDO ? p.servicioRestanteHoras
                            : p.distanciaNodoKm/p.velocidadKmh-p.creditoHoras;
                    if(horas>1e-12) {
                        LocalDateTime fin=JornadaOperativa.avanzar(reloj,horas);
                        if(fin.isAfter(reloj)&&fin.isBefore(hasta)) hasta=fin;
                    }
                }
            }
            tiempoSeleccionEventoDiagnosticoNs += System.nanoTime() - inicioSeleccionEventoNs;
            long consumido=Duration.between(reloj,hasta).toNanos();
            if(consumido<=0) throw new IllegalStateException("El próximo evento no avanza el reloj");
            avanzarHasta(hasta,ahora);
            deudaVirtualNanos-=consumido;
            if (estado == EstadoSimulacion.EJECUTANDO
                    && proximaRevisionSlaVirtual != null
                    && !reloj.isBefore(proximaRevisionSlaVirtual)) {
                do {
                    proximaRevisionSlaVirtual = proximaRevisionSlaVirtual.plusMinutes(
                            INTERVALO_SUPERVISION_SLA_MIN);
                } while (!proximaRevisionSlaVirtual.isAfter(reloj));
                supervisarSlaComprometidos();
            }
        }
        tiempoAvancesDiagnosticoNs += System.nanoTime() - inicioAvances;
        pasosDiagnosticoRitmo += pasos;
        if (estado == EstadoSimulacion.EJECUTANDO) {
            long inicioSnapshotNs = System.nanoTime();
            // Las órdenes de movimiento se publican cuando cambia una ruta,
            // no como una sucesión de coordenadas parciales cada 250 ms.
            publicarRutasProgramadasPendientes();
            publicarSnapshot(false);
            tiempoSnapshotDiagnosticoNs += System.nanoTime() - inicioSnapshotNs;
        }
        tiempoTickDiagnosticoNs += System.nanoTime() - inicioTickNs;
        registrarDiagnosticoRitmo(System.nanoTime());
    }

    /** Registra el factor temporal que realmente logra procesar el motor. */
    private void registrarDiagnosticoRitmo(long ahoraNano) {
        if (nanoUltimoDiagnosticoRitmo == 0L || relojUltimoDiagnosticoRitmo == null) {
            nanoUltimoDiagnosticoRitmo = ahoraNano;
            relojUltimoDiagnosticoRitmo = reloj;
            return;
        }
        long realNs = ahoraNano - nanoUltimoDiagnosticoRitmo;
        if (realNs < TimeUnit.SECONDS.toNanos(10)) return;

        long simuladoNs = Math.max(0L, Duration.between(relojUltimoDiagnosticoRitmo, reloj).toNanos());
        double factorEfectivo = simuladoNs / (double) realNs;
        double deudaMinutos = deudaVirtualNanos / 60_000_000_000.0;
        double realSegundos = realNs / 1_000_000_000.0;
        double tickPromedioMs = tiempoTickDiagnosticoNs / 1_000_000.0 / Math.max(1L, ticksDiagnosticoRitmo);
        LOG.info("PERFIL_RITMO simulacion={} factor_objetivo={} factor_efectivo={} "
                        + "simulados_min={} reales_s={} deuda_simulada_min={} ticks={} pasos={} "
                        + "tick_prom_ms={} avances_ms_total={} planes_ms={} entregas_ms={} "
                        + "repositorio_ms={} persistencia_ms={} seleccion_evento_ms={} "
                        + "planificacion_ms={} snapshot_ms={} flota_activa={} historial_pendiente={}",
                idSimulacion,
                String.format(java.util.Locale.ROOT, "%.2f", factorTemporalInterno),
                String.format(java.util.Locale.ROOT, "%.2f", factorEfectivo),
                String.format(java.util.Locale.ROOT, "%.2f", simuladoNs / 60_000_000_000.0),
                String.format(java.util.Locale.ROOT, "%.1f", realSegundos),
                String.format(java.util.Locale.ROOT, "%.2f", deudaMinutos),
                ticksDiagnosticoRitmo,
                pasosDiagnosticoRitmo,
                String.format(java.util.Locale.ROOT, "%.2f", tickPromedioMs),
                String.format(java.util.Locale.ROOT, "%.1f", tiempoAvancesDiagnosticoNs / 1_000_000.0),
                String.format(java.util.Locale.ROOT, "%.1f", tiempoPlanesDiagnosticoNs / 1_000_000.0),
                String.format(java.util.Locale.ROOT, "%.1f", tiempoEntregasDiagnosticoNs / 1_000_000.0),
                String.format(java.util.Locale.ROOT, "%.1f", tiempoRepositorioDiagnosticoNs / 1_000_000.0),
                String.format(java.util.Locale.ROOT, "%.1f", tiempoPersistenciaDiagnosticoNs / 1_000_000.0),
                String.format(java.util.Locale.ROOT, "%.1f", tiempoSeleccionEventoDiagnosticoNs / 1_000_000.0),
                String.format(java.util.Locale.ROOT, "%.1f", tiempoPlanificacionDiagnosticoNs / 1_000_000.0),
                String.format(java.util.Locale.ROOT, "%.1f", tiempoSnapshotDiagnosticoNs / 1_000_000.0),
                planes.size(),
                colaPersistenciaRecorridos.registrosPendientes());

        nanoUltimoDiagnosticoRitmo = ahoraNano;
        relojUltimoDiagnosticoRitmo = reloj;
        pasosDiagnosticoRitmo = 0L;
        ticksDiagnosticoRitmo = 0L;
        tiempoAvancesDiagnosticoNs = 0L;
        tiempoPlanificacionDiagnosticoNs = 0L;
        tiempoSnapshotDiagnosticoNs = 0L;
        tiempoTickDiagnosticoNs = 0L;
        tiempoPlanesDiagnosticoNs = 0L;
        tiempoEntregasDiagnosticoNs = 0L;
        tiempoRepositorioDiagnosticoNs = 0L;
        tiempoPersistenciaDiagnosticoNs = 0L;
    }

    private void avanzarHasta(LocalDateTime nuevoReloj,long ahoraNano) {
        LocalDateTime relojAnterior=reloj;
        LocalDateTime finTurno=JornadaOperativa.finTurno(relojAnterior);
        reloj=nuevoReloj;
        double deltaHoras=JornadaOperativa.horasEfectivas(relojAnterior,reloj);
        indicadores.registrarOcupacion(new LinkedHashSet<>(planes.keySet()),deltaHoras);
        long inicioPlanesNs = System.nanoTime();
        actualizarPlanes(deltaHoras);
        tiempoPlanesDiagnosticoNs += System.nanoTime() - inicioPlanesNs;

        long inicioEntregasNs = System.nanoTime();
        actualizarEntregasEnCliente(deltaHoras);
        tiempoEntregasDiagnosticoNs += System.nanoTime() - inicioEntregasNs;

        long inicioRepositorioNs = System.nanoTime();
        repositorio.recargarAlmacenesSiCorresponde(relojAnterior, reloj);
        repositorio.publicarPedidosHasta(reloj);
        boolean incidenciasActivadas = repositorio.activarIncidenciasProgramadas(reloj);
        if (incidenciasActivadas) {
            actualizarCalendarioBloqueos(repositorio.cargarCalendarioBloqueos(reloj,reloj.plusHours(48)));
            programarPlanificacionInmediata();
        }
        LocalDateTime turnoActual = JornadaOperativa.inicioTurno(reloj);
        if (incidenciasActivadas || !turnoActual.equals(turnoUltimaSincronizacion)) {
            estadosVehiculosCache = repositorio.sincronizarYCargarDisponibilidad(reloj);
            turnoUltimaSincronizacion = turnoActual;
            cancelarPlanesInterrumpidos(estadosVehiculosCache);
            actualizarCargasAveriadas(estadosVehiculosCache);
            registrarEstadoRecorrido("CAMBIO_OPERATIVO", estadosVehiculosCache);
        }
        Map<String, VehiculoPersistido> estadosVehiculos = estadosVehiculosCache;

        actualizarBloqueosActivos();

        if (!reloj.isBefore(finTurno)) relevarConductores();
        repositorio.marcarPedidosRetrasados(reloj);

        // Registrar el primer incumplimiento en los tres escenarios. Solo el
        // escenario COLAPSO_LOGISTICO finaliza por esta condición.
        if (!primerIncumplimientoRegistrado) {
            var incumplimiento = repositorio.primerIncumplimiento(reloj);
            if (incumplimiento.isPresent()) {
                var evento = incumplimiento.get();
                repositorio.guardarColapso(idSimulacion, evento);
                primerIncumplimientoRegistrado = true;
                if (configuracion.escenario() == EscenarioSimulacion.COLAPSO_LOGISTICO) {
                    finalizar(true, "Colapso logístico: pedido " + evento.idPedido()
                            + " fuera de plazo en " + evento.instante());
                    return;
                }
                mensajeEstado = "Se registró un incumplimiento del pedido "
                        + evento.idPedido() + " en " + evento.instante()
                        + ". La simulación continuará hasta completar el período.";
            }
        }
        tiempoRepositorioDiagnosticoNs += System.nanoTime() - inicioRepositorioNs;

        // El horizonte de demanda y el horizonte de observación son distintos.
        // En cinco días no se generan pedidos después de 120 h, pero se permite
        // liquidar hasta 36 h adicionales los pedidos recibidos antes del corte.
        if (configuracion.escenario() == EscenarioSimulacion.SIMULACION_CINCO_DIAS
                && !reloj.isBefore(configuracion.fechaHoraFin()) && !liquidacionIniciada) {
            liquidacionIniciada = true;
            firmaUltimaPlanificacion = null;
            proximaPlanificacionVirtual = reloj;
            mensajeEstado = "Horizonte de demanda de 120 horas alcanzado; liquidando pedidos ya generados";
            LOG.info("SLA_LIQUIDACION_INICIO corrida={} inicio={} fin_demanda={} fin_liquidacion={}",
                    idSimulacion, reloj, configuracion.fechaHoraFin(), fechaHoraFinOperativa());
        }
        if (!reloj.isBefore(fechaHoraFinOperativa())) {
            finalizar(true, "Horizonte de demanda completado y ventana máxima de liquidación alcanzada");
            return;
        }
        if (liquidacionIniciada && todosLosPedidosDeDemandaResueltos()) {
            finalizar(true, "Simulación de cinco días completada; todos los pedidos generados fueron liquidados");
            return;
        }

        if (debeIntentarPlanificar(ahoraNano)) {
            long inicioPlanificacionNs = System.nanoTime();
            intentarPlanificar();
            tiempoPlanificacionDiagnosticoNs += System.nanoTime() - inicioPlanificacionNs;
            nanoUltimaPlanificacion = ahoraNano;
            LocalDateTime revision=reloj.plusMinutes(INTERVALO_PLANIFICACION_MIN);
            if(proximaPlanificacionVirtual==null || !proximaPlanificacionVirtual.isAfter(reloj)
                    || proximaPlanificacionVirtual.isAfter(revision)) proximaPlanificacionVirtual=revision;
        }

        // Los movimientos y cambios de fase de unidades activas se registran
        // en el instante del evento. Los vehículos sin actividad se muestrean
        // cada 10 minutos; así no se recorre toda la flota en cada nodo.
        if (proximoRegistroEstadoEstacionario == null
                || !reloj.isBefore(proximoRegistroEstadoEstacionario)) {
            registrarEstadoRecorrido("ESTADO", estadosVehiculos);
            do {
                proximoRegistroEstadoEstacionario = proximoRegistroEstadoEstacionario == null
                        ? reloj.plusMinutes(INTERVALO_PUNTO_ESTACIONARIO_MIN)
                        : proximoRegistroEstadoEstacionario.plusMinutes(INTERVALO_PUNTO_ESTACIONARIO_MIN);
            } while (!proximoRegistroEstadoEstacionario.isAfter(reloj));
        }
        long inicioPersistenciaNs = System.nanoTime();
        if (registrosRecorrido.size() >= MAX_LOTE_RECORRIDO
                || ahoraNano - nanoUltimoArchivoRecorrido >= NANO_SEGUNDO) {
            vaciarRecorridos();
            nanoUltimoArchivoRecorrido = ahoraNano;
        }

        if (ahoraNano - nanoUltimaPersistencia >= NANO_SEGUNDO) {
            persistirPosiciones();
            repositorio.actualizarEjecucion(idSimulacion, estado, reloj);
            nanoUltimaPersistencia = ahoraNano;
        }
        tiempoPersistenciaDiagnosticoNs += System.nanoTime() - inicioPersistenciaNs;

    }

    /** Fin de generación de demanda más una ventana acotada para liquidar los pedidos ya generados. */
    private LocalDateTime fechaHoraFinOperativa() {
        LocalDateTime finDemanda = configuracion.fechaHoraFin();
        return configuracion.escenario() == EscenarioSimulacion.SIMULACION_CINCO_DIAS
                ? finDemanda.plusHours(HORAS_LIQUIDACION_CINCO_DIAS)
                : finDemanda;
    }

    private boolean todosLosPedidosDeDemandaResueltos() {
        var resumen = repositorio.resumirPedidos(
                configuracion.fechaHoraInicio(), configuracion.fechaHoraFin(), reloj);
        return resumen.pendientes() == 0 && resumen.enRuta() == 0
                && resumen.reasignados() == 0 && planes.isEmpty()
                && cargasAveriadas.isEmpty() && entregasEnCliente.isEmpty();
    }

    private void prepararAnticipoSiCorresponde() {
        LocalDate dia = reloj.toLocalDate();
        LocalDateTime turno = JornadaOperativa.inicioTurno(reloj);
        if (dia.equals(fechaDemandaAnticipada) && turno.equals(turnoAnticipado)) {
            return;
        }

        fechaDemandaAnticipada = dia;
        turnoAnticipado = turno;
        ordenAnticipado = Map.of();
        vehiculoAnticipado = Map.of();
        firmaUltimaPlanificacion = null;

        List<Pedido> previstos = repositorio.cargarPrevisionDiaria(dia, reloj);
        if (previstos.isEmpty()) {
            return;
        }

        LocalDateTime finTurno = JornadaOperativa.finTurno(reloj);
        List<Pedido> candidatos = previstos.stream()
                .filter(p -> !p.getFechaLlegada().isBefore(reloj))
                .filter(p -> p.getFechaLlegada().isBefore(finTurno))
                .sorted(Comparator.comparing(Pedido::getFechaLimite)
                        .thenComparing(Pedido::getIdPedido))
                .limit(MAX_PEDIDOS_ANTICIPADOS)
                .toList();
        if (candidatos.isEmpty()) {
            return;
        }

        ContextoOperativo operativo = repositorio.cargarContexto(
                perfil, reloj, fechaHoraFinOperativa());
        ContextoPlanificacion base = operativo.contexto();
        int capacidadMaxima = base.getVehiculos().stream()
                .mapToInt(v -> v.getCapacidadPaquetes()).max().orElse(0);
        List<Pedido> porPlanificar = new ArrayList<>();
        for (Pedido pedido : candidatos) {
            int restante = pedido.getCantidadQq();
            int parte = 0;
            while (restante > 0 && capacidadMaxima > 0) {
                int cantidad = Math.min(capacidadMaxima, restante);
                long identificador = pedido.getIdPedido() * 1000L - ++parte;
                porPlanificar.add(new Pedido(
                        identificador, pedido.getIdCliente(), cantidad,
                        pedido.getPrioridad(), pedido.getUbicacion(),
                        pedido.getFechaLlegada(), pedido.getHorasLimite())
                        .disponibleDesde(reloj));
                restante -= cantidad;
            }
        }
        if (porPlanificar.isEmpty()) {
            return;
        }

        ContextoPlanificacion contexto = new ContextoPlanificacion(
                porPlanificar, base.getVehiculos(), base.getAlmacenes(), reloj,
                base.reglas(), base.nodosBloqueados(), true, base.calendarioBloqueos(), base.disponibleHasta());
        ParametrosAlgoritmo parametros = new ParametrosAlgoritmo(
                parametrosAcotados(operativo.configuracion(), 8, 8),
                configuracion.semilla() ^ dia.toEpochDay() ^ turno.getHour());
        AlgoritmoGenetico genetico = new AlgoritmoGenetico(
                parametros, new FuncionObjetivo(operativo.configuracion(), contexto));
        Solucion solucion = genetico.planificar(contexto);

        Map<String, Integer> orden = new HashMap<>();
        Map<String, String> vehiculos = new HashMap<>();
        int secuencia = 0;
        for (Ruta ruta : solucion.getRutas()) {
            for (Pedido pedido : ruta.getSecuenciaPedidos()) {
                orden.putIfAbsent(pedido.getIdCliente(), secuencia++);
                vehiculos.putIfAbsent(pedido.getIdCliente(), ruta.getVehiculo().getIdVehiculo());
            }
        }
        for (Pedido pedido : candidatos) {
            orden.putIfAbsent(pedido.getIdCliente(), secuencia++);
        }
        ordenAnticipado = Map.copyOf(orden);
        vehiculoAnticipado = Map.copyOf(vehiculos);
    }

    private record PresupuestoPlanificacion(long geneticoMs, long coberturaMs, long totalMs) { }

    private static Configuracion parametrosAcotados(Configuracion base,
                                                   int poblacionMaxima,
                                                   int generacionesMaximas) {
        return parametrosAcotados(base, poblacionMaxima, generacionesMaximas,
                PRESUPUESTO_BASE_PLANIFICACION_MS);
    }

    private static Configuracion parametrosAcotados(Configuracion base,
                                                   int poblacionMaxima,
                                                   int generacionesMaximas,
                                                   long presupuestoGeneticoMs) {
        Map<String, String> valores = new HashMap<>(base.valores());
        int poblacion = Math.max(3, Math.min(base.entero("ga.poblacion"), poblacionMaxima));
        int elitismo = Math.max(1, Math.min(base.entero("ga.elitismo"), poblacion - 1));
        int torneo = Math.max(2, Math.min(base.entero("ga.torneo"), poblacion));
        valores.put("planificador.maxTiempoMs", Long.toString(presupuestoGeneticoMs));
        valores.put("ga.poblacion", Integer.toString(poblacion));
        valores.put("ga.generaciones", Integer.toString(
                Math.max(1, Math.min(base.entero("ga.generaciones"), generacionesMaximas))));
        valores.put("ga.elitismo", Integer.toString(elitismo));
        valores.put("ga.torneo", Integer.toString(torneo));
        return new Configuracion(valores);
    }

    /** Aumenta el tiempo de búsqueda solo cuando hay urgencias o muchas opciones escasas. */
    private PresupuestoPlanificacion presupuestoAdaptativo(ContextoPlanificacion contexto) {
        int criticos = 0;
        int proximos = 0;
        for (Pedido pedido : contexto.getPedidos()) {
            long minutos = Duration.between(reloj, pedido.getFechaLimite()).toMinutes();
            if (minutos <= 15) criticos++;
            else if (minutos <= 60) proximos++;
        }
        long vehiculos = contexto.getVehiculos().stream().filter(Vehiculo::isDisponible).count();
        int pedidos = contexto.getPedidos().size();
        long total = PRESUPUESTO_BASE_PLANIFICACION_MS;
        if (proximos > 0 || pedidos > vehiculos) total = 400L;
        if (criticos > 0) total = 600L;
        if (criticos >= 5 || (pedidos > 0 && vehiculos > 0 && pedidos >= vehiculos * 2)) {
            total = PRESUPUESTO_MAX_PLANIFICACION_MS;
        }
        long genetico = Math.max(120L, Math.round(total * 0.70));
        long cobertura = Math.max(40L, total - genetico);
        return new PresupuestoPlanificacion(genetico, cobertura, total);
    }

    private Solucion semillaDesdePrevision(ContextoPlanificacion contexto) {
        Solucion semilla = new Solucion();
        List<Ruta> rutas = ConstructorVoraz.crearRutasVacias(contexto);
        Map<String, Ruta> porVehiculo = new HashMap<>();
        rutas.forEach(r -> porVehiculo.put(r.getVehiculo().getIdVehiculo(), r));
        List<Pedido> ordenados = new ArrayList<>(contexto.getPedidos());
        ordenados.sort(Comparator
                .comparingInt((Pedido p) -> ordenAnticipado.getOrDefault(
                        p.getIdCliente(), Integer.MAX_VALUE))
                .thenComparing(Pedido::getFechaLimite)
                .thenComparing(Pedido::getIdPedido));
        for (Pedido pedido : ordenados) {
            Ruta ruta = porVehiculo.get(vehiculoAnticipado.get(pedido.getIdCliente()));
            if (ruta != null && ruta.getVehiculo().isDisponible()
                    && ruta.cargaTotal() + pedido.getCantidadQq()
                    <= ruta.getVehiculo().getCapacidadPaquetes()) {
                ruta.getSecuenciaPedidos().add(pedido);
            }
        }
        semilla.setRutas(rutas);
        return semilla;
    }

    private String firmarContexto(ContextoPlanificacion contexto) {
        StringBuilder firma = new StringBuilder(4096);

        // La factibilidad cambia aunque no se muevan vehículos: cada dos minutos
        // simulados vence parte de la holgura de todos los pedidos. Incluir este
        // bucket evita reutilizar una planificación calculada con otro horizonte.
        long minutoSimulado = contexto.instante().toEpochSecond(java.time.ZoneOffset.UTC) / 60L;
        long bucketTemporal = Math.floorDiv(minutoSimulado,
                Math.max(1, INTERVALO_REINTENTO_PENDIENTES_MIN));
        firma.append("T=").append(bucketTemporal).append('|');

        contexto.getPedidos().stream()
                .sorted(Comparator.comparing(Pedido::getIdPedido))
                .forEach(pedido -> firma.append("P:")
                        .append(pedido.getIdPedido()).append(':')
                        .append(pedido.getCantidadQq()).append(':')
                        .append(pedido.getPrioridad()).append(':')
                        .append(pedido.getUbicacion().getX()).append(',')
                        .append(pedido.getUbicacion().getY()).append(':')
                        .append(pedido.getFechaLlegada()).append(':')
                        .append(pedido.getFechaDisponiblePlanificacion()).append(':')
                        .append(pedido.getFechaLimite()).append(';'));

        firma.append('|');
        contexto.getVehiculos().stream()
                .sorted(Comparator.comparing(Vehiculo::getIdVehiculo))
                .forEach(v -> firma.append("V:")
                        .append(v.getIdVehiculo()).append(':')
                        .append(v.isDisponible() && !planes.containsKey(v.getIdVehiculo())).append('@')
                        .append(v.getPosicionActual().getX()).append(',')
                        .append(v.getPosicionActual().getY()).append(':')
                        .append(v.getCapacidadPaquetes()).append(':')
                        .append(Double.doubleToLongBits(v.getVelocidadKmh())).append(':')
                        .append(Double.doubleToLongBits(v.getCostoPorKm())).append(':')
                        .append(contexto.disponibleHasta().get(v.getIdVehiculo())).append(';'));

        firma.append('|');
        contexto.getAlmacenes().stream()
                .sorted(Comparator.comparing(Almacen::getIdAlmacen))
                .forEach(a -> firma.append("A:")
                        .append(a.getIdAlmacen()).append('@')
                        .append(a.getUbicacion().getX()).append(',')
                        .append(a.getUbicacion().getY()).append(':')
                        .append(a.getStockActual()).append(':')
                        .append(a.getCapacidadMaxima()).append(';'));

        firma.append("|B:");
        contexto.nodosBloqueados().stream().sorted()
                .forEach(nodo -> firma.append(nodo).append(';'));
        firma.append("|C:");
        contexto.calendarioBloqueos().stream()
                .map(Object::toString).sorted()
                .forEach(bloqueo -> firma.append(bloqueo).append(';'));
        return firma.toString();
    }

    private boolean debeIntentarPlanificar(long ahoraNano) {
        if (estado != EstadoSimulacion.EJECUTANDO) {
            return false;
        }
        if (proximaPlanificacionVirtual != null && reloj.isBefore(proximaPlanificacionVirtual)) {
            return false;
        }
        return true;
    }

    /** Reoptimiza todas las rutas activas en los ciclos ordinarios. */
    private int reoptimizarRutasEnCurso() {
        return reoptimizarRutasEnCurso(null);
    }

    /** Reoptimiza solo las unidades señaladas por el supervisor, sin tocar rutas seguras. */
    private int reoptimizarRutasEnCurso(Set<String> vehiculosObjetivo) {
        int modificadas = 0;
        for (PlanUnidad plan : planes.values()) {
            if (vehiculosObjetivo != null && !vehiculosObjetivo.contains(plan.idVehiculo)) continue;
            if (plan.fase != FaseUnidad.IR_PEDIDO || !plan.stockTomado
                    || plan.origenRescate != null || !plan.entregasEnParada.isEmpty()) {
                continue;
            }
            if (plan.creditoHoras > 1e-12) {
                plan.reoptimizarEnSiguienteNodo = true; continue;
            }
            List<Pedido> original = new ArrayList<>();
            if (plan.pedidoObjetivo != null) original.add(plan.pedidoObjetivo);
            original.addAll(plan.pedidosPendientes);
            if (original.size() < 2 || original.size() > MAX_CANDIDATOS_REOPTIMIZACION_RUTA) continue;

            List<GrupoEntrega> grupos = agruparEntregas(original);
            if (grupos.size() < 2) continue;
            List<GrupoEntrega> porPlazo = new ArrayList<>(grupos);
            porPlazo.sort(Comparator.comparing(GrupoEntrega::plazo)
                    .thenComparing(g -> g.primero().getIdPedido()));
            List<GrupoEntrega> porProximidad = recorridoPorProximidad(plan, grupos);

            EvaluacionRuta base = evaluarRutaActiva(plan, grupos);
            List<GrupoEntrega> mejor = grupos;
            EvaluacionRuta mejorValor = base;
            int evaluaciones = 0;
            // La búsqueda local más costosa se reserva para rutas con algún
            // incumplimiento o con menos de dos horas de holgura. Las rutas
            // seguras solo comparan las dos semillas de bajo costo.
            boolean requiereBusquedaIntensiva = base == null
                    || base.tardios() > 0 || base.margenMinimo() <= 2.0;
            int limiteEvaluaciones = MAX_CANDIDATOS_REOPTIMIZACION_RUTA;

            // Semillas de bajo costo: vencimiento absoluto y proximidad.
            for (List<GrupoEntrega> propuesta : List.of(porPlazo, porProximidad)) {
                if (propuesta.size() != grupos.size()) continue;
                EvaluacionRuta valor = evaluarRutaActiva(plan, propuesta);
                evaluaciones++;
                if (valor != null && (mejorValor == null || valor.mejorQue(mejorValor))) {
                    mejorValor = valor;
                    mejor = propuesta;
                }
            }

            // Búsqueda local acotada: mover primero los vencimientos más próximos
            // a las primeras paradas y probar intercambios entre las seis primeras.
            // A diferencia de probar solo dos órdenes, esto puede rescatar una
            // entrega urgente que quedó detrás de paradas cercanas pero menos críticas.
            List<GrupoEntrega> porUrgencia = new ArrayList<>(grupos);
            porUrgencia.sort(Comparator.comparing(GrupoEntrega::plazo)
                    .thenComparing(g -> g.primero().getIdPedido()));

            busqueda:
            for (GrupoEntrega urgente : porUrgencia) {
                if (!requiereBusquedaIntensiva) break;
                for (int destino = 0; destino < Math.min(3, grupos.size()); destino++) {
                    if (evaluaciones >= limiteEvaluaciones) break busqueda;
                    List<GrupoEntrega> propuesta = moverGrupo(mejor, urgente, destino);
                    if (propuesta.isEmpty() || propuesta.equals(mejor)) continue;
                    EvaluacionRuta valor = evaluarRutaActiva(plan, propuesta);
                    evaluaciones++;
                    if (valor != null && (mejorValor == null || valor.mejorQue(mejorValor))) {
                        mejorValor = valor;
                        mejor = propuesta;
                    }
                }
            }

            int limiteIntercambio = Math.min(6, mejor.size());
            for (int i = 0; requiereBusquedaIntensiva && i < limiteIntercambio
                    && evaluaciones < limiteEvaluaciones; i++) {
                for (int j = i + 1; j < limiteIntercambio
                        && evaluaciones < limiteEvaluaciones; j++) {
                    List<GrupoEntrega> propuesta = new ArrayList<>(mejor);
                    java.util.Collections.swap(propuesta, i, j);
                    EvaluacionRuta valor = evaluarRutaActiva(plan, propuesta);
                    evaluaciones++;
                    if (valor != null && (mejorValor == null || valor.mejorQue(mejorValor))) {
                        mejorValor = valor;
                        mejor = propuesta;
                    }
                }
            }

            if (mejor == grupos || mejorValor == null) continue;
            List<Pedido> nuevoOrden = mejor.stream()
                    .flatMap(g -> g.pedidos().stream()).toList();
            if (nuevoOrden.equals(original)) continue;
            plan.pedidoObjetivo = nuevoOrden.get(0);
            plan.pedidosPendientes.clear();
            for (int i = 1; i < nuevoOrden.size(); i++) {
                plan.pedidosPendientes.addLast(nuevoOrden.get(i));
            }
            plan.destinoActual = plan.pedidoObjetivo.getUbicacion();
            cancelarRutaProgramada(plan);
            plan.camino.clear();
            plan.salidasCamino.clear();
            plan.reoptimizarEnSiguienteNodo = false;

            registrarEventoRecorrido(plan, "REPLANIFICACION");
            modificadas++;
        }
        return modificadas;
    }

    private record GrupoEntrega(List<Pedido> pedidos, Nodo destino, LocalDateTime plazo) {
        Pedido primero() { return pedidos.get(0); }
    }

    private record ClaveDisponibilidadRiesgo(
            FaseUnidad fase,
            Long pedidoObjetivo,
            List<Long> pedidosPendientes,
            List<Long> pedidosEnParada,
            String almacenOrigen,
            String almacenRetorno,
            Integer destinoX,
            Integer destinoY,
            LocalDateTime horaSalida,
            LocalDateTime arriboParada,
            long velocidadPlanBits,
            long distanciaNodoBits,
            long servicioBits,
            boolean servicioDentroPlazo,
            int capacidadVehiculo,
            long velocidadVehiculoBits,
            long costoVehiculoBits,
            boolean stockTomado,
            boolean reoptimizarEnSiguienteNodo,
            boolean sinRutaDisponible,
            boolean incluirRetorno,
            int ancho,
            int alto,
            Set<String> bloqueosActuales,
            long firmaCalendario) { }

    private record CacheDisponibilidadRiesgo(
            ClaveDisponibilidadRiesgo clave,
            LocalDateTime libre,
            Vehiculo vehiculo,
            boolean transitable) { }

    private record DisponibilidadFuturaRiesgo(Vehiculo vehiculo, LocalDateTime instante) { }

    private record EvaluacionRuta(int tardios, long retrasoNanos, double tiempoAtencion,
                                 double margenMinimo, double distanciaKm) {
        /**
         * Objetivo de replanificación de una unidad que ya lleva la carga:
         * 1) reducir pedidos fuera de plazo; 2) reducir minutos de retraso;
         * 3) entre rutas con el mismo nivel de servicio, reducir distancia/costo;
         * 4) usar la holgura como desempate, no como motivo para gastar más.
         *
         * La tarifa/km de una unidad es fija, por lo que minimizar distancia
         * equivale a minimizar el costo de esa ruta.
         */
        boolean mejorQue(EvaluacionRuta otra) {
            if (tardios != otra.tardios) return tardios < otra.tardios;
            if (retrasoNanos != otra.retrasoNanos) return retrasoNanos < otra.retrasoNanos;
            if (Math.abs(distanciaKm - otra.distanciaKm) > 1e-6)
                return distanciaKm < otra.distanciaKm;
            if (Math.abs(margenMinimo - otra.margenMinimo) > 1e-6)
                return margenMinimo > otra.margenMinimo;
            return tiempoAtencion + 1e-6 < otra.tiempoAtencion;
        }
    }

    private List<GrupoEntrega> moverGrupo(
            List<GrupoEntrega> orden, GrupoEntrega grupo, int destino) {
        List<GrupoEntrega> propuesta = new ArrayList<>(orden);
        int origen = propuesta.indexOf(grupo);
        if (origen < 0) return List.of();
        propuesta.remove(origen);
        int indiceDestino = Math.max(0, Math.min(destino, propuesta.size()));
        propuesta.add(indiceDestino, grupo);
        return propuesta;
    }

    private List<GrupoEntrega> agruparEntregas(List<Pedido> pedidos) {
        Map<String, List<Pedido>> porParada = new LinkedHashMap<>();
        for (Pedido pedido : pedidos) {
            Nodo n = pedido.getUbicacion();
            String clave = n.getX() + "," + n.getY() + ":" + pedido.getIdCliente();
            porParada.computeIfAbsent(clave, k -> new ArrayList<>()).add(pedido);
        }
        List<GrupoEntrega> salida = new ArrayList<>();
        for (List<Pedido> parada : porParada.values()) {
            LocalDateTime plazo = parada.stream().map(Pedido::getFechaLimite)
                    .min(LocalDateTime::compareTo).orElseThrow();
            salida.add(new GrupoEntrega(List.copyOf(parada),
                    parada.get(0).getUbicacion(), plazo));
        }
        return salida;
    }

    private List<GrupoEntrega> recorridoPorProximidad(PlanUnidad plan,
                                                       List<GrupoEntrega> paradas) {
        List<GrupoEntrega> restantes = new ArrayList<>(paradas);
        List<GrupoEntrega> orden = new ArrayList<>();
        Nodo actual = plan.posicion;
        Nodo anterior = plan.posicionAnterior;
        LocalDateTime tiempo = reloj;
        while (!restantes.isEmpty()) {
            GrupoEntrega mejor = null;
            double mejorPuntuacion = Double.POSITIVE_INFINITY;
            pe.edu.pucp.sisrap.planificador.dominio.modelo.DistanciaReticula.Trayecto mejorTramo = null;
            for (GrupoEntrega parada : restantes) {
                var tramo = pe.edu.pucp.sisrap.planificador.dominio.modelo.DistanciaReticula.trayectoTemporal(
                        actual, parada.destino(), anterior, tiempo, plan.velocidadKmh,
                        plan.distanciaNodoKm, bloqueados, calendarioBloqueos, plan.ancho, plan.alto);
                if (tramo.isEmpty()) continue;
                LocalDateTime llegada = tramo.get().llegada();
                LocalDateTime instanteSla = plan.servicioDentroPlazo && plan.servicioHoras > 0
                        ? JornadaOperativa.avanzar(llegada, plan.servicioHoras) : llegada;
                long retraso = Math.max(0, Duration.between(parada.plazo(), instanteSla).toNanos());
                double puntuacion = Duration.between(tiempo, llegada).toNanos() / NANOS_POR_HORA
                        + (retraso > 0 ? 100_000_000.0 : 0);
                if (puntuacion < mejorPuntuacion) {
                    mejorPuntuacion = puntuacion;
                    mejor = parada;
                    mejorTramo = tramo.get();
                }
            }
            if (mejor == null) return List.of();
            tiempo = plan.servicioHoras > 0
                    ? JornadaOperativa.avanzar(mejorTramo.llegada(), plan.servicioHoras)
                    : mejorTramo.llegada();
            List<Nodo> nodos = mejorTramo.nodos();
            if (!nodos.isEmpty()) anterior = nodos.size() == 1
                    ? actual : nodos.get(nodos.size() - 2);
            actual = mejor.destino();
            orden.add(mejor);
            restantes.remove(mejor);
        }
        return orden;
    }

    private EvaluacionRuta evaluarRutaActiva(PlanUnidad plan,List<GrupoEntrega> grupos) {
        Ruta ruta=rutaEnCurso(plan,grupos.stream().flatMap(g->g.pedidos().stream()).toList());
        ruta.recalcular();
        if(ruta.isIntransitable()) return null;
        long retraso=0;
        int tardios=0;
        double margen=Double.POSITIVE_INFINITY;
        double tiempoAtencion=0;
        for(int i=0;i<ruta.getSecuenciaPedidos().size();i++) {
            tiempoAtencion+=ruta.tiempoAtencionDe(i);
            double demora=ruta.retrasoDe(i);
            if(demora>0) tardios++;
            retraso=Math.addExact(retraso,Math.max(0,Math.round(demora*NANOS_POR_HORA)));
            margen=Math.min(margen,Duration.between(ruta.getInicio(),
                    ruta.getSecuenciaPedidos().get(i).getFechaLimite()).toNanos()/NANOS_POR_HORA
                    - ruta.horaCumplimientoSlaDe(i));
        }
        return new EvaluacionRuta(tardios,retraso,tiempoAtencion,margen,ruta.getDistanciaTotalKm());
    }

    private Ruta rutaEnCurso(PlanUnidad plan,List<Pedido> pedidos) {
        Vehiculo v=new Vehiculo(plan.idVehiculo,Math.max(plan.cargaInicial,1),plan.velocidadKmh,0,plan.posicion);
        var reglas=new pe.edu.pucp.sisrap.parametros.dominio.ReglasPlanificacion(
                plan.servicioHoras,plan.distanciaNodoKm,plan.servicioDentroPlazo,
                plan.incluirRetorno,plan.ancho,plan.alto);
        LocalDateTime inicio=reloj;
        if(plan.fase==FaseUnidad.ATENDIENDO)
            inicio=JornadaOperativa.avanzar(inicio,plan.servicioRestanteHoras);
        Ruta ruta=new Ruta(v,plan.almacenOrigen,plan.posicion,true,inicio,reglas);
        if(plan.stockTomado) ruta.continuarConCarga(plan.posicionAnterior);
        ruta.setAlmacenRetorno(plan.almacenRetorno);
        ruta.setNodosBloqueados(bloqueados);ruta.setCalendarioBloqueos(calendarioBloqueos);
        ruta.setDisponibleHasta(plan.disponibleHasta);
        ruta.getSecuenciaPedidos().addAll(pedidos);
        return ruta;
    }

    private void intentarPlanificar() {
        actualizarCalendarioBloqueos(repositorio.cargarCalendarioBloqueos(reloj,reloj.plusHours(48)));
        int rutasReordenadas = reoptimizarRutasEnCurso();
        if (rutasReordenadas > 0) {
            mensajeEstado = "Se replanificaron " + rutasReordenadas
                    + " rutas activas desde su posición actual";
        }
        ContextoOperativo operativo = repositorio.cargarContexto(
                perfil,
                reloj,
                fechaHoraFinOperativa());

        ContextoPlanificacion base = operativo.contexto();
        // Si una unidad aún no recogió la carga y los cambios de reloj/bloqueos
        // vuelven tardía su ruta, se libera de forma segura y se replanifica con
        // toda la flota disponible. No se transfiere mercancía que ya está a bordo.
        int liberadosSinCarga = liberarPlanesSinCargaFueraDeSla();
        if (liberadosSinCarga > 0) {
            operativo = repositorio.cargarContexto(perfil, reloj, fechaHoraFinOperativa());
            base = operativo.contexto();
            firmaUltimaPlanificacion = null;
            mensajeEstado = "Se liberaron " + liberadosSinCarga
                    + " rutas sin carga por riesgo de SLA; se redistribuirán con la flota disponible";
        }
        int rescates = planificarRescates(base);
        if (rescates > 0) firmaUltimaPlanificacion = null;

        // Un pedido vencido pero físicamente a bordo no se puede despachar de nuevo.
        ContextoPlanificacion disponibles = excluirPedidosYaComprometidos(base);
        List<Pedido> vencidos = disponibles.getPedidos().stream()
                .filter(p -> p.getFechaLimite().isBefore(reloj)).toList();
        List<Pedido> conPlazo = ConstructorVoraz.ordenarPorUrgencia(disponibles).stream()
                .filter(p -> !p.getFechaLimite().isBefore(reloj)).toList();
        long vehiculosDisponibles = disponibles.getVehiculos().stream()
                .filter(Vehiculo::isDisponible).count();
        LOG.info("SLA_DEMANDA corrida={} hora={} pedidos_sin_compromiso={} "
                        + "pedidos_dentro_plazo={} pedidos_vencidos={} vehiculos_disponibles={}",
                idSimulacion, reloj, disponibles.getPedidos().size(), conPlazo.size(),
                vencidos.size(), vehiculosDisponibles);

        // Reducir NUEVOS incumplimientos tiene precedencia sobre recuperar
        // incumplimientos ya irreversibles. El bloque finally garantiza que
        // tampoco se abandone a ningún pedido vencido si GA no encuentra ruta.
        try {
            planificarPedidosConPlazo(disponibles, conPlazo, operativo);
        } finally {
            revisarRiesgoPendientes(disponibles,conPlazo);
            planificarRescates(base, true);
            ContextoPlanificacion despuesDeGa = contextoConPedidos(disponibles, vencidos);
            planificarRecuperacionVencidos(despuesDeGa, vencidos, operativo);

            // Si algún vencido sigue físicamente pendiente (por ejemplo, porque
            // toda la flota está ocupada), no esperar al ciclo normal de cinco
            // minutos: volver a intentar apenas pueda liberarse una unidad.
            if (quedanVencidosSinAsignacion(vencidos)) {
                proximaPlanificacionVirtual = reloj.plusMinutes(
                        INTERVALO_REINTENTO_PENDIENTES_MIN);
            }
        }
    }

    /**
     * Reencola exclusivamente planes que todavía no recogieron paquetes y cuya
     * ruta ya no puede cumplir todos los SLA. Es seguro reasignarlos porque la
     * mercancía sigue en almacén; los planes con carga a bordo no se duplican.
     */
    private int liberarPlanesSinCargaFueraDeSla() {
        int liberados = 0;
        for (PlanUnidad plan : new ArrayList<>(planes.values())) {
            if (plan.stockTomado || plan.origenRescate != null
                    || plan.fase != FaseUnidad.IR_ALMACEN) continue;
            List<Pedido> pendientes = new ArrayList<>();
            if (plan.pedidoObjetivo != null) pendientes.add(plan.pedidoObjetivo);
            pendientes.addAll(plan.pedidosPendientes);
            if (pendientes.isEmpty()) continue;

            Ruta estimada = rutaEnCurso(plan, pendientes);
            estimada.setNodosBloqueados(bloqueados);
            estimada.setCalendarioBloqueos(calendarioBloqueos);
            estimada.setDisponibleHasta(plan.disponibleHasta);
            estimada.recalcular();
            if (ValidadorSla.cumpleRutaOperativa(estimada)) continue;

            planes.remove(plan.idVehiculo);
            cancelarRutaProgramada(plan);
            reencolarPedidos(plan);
            repositorio.actualizarEstadoVehiculo(plan.idVehiculo, "DISPONIBLE");
            liberados++;
        }
        if (liberados > 0) programarPlanificacionInmediata();
        return liberados;
    }

    private boolean quedanVencidosSinAsignacion(List<Pedido> vencidos) {
        if (vencidos == null || vencidos.isEmpty()) return false;
        Set<Long> comprometidos = new java.util.HashSet<>();
        for (PlanUnidad plan : planes.values()) comprometidos.addAll(plan.idsNoEntregados());
        for (CargaAveriada carga : cargasAveriadas.values()) {
            for (Pedido pedido : carga.pendientes) comprometidos.add(pedido.getIdPedido());
            comprometidos.addAll(carga.reservados.keySet());
        }
        for (EntregaEnCliente entrega : entregasEnCliente) comprometidos.add(entrega.idPedido);
        return vencidos.stream().anyMatch(p -> !comprometidos.contains(p.getIdPedido()));
    }

    /**
     * Supervisa pedidos ya comprometidos con vehículos. Los pedidos pendientes
     * se revisan en cada ciclo de planificación; este supervisor cubre el punto
     * ciego de las rutas activas y puede liberar una ruta sin carga antes del SLA.
     */
    private void supervisarSlaComprometidos() {
        if (planes.isEmpty()) return;
        int rutasEnRiesgo = 0;
        int rutasSinCargaLiberadas = 0;
        Set<String> vehiculosAReordenar = new LinkedHashSet<>();

        for (PlanUnidad plan : new ArrayList<>(planes.values())) {
            if (plan.origenRescate != null || plan.retornoMantenimiento
                    || plan.fase == FaseUnidad.RETORNANDO) continue;

            List<Pedido> pendientes = new ArrayList<>();
            if (plan.pedidoObjetivo != null) pendientes.add(plan.pedidoObjetivo);
            pendientes.addAll(plan.pedidosPendientes);
            if (pendientes.isEmpty()) continue;

            Ruta estimada = rutaEnCurso(plan, pendientes);
            estimada.setDisponibleHasta(plan.disponibleHasta);
            estimada.recalcular();
            ValidadorSla.Resultado evaluacion = ValidadorSla.evaluar(estimada);
            double holgura = evaluacion.holguraMinimaHoras();
            boolean riesgo = estimada.isIntransitable() || estimada.isFueraDeTurno()
                    || ValidadorSla.requierePrevencion(estimada);

            if (!riesgo) {
                ultimoEstadoSupervisorSla.remove(plan.idVehiculo);
                continue;
            }

            rutasEnRiesgo++;
            String nivel = evaluacion.pedidosTardios() > 0 || estimada.isIntransitable()
                    || estimada.isFueraDeTurno() ? "CRITICO" :
                    holgura <= ValidadorSla.MARGEN_CRITICO_HORAS ? "URGENTE" : "ALERTA";
            String estadoRiesgo = nivel + ":" + pendientes.size();
            String anterior = ultimoEstadoSupervisorSla.put(plan.idVehiculo, estadoRiesgo);
            boolean primerAviso = !estadoRiesgo.equals(anterior);
            if (primerAviso) {
                long pedidoVisible = repositorio.idPedidoVisible(pendientes.get(0).getIdPedido());
                LOG.warn("SLA_SUPERVISOR corrida={} hora={} vehiculo={} pedido={} nivel={} "
                                + "holgura_min={} tardios_estimados={} fase={} carga_tomada={}",
                        idSimulacion, reloj, plan.idVehiculo, pedidoVisible, nivel,
                        Double.isFinite(holgura) ? Math.round(holgura * 60.0) : Long.MIN_VALUE,
                        evaluacion.pedidosTardios(), plan.fase, plan.stockTomado);
            }

            // Antes de recoger mercancía es seguro cancelar y devolver los pedidos
            // al pool: no existe carga física a bordo que deba transbordarse.
            if (!plan.stockTomado && plan.fase == FaseUnidad.IR_ALMACEN
                    && !ValidadorSla.cumpleRutaOperativa(estimada)) {
                planes.remove(plan.idVehiculo);
                cancelarRutaProgramada(plan);
                reencolarPedidos(plan);
                repositorio.actualizarEstadoVehiculo(plan.idVehiculo, "DISPONIBLE");
                cacheDisponibilidadesRiesgo.remove(plan.idVehiculo);
                rutasSinCargaLiberadas++;
                continue;
            }

            // Con carga a bordo solo se reordena lo que físicamente ya transporta
            // la unidad. Los transbordos no se simulan implícitamente.
            if (plan.stockTomado && plan.fase == FaseUnidad.IR_PEDIDO) {
                LocalDateTime ultima = ultimaReoptimizacionSla.get(plan.idVehiculo);
                if (primerAviso || ultima == null || !ultima.plusMinutes(5).isAfter(reloj)) {
                    vehiculosAReordenar.add(plan.idVehiculo);
                    ultimaReoptimizacionSla.put(plan.idVehiculo, reloj);
                }
            }
        }

        if (rutasSinCargaLiberadas > 0) {
            firmaUltimaPlanificacion = null;
            proximaPlanificacionVirtual = reloj;
            LOG.warn("SLA_SUPERVISOR_LIBERACION corrida={} hora={} rutas_sin_carga={}",
                    idSimulacion, reloj, rutasSinCargaLiberadas);
        }
        if (!vehiculosAReordenar.isEmpty()) {
            int reordenadas = reoptimizarRutasEnCurso(vehiculosAReordenar);
            if (reordenadas > 0) {
                LOG.info("SLA_SUPERVISOR_REPLANIFICACION corrida={} hora={} rutas_reordenadas={}",
                        idSimulacion, reloj, reordenadas);
            }
        }
        if (rutasEnRiesgo > 0) {
            LocalDateTime reintento = reloj.plusMinutes(1);
            if (proximaPlanificacionVirtual == null || proximaPlanificacionVirtual.isAfter(reintento)) {
                proximaPlanificacionVirtual = reintento;
            }
        }
    }

    private void revisarRiesgoPendientes(ContextoPlanificacion contexto, List<Pedido> pedidos) {
        List<DiagnosticoPlanificacion> diagnosticos = new ArrayList<>();

        Set<Long> comprometidos = new java.util.HashSet<>(Math.max(16, planes.size() * 4));
        for (PlanUnidad plan : planes.values()) {
            comprometidos.addAll(plan.idsNoEntregados());
        }

        // Primero se calcula la cota con los vehículos disponibles actualmente.
        // Si ya existe margen superior a 60 minutos, ningún vehículo futuro puede
        // mejorar la clasificación del pedido y no hace falta calcular rutas activas.
        Map<Long, Double> margenesBase = new HashMap<>(Math.max(16, pedidos.size() * 2));
        Map<Long, Integer> alternativasBase = new HashMap<>(Math.max(16, pedidos.size() * 2));
        ConstructorVoraz.EvaluadorHolgura evaluadorHolgura =
                ConstructorVoraz.prepararEvaluadorHolgura(contexto);
        boolean necesitaDisponibilidadesFuturas = false;
        for (Pedido pedido : pedidos) {
            if (comprometidos.contains(pedido.getIdPedido())) continue;
            double margenBase = evaluadorHolgura.evaluar(pedido);
            int alternativas = evaluadorHolgura.alternativasOptimistas(pedido);
            margenesBase.put(pedido.getIdPedido(), margenBase);
            alternativasBase.put(pedido.getIdPedido(), alternativas);
            if (!(margenBase > 1.0)) necesitaDisponibilidadesFuturas = true;
        }

        List<DisponibilidadFuturaRiesgo> disponibilidades = new ArrayList<>();
        if (necesitaDisponibilidadesFuturas) {
            // El mapa evita buscar el vehículo de cada plan recorriendo la flota completa.
            Map<String, Vehiculo> vehiculosPorId = new HashMap<>(contexto.getVehiculos().size() * 2);
            for (Vehiculo vehiculo : contexto.getVehiculos()) {
                vehiculosPorId.put(vehiculo.getIdVehiculo(), vehiculo);
            }

            // La caché solo conserva estimaciones de planes que siguen activos.
            cacheDisponibilidadesRiesgo.keySet().retainAll(planes.keySet());

            for (PlanUnidad plan : planes.values()) {
                if (plan.origenRescate != null || plan.retornoMantenimiento) {
                    cacheDisponibilidadesRiesgo.remove(plan.idVehiculo);
                    continue;
                }

                Vehiculo vehiculoBase = vehiculosPorId.get(plan.idVehiculo);
                if (vehiculoBase == null) {
                    cacheDisponibilidadesRiesgo.remove(plan.idVehiculo);
                    continue;
                }

                ClaveDisponibilidadRiesgo clave = claveDisponibilidadRiesgo(plan, vehiculoBase);
                CacheDisponibilidadRiesgo estimacion = cacheDisponibilidadesRiesgo.get(plan.idVehiculo);

                // La hora absoluta estimada de liberación permanece estable mientras
                // el plan sigue su secuencia. Se invalida ante cambios de ruta, carga,
                // velocidad, disponibilidad o entorno de bloqueos.
                if (estimacion == null || !estimacion.clave().equals(clave)) {
                    List<Pedido> carga = new ArrayList<>(plan.pedidosPendientes.size() + 1);
                    if (plan.pedidoObjetivo != null && plan.fase != FaseUnidad.ATENDIENDO) {
                        carga.add(plan.pedidoObjetivo);
                    }
                    carga.addAll(plan.pedidosPendientes);

                    Ruta vigente = rutaEnCurso(plan, carga);
                    vigente.recalcular();
                    if (vigente.isIntransitable()) {
                        estimacion = new CacheDisponibilidadRiesgo(clave, null, null, false);
                    } else {
                        LocalDateTime libre = vigente.getInicio().plusNanos(
                                Math.round(vigente.getTiempoTotalHoras() * NANOS_POR_HORA));
                        Vehiculo proyectado = new Vehiculo(
                                vehiculoBase.getIdVehiculo(),
                                vehiculoBase.getCapacidadPaquetes(),
                                vehiculoBase.getVelocidadKmh(),
                                vehiculoBase.getCostoPorKm(),
                                plan.almacenRetorno.getUbicacion());
                        estimacion = new CacheDisponibilidadRiesgo(clave, libre, proyectado, true);
                    }
                    cacheDisponibilidadesRiesgo.put(plan.idVehiculo, estimacion);
                }

                if (estimacion.transitable()) {
                    disponibilidades.add(new DisponibilidadFuturaRiesgo(
                            estimacion.vehiculo(), estimacion.libre()));
                }
            }

            // Probar primero los vehículos que estarán disponibles antes; permite
            // detener la búsqueda en cuanto se acredita un margen superior a una hora.
            disponibilidades.sort(Comparator.comparing(DisponibilidadFuturaRiesgo::instante));
        }

        for (Pedido pedido : pedidos) {
            long idPedido = pedido.getIdPedido();
            if (comprometidos.contains(idPedido)) continue;

            double margen = margenesBase.getOrDefault(idPedido, Double.NEGATIVE_INFINITY);
            if (!(margen > 1.0)) {
                for (DisponibilidadFuturaRiesgo futura : disponibilidades) {
                    margen = Math.max(margen, ConstructorVoraz.holguraOptimista(
                            pedido, futura.vehiculo(), contexto.getAlmacenes(),
                            futura.instante(), contexto.reglas()));
                    // El diagnóstico solo distingue <0, <=1 y >1 horas.
                    // Un margen >1 ya es suficiente; revisar más vehículos no cambia el resultado.
                    if (margen > 1.0) break;
                }
            }

            int alternativas = alternativasBase.getOrDefault(idPedido, 0);
            String motivo = !Double.isFinite(margen)
                    ? "RIESGO_SIN_VEHICULO_COMPATIBLE"
                    : margen < 0
                        ? "RIESGO_SIN_LLEGADA_PUNTUAL_ESTIMADA"
                        : alternativas <= 1
                            ? "RIESGO_ALTERNATIVAS_ESCASAS"
                            : margen <= 1
                                ? "RIESGO_PLAZO_MARGEN_MENOR_60_MIN"
                                : "PENDIENTE_REQUIERE_CONFIRMAR_RUTA";
            long visible = repositorio.idPedidoVisible(idPedido);
            String firmaRiesgo = motivo + "|ALTERNATIVAS=" + alternativas;
            if (!firmaRiesgo.equals(ultimoDiagnosticoRiesgo.put(visible, firmaRiesgo))) {
                diagnosticos.add(new DiagnosticoPlanificacion(reloj, visible, motivo));
                LOG.info("SLA_RIESGO_PEDIDO corrida={} hora={} pedido={} motivo={} "
                                + "holgura_min={} alternativas_vehiculo_almacen={}",
                        idSimulacion, reloj, visible, motivo,
                        Double.isFinite(margen) ? Math.round(margen * 60.0) : Long.MIN_VALUE,
                        alternativas);
            }
            if (margen <= MARGEN_ALERTA_SLA_HORAS || !Double.isFinite(margen)) {
                // Un pedido sin alternativa optimista no necesita consumir CPU en
                // reintentos cada minuto: cambios de flota/incidencias fuerzan un
                // ciclo inmediato y, en ausencia de cambios, se reintenta cada 2 min.
                long minutosReintento = !Double.isFinite(margen) || margen < 0.0
                        ? INTERVALO_REINTENTO_PENDIENTES_MIN : 1L;
                LocalDateTime reintento = reloj.plusMinutes(minutosReintento);
                if (proximaPlanificacionVirtual == null || proximaPlanificacionVirtual.isAfter(reintento)) {
                    proximaPlanificacionVirtual = reintento;
                }
                mensajeEstado = "Alerta de plazo: pedido " + visible
                        + " sin margen suficiente; se revisarán alternativas";
            }
        }
        if (!diagnosticos.isEmpty()) {
            repositorio.registrarDiagnosticos(idSimulacion, diagnosticos);
        }
    }

    private ClaveDisponibilidadRiesgo claveDisponibilidadRiesgo(
            PlanUnidad plan, Vehiculo vehiculo) {
        List<Long> pendientes = plan.pedidosPendientes.stream()
                .map(Pedido::getIdPedido).toList();
        List<Long> enParada = plan.entregasEnParada.stream()
                .map(Pedido::getIdPedido).toList();
        Nodo destino = plan.destinoActual;
        return new ClaveDisponibilidadRiesgo(
                plan.fase,
                plan.pedidoObjetivo == null ? null : plan.pedidoObjetivo.getIdPedido(),
                pendientes,
                enParada,
                plan.almacenOrigen.getIdAlmacen(),
                plan.almacenRetorno.getIdAlmacen(),
                destino == null ? null : destino.getX(),
                destino == null ? null : destino.getY(),
                plan.horaSalida,
                plan.arriboParada,
                Double.doubleToLongBits(plan.velocidadKmh),
                Double.doubleToLongBits(plan.distanciaNodoKm),
                Double.doubleToLongBits(plan.servicioHoras),
                plan.servicioDentroPlazo,
                vehiculo.getCapacidadPaquetes(),
                Double.doubleToLongBits(vehiculo.getVelocidadKmh()),
                Double.doubleToLongBits(vehiculo.getCostoPorKm()),
                plan.stockTomado,
                plan.reoptimizarEnSiguienteNodo,
                plan.sinRutaDisponible,
                plan.incluirRetorno,
                plan.ancho,
                plan.alto,
                bloqueados,
                firmaCalendarioBloqueos);
    }

    private void planificarPedidosConPlazo(
            ContextoPlanificacion disponibles,
            List<Pedido> conPlazo,
            ContextoOperativo operativo) {
        if (conPlazo.isEmpty()) {
            firmaUltimaPlanificacion = null;
            return;
        }
        ContextoPlanificacion contexto = contextoConPedidos(disponibles, conPlazo);
        if (ConsolidadorDespachos.convieneEsperar(conPlazo, contexto,
                configuracion.fechaHoraFin())) {
            mensajeEstado = "Consolidando pedidos confirmados sin comprometer sus plazos";
            return;
        }
        boolean hayDisponibles = contexto.getVehiculos().stream()
                .anyMatch(v -> v.isDisponible() && !planes.containsKey(v.getIdVehiculo()));
        if (!hayDisponibles) {
            registrarDiagnosticosSinRuta(contexto.getPedidos(), "SIN_VEHICULOS_DISPONIBLES");
            // La flota está ocupada. Reintentar pronto para tomar un vehículo
            // en cuanto termine su ruta o se libere de mantenimiento/avería.
            firmaUltimaPlanificacion = null;
            proximaPlanificacionVirtual = reloj.plusMinutes(INTERVALO_REINTENTO_PENDIENTES_MIN);
            return;
        }

        String firma = firmarContexto(contexto);
        if (firma.equals(firmaUltimaPlanificacion)) {
            return;
        }
        firmaUltimaPlanificacion = firma;

        long semilla = configuracion.semilla() + contadorPlanificaciones++;
        PresupuestoPlanificacion presupuesto = presupuestoAdaptativo(contexto);
        ParametrosAlgoritmo parametros = new ParametrosAlgoritmo(
                parametrosAcotados(operativo.configuracion(), 12, 14, presupuesto.geneticoMs()),
                semilla);
        FuncionObjetivo objetivo = new FuncionObjetivo(
                operativo.configuracion(),
                contexto);
        AlgoritmoGenetico planificador = new AlgoritmoGenetico(parametros, objetivo,
                presupuesto.geneticoMs());

        Solucion solucion = ordenAnticipado.isEmpty()
                ? planificador.planificar(contexto)
                : planificador.replanificar(semillaDesdePrevision(contexto), contexto);
        Map<String, Integer> cargasReservadas = new HashMap<>();
        for (PlanUnidad enCurso : planes.values()) {
            if (!enCurso.stockTomado) {
                cargasReservadas.merge(enCurso.almacenOrigen.getIdAlmacen(),
                        enCurso.cargaInicial, Integer::sum);
            }
        }
        ConsolidadorDespachos.consolidar(solucion, contexto, cargasReservadas);
        // Validar después de elegir el retorno, incluyendo su mantenimiento.
        int pedidosPropuestosPorGa = solucion.getRutas().stream()
                .mapToInt(r -> r.getSecuenciaPedidos().size()).sum();
        long vehiculosLibresAntes = contexto.getVehiculos().stream()
                .filter(Vehiculo::isDisponible)
                .filter(v -> !planes.containsKey(v.getIdVehiculo()))
                .count();
        long inicioProteccionNs = System.nanoTime();
        solucion = ProtectorPlazos.proteger(contexto, solucion, objetivo, semilla,
                presupuesto.coberturaMs());
        long proteccionMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - inicioProteccionNs);
        int pedidosDespuesProtector = solucion.getRutas().stream()
                .mapToInt(r -> r.getSecuenciaPedidos().size()).sum();
        int pedidosSinRuta = solucion.getPedidosNoAsignados().size();
        LOG.info("SLA_COBERTURA corrida={} hora={} pedidos_elegibles={} vehiculos_libres={} "
                        + "pedidos_GA={} pedidos_finales={} recuperados_en_cobertura={} "
                        + "sin_asignar={} tardios={} protector_ms={} ga_ms={} cobertura_ms={} presupuesto_total_ms={}",
                idSimulacion, reloj, contexto.getPedidos().size(), vehiculosLibresAntes,
                pedidosPropuestosPorGa, pedidosDespuesProtector,
                Math.max(0, pedidosDespuesProtector - pedidosPropuestosPorGa),
                pedidosSinRuta, solucion.getPedidosTardios(), proteccionMs,
                presupuesto.geneticoMs(), presupuesto.coberturaMs(), presupuesto.totalMs());
        if (pedidosSinRuta > 0 && vehiculosLibresAntes > 0) {
            LOG.warn("SLA_COBERTURA_INCOMPLETA corrida={} hora={} quedan_pedidos={} "
                            + "vehiculos_libres={} revisar_factibilidad_SLA_capacidad_stock_bloqueos_o_presupuesto",
                    idSimulacion, reloj, pedidosSinRuta, vehiculosLibresAntes);
        }

        List<PlanUnidad> nuevos = new ArrayList<>();
        List<Ruta> rutasAceptadas = new ArrayList<>();
        List<Long> pedidosAsignados = new ArrayList<>();
        Set<Long> pendientes = new java.util.HashSet<>();
        contexto.getPedidos().forEach(p -> pendientes.add(p.getIdPedido()));
        Map<String, Integer> stockReservado = new HashMap<>();

        for (Ruta ruta : solucion.getRutas()) {
            if (ruta.getSecuenciaPedidos().isEmpty()) {
                continue;
            }
            String idVehiculo = ruta.getVehiculo().getIdVehiculo();
            if (!ruta.getVehiculo().isDisponible() || planes.containsKey(idVehiculo)) {
                continue;
            }
            if (ruta.isIntransitable() || ruta.isFueraDeTurno()
                    || ruta.cargaTotal() > ruta.getVehiculo().getCapacidadPaquetes()
                    || !ValidadorSla.cumplePlazos(ruta)) {
                continue;
            }
            long nanosRuta = Math.max(0L, Math.round(ruta.getTiempoTotalHoras() * NANOS_POR_HORA));
            if (repositorio.tieneMantenimientoProgramado(idVehiculo, reloj,
                    reloj.plusNanos(nanosRuta))) {
                continue;
            }
            boolean valida = true;
            for (int i = 0; i < ruta.getSecuenciaPedidos().size(); i++) {
                Pedido pedido = ruta.getSecuenciaPedidos().get(i);
                if (!pendientes.contains(pedido.getIdPedido())
                        || pedidosAsignados.contains(pedido.getIdPedido())) {
                    valida = false;
                    break;
                }
            }
            if (!valida) {
                continue;
            }
            Almacen origen = ruta.getAlmacenOrigen();
            if (origen.getCapacidadMaxima() != null) {
                int usado = stockReservado.getOrDefault(origen.getIdAlmacen(), 0);
                Integer disponible = origen.getStockActual();
                if (disponible == null || usado + ruta.cargaTotal() > disponible) {
                    continue;
                }
                stockReservado.put(origen.getIdAlmacen(), usado + ruta.cargaTotal());
            }

            PlanUnidad plan = PlanUnidad.desde(ruta, contexto);
            nuevos.add(plan);
            rutasAceptadas.add(ruta);
            for (Pedido pedido : ruta.getSecuenciaPedidos()) {
                pedidosAsignados.add(pedido.getIdPedido());
            }
        }

        if (nuevos.isEmpty()) {
            registrarDiagnosticosSinRuta(contexto.getPedidos(), "SIN_RUTA_ACEPTADA");
            mensajeEstado = solucion.getPedidosNoAsignados().isEmpty()
                    ? "No hubo rutas nuevas"
                    : "Hay pedidos pendientes sin vehículo/ruta físicamente factible";
            // No fijar la firma de un ciclo vacío: permite volver a intentar
            // cuando el reloj avance y cambie la disponibilidad/plazo.
            firmaUltimaPlanificacion = null;
            proximaPlanificacionVirtual = reloj.plusMinutes(INTERVALO_REINTENTO_PENDIENTES_MIN);
            return;
        }

        // Evalúa el despacho contra los pedidos que realmente se van a subir a
        // las unidades. Los demás permanecen pendientes para el siguiente ciclo;
        // no deben convertir un subconjunto válido en un plan aparentemente vacío.
        List<Pedido> pedidosDespachados = rutasAceptadas.stream()
                .flatMap(r -> r.getSecuenciaPedidos().stream())
                .distinct()
                .toList();
        ContextoPlanificacion contextoDespacho = contextoConPedidos(contexto, pedidosDespachados);
        objetivo.actualizarContexto(contextoDespacho);

        Solucion ejecutable = new Solucion();
        ejecutable.setRutas(rutasAceptadas);
        objetivo.calcular(ejecutable);
        // Las restricciones físicas siguen siendo obligatorias. Un SLA vencido
        // se registra y penaliza, pero no anula las otras rutas válidas ni detiene
        // el reloj de la simulación: el mejor esfuerzo se despacha y queda medido.
        if (ejecutable.getValorV() > 0.0 || ejecutable.getValorN() > 0
                || ejecutable.getPedidosTardios() > 0) {
            registrarDiagnosticosSinRuta(pedidosDespachados,
                    ejecutable.getPedidosTardios() > 0
                            ? "PLAN_RECHAZADO_POR_SLA" : "PLAN_RECHAZADO_POR_RESTRICCIONES_OPERATIVAS");
            mensajeEstado = ejecutable.getPedidosTardios() > 0
                    ? "No se despachó el plan: al menos un pedido incumpliría su SLA"
                    : "No se despachó el plan por restricciones físicas u operativas";
            firmaUltimaPlanificacion = null;
            return;
        }

        registrarDiagnosticosSinRuta(contexto.getPedidos().stream()
                .filter(p -> !pedidosAsignados.contains(p.getIdPedido())).toList(),
                "SIN_ASIGNACION_EN_CICLO");

        try {
            repositorio.guardarPlan(idSimulacion, reloj, ejecutable, rutasAceptadas,
                    operativo.configuracion().numero("objetivo.beta1"),
                    operativo.configuracion().numero("objetivo.beta2"),
                    operativo.configuracion().numero("objetivo.beta3"));
        } catch (RuntimeException errorPersistencia) {
            // La transacción JDBC revierte el plan. No se detiene toda la corrida:
            // las unidades/pedidos siguen sin cambiar de estado y se reintenta
            // en el siguiente ciclo de planificación.
            firmaUltimaPlanificacion = null;
            proximaPlanificacionVirtual = reloj.plusMinutes(1);
            Throwable causa = errorPersistencia.getCause() == null
                    ? errorPersistencia : errorPersistencia.getCause();
            String detalle = causa.getMessage() == null ? causa.getClass().getSimpleName()
                    : causa.getMessage();
            LOG.error("Corrida {}: no se pudo almacenar el plan; se reintentará sin detener la simulación",
                    idSimulacion, errorPersistencia);
            mensajeEstado = "No se pudo guardar el plan; se reintentará: " + detalle;
            return;
        }

        repositorio.marcarPedidosEnRuta(pedidosAsignados);
        for (PlanUnidad plan : nuevos) {
            repositorio.actualizarEstadoVehiculo(plan.idVehiculo, "EN_RUTA");
            planes.put(plan.idVehiculo, plan);
            registrarAsignaciones(plan);
        }

        boolean quedanPedidosElegibles = contexto.getPedidos().stream()
                .anyMatch(pedido -> !pedidosAsignados.contains(pedido.getIdPedido()));
        if (quedanPedidosElegibles) {
            proximaPlanificacionVirtual = reloj.plusMinutes(INTERVALO_REINTENTO_PENDIENTES_MIN);
        }

        mensajeEstado = "Planificación generada: " + nuevos.size() + " rutas nuevas"
                + " | todos los pedidos despachados cumplen su SLA; los no factibles permanecen pendientes";
    }


    private ContextoPlanificacion contextoConPedidos(
            ContextoPlanificacion base, List<Pedido> pedidos) {
        List<Vehiculo> vehiculos = base.getVehiculos().stream().map(v -> {
            if (!planes.containsKey(v.getIdVehiculo())) return v;
            Vehiculo ocupado = new Vehiculo(v.getIdVehiculo(),
                    v.getCapacidadPaquetes(), v.getVelocidadKmh(),
                    v.getCostoPorKm(), v.getPosicionActual());
            ocupado.setDisponible(false);
            return ocupado;
        }).toList();
        return new ContextoPlanificacion(pedidos, vehiculos,
                base.getAlmacenes(), base.instante(), base.reglas(),
                base.nodosBloqueados(), base.respetarPosicionVehiculo(), base.calendarioBloqueos(), base.disponibleHasta());
    }

    /** Excluye los paquetes que siguen sobre una unidad, en rescate o en descarga. */
    private ContextoPlanificacion excluirPedidosYaComprometidos(ContextoPlanificacion base) {
        Set<Long> comprometidos = new LinkedHashSet<>();
        for (PlanUnidad plan : planes.values()) comprometidos.addAll(plan.idsNoEntregados());
        for (CargaAveriada carga : cargasAveriadas.values()) {
            for (Pedido pedido : carga.pendientes) comprometidos.add(pedido.getIdPedido());
            comprometidos.addAll(carga.reservados.keySet());
        }
        for (EntregaEnCliente entrega : entregasEnCliente) comprometidos.add(entrega.idPedido);
        Map<String,Integer> reservas = new HashMap<>();
        for (PlanUnidad plan : planes.values()) if (!plan.stockTomado && plan.origenRescate == null)
            reservas.merge(plan.almacenOrigen.getIdAlmacen(),plan.cargaInicial,Integer::sum);
        List<Almacen> libres = base.getAlmacenes().stream().map(a -> a.getCapacidadMaxima() == null ? a
                : new Almacen(a.getIdAlmacen(),a.getUbicacion(),a.getCapacidadMaxima(),
                    Math.max(0,a.getStockActual()-reservas.getOrDefault(a.getIdAlmacen(),0)))).toList();
        ContextoPlanificacion libre = new ContextoPlanificacion(base.getPedidos(),base.getVehiculos(),libres,
                base.instante(),base.reglas(),base.nodosBloqueados(),true,base.calendarioBloqueos(),base.disponibleHasta());
        return contextoConPedidos(libre, base.getPedidos().stream()
                .filter(p -> !comprometidos.contains(p.getIdPedido())).toList());
    }

    /**
     * La recuperación es exclusivamente operativa: no declara factible un SLA
     * ya incumplido ni modifica GA. Siempre preserva capacidades, vías, stock
     * y disponibilidad. Los vencidos se priorizan por su plazo original;
     * después GA atiende los pedidos que todavía pueden cumplir su SLA.
     */
    private void planificarRecuperacionVencidos(
            ContextoPlanificacion base, List<Pedido> vencidos, ContextoOperativo operativo) {
        if (vencidos.isEmpty()
                || configuracion.escenario() == EscenarioSimulacion.COLAPSO_LOGISTICO) return;

        ContextoPlanificacion actuales = contextoConPedidos(base, vencidos.stream()
                .filter(p -> planes.values().stream()
                        .noneMatch(plan -> plan.idsNoEntregados().contains(p.getIdPedido())))
                .toList());
        if (actuales.getPedidos().isEmpty()) return;

        Map<String, Integer> reservado = new HashMap<>();

        List<Ruta> rutas = RecuperacionPedidosVencidos.construir(
                actuales, planes.keySet(), reservado,
                ruta -> !repositorio.tieneMantenimientoProgramado(
                        ruta.getVehiculo().getIdVehiculo(), reloj,
                        reloj.plusNanos(Math.max(0L, Math.round(
                                ruta.getTiempoTotalHoras() * NANOS_POR_HORA)))));
        if (rutas.isEmpty()) {
            registrarDiagnosticosRecuperacion(actuales.getPedidos(), "RECUPERACION_SIN_RUTA_FISICA");
            return;
        }

        Set<Long> idsRecuperados = new LinkedHashSet<>();
        for (Ruta ruta : rutas) {
            for (Pedido pedido : ruta.getSecuenciaPedidos()) idsRecuperados.add(pedido.getIdPedido());
        }
        Solucion solucion = new Solucion();
        solucion.setRutas(rutas);
        ContextoPlanificacion contextoRecuperacion = contextoConPedidos(actuales,
                actuales.getPedidos().stream()
                        .filter(p -> idsRecuperados.contains(p.getIdPedido())).toList());
        new FuncionObjetivo(operativo.configuracion(), contextoRecuperacion).calcular(solucion);
        // Una ruta que rescata un pedido vencido no recupera su cumplimiento SLA.
        solucion.setEsFactible(false);

        repositorio.guardarPlan(idSimulacion, reloj, solucion, rutas,
                operativo.configuracion().numero("objetivo.beta1"),
                operativo.configuracion().numero("objetivo.beta2"),
                operativo.configuracion().numero("objetivo.beta3"));
        repositorio.marcarPedidosEnRuta(idsRecuperados);
        for (Ruta ruta : rutas) {
            PlanUnidad plan = PlanUnidad.desde(ruta, contextoRecuperacion);
            repositorio.actualizarEstadoVehiculo(plan.idVehiculo, "EN_RUTA");
            planes.put(plan.idVehiculo, plan);
            registrarAsignaciones(plan);
            registrarEventoRecorrido(plan, "RECUPERACION_PEDIDO_VENCIDO");
        }
        registrarDiagnosticosRecuperacion(actuales.getPedidos().stream()
                .filter(p -> !idsRecuperados.contains(p.getIdPedido())).toList(),
                "RECUPERACION_SIN_ASIGNACION");
        firmaUltimaPlanificacion = null;
        mensajeEstado = "Recuperación: " + idsRecuperados.size()
                + " pedidos vencidos asignados sin ocultar el incumplimiento del plazo";
    }

    private void registrarDiagnosticosRecuperacion(List<Pedido> pedidos, String motivo) {
        if (idSimulacion == null || reloj == null || pedidos == null || pedidos.isEmpty()) return;
        Map<Long, DiagnosticoPlanificacion> registros = new LinkedHashMap<>();
        for (Pedido pedido : pedidos) {
            long visible = repositorio.idPedidoVisible(pedido.getIdPedido());
            registros.putIfAbsent(visible, new DiagnosticoPlanificacion(reloj, visible, motivo));
        }
        repositorio.registrarDiagnosticos(idSimulacion, new ArrayList<>(registros.values()));
    }

    private void registrarDiagnosticosSinRuta(List<Pedido> pedidos, String motivo) {
        if (idSimulacion == null || reloj == null || pedidos == null) return;
        Map<Long, DiagnosticoPlanificacion> registros = new LinkedHashMap<>();
        for (Pedido pedido : pedidos) {
            long restante = java.time.Duration.between(reloj, pedido.getFechaLimite()).toMinutes();
            if (restante > 240) continue;
            long idVisible = repositorio.idPedidoVisible(pedido.getIdPedido());
            registros.putIfAbsent(idVisible,
                    new DiagnosticoPlanificacion(reloj, idVisible, motivo));
        }
        if (!registros.isEmpty()) repositorio.registrarDiagnosticos(idSimulacion,
                new ArrayList<>(registros.values()));
    }

    /**
     * El siguiente conductor releva al anterior en la posición actual del
     * vehículo y sin consumir tiempo de simulación. El cambio de turno no
     * modifica la ruta, la carga, el inventario ni los pedidos a bordo.
     */
    private void relevarConductores() {
        proximaPlanificacionVirtual = reloj;
        nanoUltimaPlanificacion = 0L;
        firmaUltimaPlanificacion = null;
        if (!planes.isEmpty()) {
            for (PlanUnidad plan : planes.values()) registrarEventoRecorrido(plan, "CAMBIO_TURNO");
            mensajeEstado = "Cambio de turno: los vehículos en ruta continúan "
                    + "desde su posición actual con los pedidos a bordo";
        }
    }

    private void cancelarPlanesInterrumpidos(Map<String, VehiculoPersistido> estados) {
        Map<String, AveriaVehiculo> averias = repositorio.cargarAveriasActivas(reloj);
        averiasActivasSnapshot = Map.copyOf(averias);
        for (PlanUnidad plan : new ArrayList<>(planes.values())) {
            VehiculoPersistido persistido = estados.get(plan.idVehiculo);
            if (persistido == null) {
                planes.remove(plan.idVehiculo);
                cancelarRutaProgramada(plan);
                liberarReservaDeRescate(plan);
                if (plan.stockTomado) {
                    reencolarPedidos(plan);
                }
                continue;
            }
            if ("EN_AVERIA".equals(persistido.estado())) {
                AveriaVehiculo averia = averias.get(plan.idVehiculo);
                if (averia == null) {
                    throw new IllegalStateException(
                            "No se encontró la avería activa de " + plan.idVehiculo);
                }
                interrumpirPorAveria(plan, averia);
            } else if ("EN_MANTENIMIENTO".equals(persistido.estado()) && !plan.retornoMantenimiento) {
                liberarReservaDeRescate(plan);
                if (!plan.stockTomado) {
                    planes.remove(plan.idVehiculo);
                    cancelarRutaProgramada(plan);
                    if (plan.origenRescate == null) reencolarPedidos(plan);
                } else {
                    if (plan.fase == FaseUnidad.ATENDIENDO) {
                        for (Pedido entrega : plan.entregasEnParada)
                            entregasEnCliente.add(new EntregaEnCliente(entrega.getIdPedido(), plan.servicioRestanteHoras));
                        plan.entregasEnParada.clear(); plan.pedidoObjetivo = null;
                    } else if (plan.pedidoObjetivo != null) {
                        plan.pedidosPendientes.addFirst(plan.pedidoObjetivo); plan.pedidoObjetivo = null;
                    }
                    var c = repositorio.cargarContexto(perfil,reloj,fechaHoraFinOperativa()).contexto();
                    plan.almacenRetorno = c.getAlmacenes().stream().filter(a -> a.getCapacidadMaxima()==null)
                            .findFirst().orElseThrow();
                    plan.retornoMantenimiento = true;
                    plan.fase = FaseUnidad.RETORNANDO; plan.destinoActual = null;
                    cancelarRutaProgramada(plan);
                    plan.camino.clear(); plan.salidasCamino.clear(); plan.creditoHoras = 0;
                    plan.trasvaseRestanteHoras = 0;
                }
                programarPlanificacionInmediata();
            }
        }
    }

    private void interrumpirPorAveria(PlanUnidad plan, AveriaVehiculo averia) {
        planes.remove(plan.idVehiculo);
        cancelarRutaProgramada(plan);
        plan.creditoHoras = 0;
        plan.camino.clear();
            plan.salidasCamino.clear();
        plan.destinoActual = null;
        if (!plan.stockTomado) {
            liberarReservaDeRescate(plan);
            if (plan.origenRescate == null) {
                reencolarPedidos(plan);
            }
            programarPlanificacionInmediata();
            return;
        }

        // Si ya llegó al cliente, la mercancía queda allí y solo resta atenderla.
        if (plan.fase == FaseUnidad.ATENDIENDO && plan.pedidoObjetivo != null) {
            for (Pedido entrega : plan.entregasEnParada) {
                entregasEnCliente.add(new EntregaEnCliente(
                        entrega.getIdPedido(), plan.servicioRestanteHoras));
            }
            plan.entregasEnParada.clear();
            plan.pedidoObjetivo = null;
            plan.servicioRestanteHoras = 0;
        }

        if (plan.idsNoEntregados().isEmpty()) {
            programarPlanificacionInmediata();
            return;
        }
        CargaAveriada carga = new CargaAveriada(averia, plan,
                new Nodo(plan.posicion.getX(), plan.posicion.getY()));
        cargasAveriadas.put(plan.idVehiculo, carga);
        envios.registrarDetencion(plan.idVehiculo, plan.idsNoEntregados(), List.copyOf(plan.recorrido));
        programarPlanificacionInmediata();
    }

    private void liberarReservaDeRescate(PlanUnidad plan) {
        if (plan.origenRescate == null || plan.stockTomado) return;
        CargaAveriada carga = plan.origenRescate;
        for (Pedido pedido : plan.pedidosPendientes) {
            carga.reservados.remove(pedido.getIdPedido(), plan.idVehiculo);
        }
        envios.registrarReasignacion(plan.idVehiculo, plan.idsNoEntregados(), List.of());
    }

    private void actualizarCargasAveriadas(Map<String, VehiculoPersistido> estados) {
        List<String> completadas = new ArrayList<>();
        for (CargaAveriada carga : new ArrayList<>(cargasAveriadas.values())) {
            if (carga.averia.tipoAveria() == TipoAveria.TIPO1_MENOR) {
                VehiculoPersistido v = estados.get(carga.averia.idVehiculo());
                if (v != null && "DISPONIBLE".equals(v.estado())) {
                    cancelarRecogidasEnCurso(carga);
                    if (!carga.pendientes.isEmpty()) {
                        PlanUnidad original = carga.planSuspendido;
                        original.pedidosPendientes.clear();
                        original.pedidosPendientes.addAll(carga.pendientes);
                        original.pedidoObjetivo = null;
                        original.entregasEnParada.clear();
                        original.fase = FaseUnidad.IR_PEDIDO;
                        original.destinoActual = null;
                        original.camino.clear();
                        original.salidasCamino.clear();
                        original.creditoHoras = 0;
                        planes.put(original.idVehiculo, original);
                        repositorio.actualizarEstadoVehiculo(original.idVehiculo, "EN_RUTA");
                    }
                    completadas.add(carga.averia.idVehiculo());
                    programarPlanificacionInmediata();
                }
            } else if (!carga.trasladadaAlCentral
                    && !reloj.isBefore(carga.averia.fechaOcurrencia().plusMinutes(Math.round(parametrosAverias.horasAntesTrasladoCentral() * 60)))) {
                cancelarRecogidasEnCurso(carga);
                ContextoOperativo operativo = repositorio.cargarContexto(
                        perfil, reloj, fechaHoraFinOperativa());
                Almacen central = operativo.contexto().getAlmacenes().stream()
                        .filter(a -> a.getCapacidadMaxima() == null)
                        .findFirst()
                        .orElseThrow(() -> new IllegalStateException("No existe almacén central"));
                carga.ubicacionCarga = central.getUbicacion();
                carga.trasladadaAlCentral = true;
                programarPlanificacionInmediata();
            }
            if (carga.pendientes.isEmpty() && carga.reservados.isEmpty()) {
                completadas.add(carga.averia.idVehiculo());
            }
        }
        for (String id : completadas) cargasAveriadas.remove(id);
    }

    private void cancelarRecogidasEnCurso(CargaAveriada carga) {
        for (PlanUnidad plan : new ArrayList<>(planes.values())) {
            if (plan.origenRescate != carga || plan.stockTomado) continue;
            planes.remove(plan.idVehiculo);
            cancelarRutaProgramada(plan);
            liberarReservaDeRescate(plan);
            repositorio.actualizarEstadoVehiculo(plan.idVehiculo, "DISPONIBLE");
        }
        programarPlanificacionInmediata();
    }

    private void actualizarEntregasEnCliente(double horasEfectivas) {
        if (horasEfectivas <= 0) return;
        for (EntregaEnCliente entrega : new ArrayList<>(entregasEnCliente)) {
            entrega.horasRestantes -= horasEfectivas;
            if (entrega.horasRestantes <= 1e-9) {
                entregarPedido(entrega.idPedido, reloj);
                entregasEnCliente.remove(entrega);
            }
        }
    }

    private int planificarRescates(ContextoPlanificacion contexto) {
        return planificarRescates(contexto, false);
    }

    private int planificarRescates(ContextoPlanificacion contexto, boolean recuperarVencidos) {
        if (cargasAveriadas.isEmpty()) return 0;
        List<Vehiculo> disponibles = contexto.getVehiculos().stream()
                .filter(v -> v.isDisponible() && !planes.containsKey(v.getIdVehiculo())).toList();
        // En rescates, dividir según la mayor capacidad libre evita enviar varias unidades
        // cuando una sola puede transportar todos los paquetes pendientes.
        int capacidad = disponibles.stream().mapToInt(Vehiculo::getCapacidadPaquetes).max().orElse(0);
        if (capacidad == 0) return 0;
        int creados = 0;
        for (CargaAveriada carga : cargasAveriadas.values()) {
            for (int i=0; i<carga.pendientes.size(); i++) {
                Pedido pedido=carga.pendientes.get(i);
                if (pedido.getCantidadQq()<=capacidad || carga.reservados.containsKey(pedido.getIdPedido())) continue;
                List<Pedido> partes=repositorio.dividirPedidoEnRuta(pedido,capacidad);
                envios.dividir(pedido.getIdPedido(), partes.stream()
                        .map(p -> new RegistroEnvios.Parte(p.getIdPedido(), p.getCantidadQq())).toList());
                carga.pendientes.remove(i); carga.pendientes.addAll(i,partes); i+=partes.size()-1;
            }
            List<Pedido> candidatos=carga.pendientes.stream()
                    .filter(p -> !carga.reservados.containsKey(p.getIdPedido()))
                    .filter(p -> recuperarVencidos == p.getFechaLimite().isBefore(reloj))
                    .sorted(Comparator.comparing(Pedido::getFechaLimite).thenComparing(Pedido::getIdPedido)).toList();
            if(candidatos.isEmpty()) continue;
            var punto=new Almacen("RESCATE",carga.ubicacionCarga,null,null);
            for(Vehiculo v:disponibles) {
                if(planes.containsKey(v.getIdVehiculo())) continue;
                var recogida=pe.edu.pucp.sisrap.planificador.dominio.modelo.DistanciaReticula.trayectoTemporal(
                        v.getPosicionActual(),carga.ubicacionCarga,null,reloj,v.getVelocidadKmh(),
                        contexto.reglas().distanciaNodoKm(),bloqueados,calendarioBloqueos,
                        contexto.reglas().anchoCiudad(),contexto.reglas().altoCiudad());
                if(recogida.isEmpty()) continue;
                LocalDateTime salida=JornadaOperativa.avanzar(recogida.get().llegada(), parametrosAverias.duracionTrasvaseHoras());
                LocalDateTime limite=carga.averia.tipoAveria()==TipoAveria.TIPO1_MENOR
                        ? carga.averia.horaRetornoEstimada() : carga.trasladadaAlCentral ? null
                        : carga.averia.fechaOcurrencia().plusMinutes(Math.round(parametrosAverias.horasAntesTrasladoCentral() * 60));
                if(limite!=null && salida.isAfter(limite)) continue;
                Ruta ruta=new Ruta(v,punto,v.getPosicionActual(),true,reloj,contexto.reglas());
                ruta.setNodosBloqueados(bloqueados); ruta.setCalendarioBloqueos(calendarioBloqueos);
                ruta.setTiempoCargaHoras(parametrosAverias.duracionTrasvaseHoras());
                ruta.setDisponibleHasta(contexto.disponibleHasta().get(v.getIdVehiculo()));
                ruta.setAlmacenRetorno(carga.planSuspendido.almacenRetorno);
                for(Pedido pedido:candidatos) {
                    if(carga.reservados.containsKey(pedido.getIdPedido())
                            || ruta.cargaTotal()+pedido.getCantidadQq()>v.getCapacidadPaquetes()) continue;
                    Ruta prueba=ruta.copiar(); prueba.getSecuenciaPedidos().add(pedido); prueba.recalcular();
                    if(prueba.isIntransitable()) continue;
                    boolean puntual=true;
                    if(!recuperarVencidos) for(int i=0;i<prueba.getSecuenciaPedidos().size();i++)
                        if(prueba.retrasoDe(i)>0) { puntual=false; break; }
                    if(puntual) ruta=prueba;
                }
                if(ruta.getSecuenciaPedidos().isEmpty()) continue;
                List<Pedido> asignados=List.copyOf(ruta.getSecuenciaPedidos());
                PlanUnidad rescate=PlanUnidad.desdeRescate(v,carga,asignados,contexto);
                for(Pedido pedido:asignados) carga.reservados.put(pedido.getIdPedido(),rescate.idVehiculo);
                planes.put(rescate.idVehiculo,rescate);
                registrarAsignaciones(rescate);
                repositorio.actualizarEstadoVehiculo(rescate.idVehiculo,"EN_RUTA");
                creados++;
            }
        }
        if(creados>0) mensajeEstado="Reasignación por avería: "+creados+" vehículos enviados a recoger paquetes";
        return creados;
    }

    private void programarPlanificacionInmediata() {
        firmaUltimaPlanificacion = null;
        proximaPlanificacionVirtual = reloj;
        nanoUltimaPlanificacion = 0;
    }

    /**
     * Actualiza el calendario y calcula una firma semántica estable. Bloqueo
     * contiene Nodos sin equals/hashCode, por lo que no se debe usar List.hashCode():
     * el repositorio puede reconstruir objetos equivalentes en cada consulta.
     */
    private void actualizarCalendarioBloqueos(
            List<pe.edu.pucp.sisrap.experimentacion.dominio.Bloqueo> nuevoCalendario) {
        calendarioBloqueos = nuevoCalendario == null ? List.of() : List.copyOf(nuevoCalendario);
        long hash = 0xcbf29ce484222325L;
        for (var bloqueo : calendarioBloqueos) {
            hash = (hash ^ bloqueo.inicio().toEpochSecond(java.time.ZoneOffset.UTC)) * 0x100000001b3L;
            hash = (hash ^ bloqueo.fin().toEpochSecond(java.time.ZoneOffset.UTC)) * 0x100000001b3L;
            for (Nodo vertice : bloqueo.vertices()) {
                hash = (hash ^ vertice.getX()) * 0x100000001b3L;
                hash = (hash ^ vertice.getY()) * 0x100000001b3L;
            }
        }
        firmaCalendarioBloqueos = hash;
    }

    private boolean actualizarBloqueosActivos() {
        Set<String> actuales = repositorio.cargarNodosBloqueados(reloj);
        if (actuales.equals(bloqueados)) {
            return false;
        }
        bloqueados = actuales;
        // No basta con comprobar el siguiente arco: un cierre puede estar
        // varios nodos por delante. Se reconstruye desde el próximo nodo seguro.
        recalcularRutasActivasPorBloqueos();
        proximaPlanificacionVirtual = reloj;
        nanoUltimaPlanificacion = 0L;
        firmaUltimaPlanificacion = null;
        return true;
    }

    /**
     * Recalcula la geometría completa pendiente de cada unidad cuando cambia
     * el calendario vial. Si ya está recorriendo un arco, lo conserva hasta el
     * siguiente nodo y calcula el desvío desde allí; nunca retrocede ni
     * teletransporta el vehículo a una coordenada anterior.
     *
     * @return cantidad de rutas cuya geometría cambió
     */
    private int recalcularRutasActivasPorBloqueos() {
        int recalculadas = 0;
        for (PlanUnidad plan : planes.values()) {
            if (plan.destinoActual == null
                    || plan.fase == FaseUnidad.ATENDIENDO
                    || plan.velocidadKmh <= 0) {
                continue;
            }

            List<Nodo> caminoAnterior = new ArrayList<>(plan.camino);
            List<LocalDateTime> salidasAnteriores = new ArrayList<>(plan.salidasCamino);
            boolean primerTramoEnCurso = !caminoAnterior.isEmpty()
                    && plan.creditoHoras > 1e-12;

            List<Nodo> nuevoCamino = new ArrayList<>();
            List<LocalDateTime> nuevasSalidas = new ArrayList<>();
            Nodo origen = plan.posicion;
            Nodo anterior = plan.posicionAnterior;
            LocalDateTime inicioRuta = instanteEvento(plan);

            if (primerTramoEnCurso) {
                // El movimiento actual es físicamente indivisible en la retícula:
                // se deja terminar hasta el próximo nodo, aunque el cierre nuevo
                // cruce ese arco. El desvío comienza inmediatamente después.
                Nodo siguiente = caminoAnterior.get(0);
                LocalDateTime salidaActual = salidasAnteriores.isEmpty()
                        ? inicioRuta : salidasAnteriores.get(0);
                nuevoCamino.add(siguiente);
                nuevasSalidas.add(salidaActual);

                origen = siguiente;
                anterior = plan.posicion;
                inicioRuta = JornadaOperativa.avanzar(
                        salidaActual, plan.distanciaNodoKm / plan.velocidadKmh);
            }

            var alternativa = pe.edu.pucp.sisrap.planificador.dominio.modelo.DistanciaReticula
                    .trayectoTemporal(
                            origen,
                            plan.destinoActual,
                            anterior,
                            inicioRuta,
                            plan.velocidadKmh,
                            plan.distanciaNodoKm,
                            bloqueados,
                            calendarioBloqueos,
                            plan.ancho,
                            plan.alto);

            boolean hayAlternativa = alternativa.isPresent();
            if (hayAlternativa) {
                nuevoCamino.addAll(alternativa.get().nodos());
                nuevasSalidas.addAll(alternativa.get().salidas());
            }

            if (mismoCamino(caminoAnterior, nuevoCamino)
                    && salidasAnteriores.equals(nuevasSalidas)) {
                // Geometría y calendario siguen vigentes: no se emite ruido.
                continue;
            }

            plan.camino.clear();
            plan.camino.addAll(nuevoCamino);
            plan.salidasCamino.clear();
            plan.salidasCamino.addAll(nuevasSalidas);
            plan.sinRutaDisponible = !hayAlternativa;
            programarRutaVisual(plan);
            registrarEventoRecorrido(plan, "DESVIO_BLOQUEO");
            recalculadas++;
        }
        return recalculadas;
    }

    private static boolean mismoCamino(List<Nodo> a, List<Nodo> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i).getX() != b.get(i).getX()
                    || a.get(i).getY() != b.get(i).getY()) {
                return false;
            }
        }
        return true;
    }

    private void actualizarPlanes(double deltaHoras) {
        if (deltaHoras <= 0 || planes.isEmpty()) {
            return;
        }

        List<String> finalizados = new ArrayList<>();

        for (PlanUnidad plan : new ArrayList<>(planes.values())) {
            FaseUnidad faseInicial = plan.fase;
            plan.creditoHoras += deltaHoras;

            int guardia = 0;
            while (plan.creditoHoras > 0 && guardia++ < 10_000) {
                if (plan.trasvaseRestanteHoras > 0) {
                    double usado = Math.min(plan.creditoHoras, plan.trasvaseRestanteHoras);
                    plan.trasvaseRestanteHoras -= usado; plan.creditoHoras -= usado;
                    if (plan.trasvaseRestanteHoras > 1e-12) break;
                    plan.trasvaseRestanteHoras = 0;
                }
                if (plan.fase == FaseUnidad.ATENDIENDO) {
                    if (plan.servicioRestanteHoras > plan.creditoHoras) {
                        plan.servicioRestanteHoras -= plan.creditoHoras;
                        plan.creditoHoras = 0;
                        break;
                    }

                    plan.creditoHoras -= plan.servicioRestanteHoras;
                    plan.servicioRestanteHoras = 0;
                    for (Pedido entregado : plan.entregasEnParada) {
                        entregarPedido(entregado.getIdPedido(), instanteEvento(plan));
                    }
                    plan.entregasEnParada.clear();
                    plan.pedidoObjetivo = null;
                    prepararDespuesDeEntrega(plan, finalizados);
                    if (finalizados.contains(plan.idVehiculo)) {
                        break;
                    }
                    continue;
                }

                if (plan.destinoActual == null) {
                    if (!prepararDestinoSegunFase(plan, finalizados)) {
                        break;
                    }
                    if (finalizados.contains(plan.idVehiculo)) {
                        break;
                    }
                }

                if (mismaPosicion(plan.posicion, plan.destinoActual)) {
                    procesarLlegada(plan, finalizados);
                    if (finalizados.contains(plan.idVehiculo)) {
                        break;
                    }
                    continue;
                }

                if (plan.camino.isEmpty()) {
                    var tramo=pe.edu.pucp.sisrap.planificador.dominio.modelo.DistanciaReticula.trayectoTemporal(
                            plan.posicion,plan.destinoActual,plan.posicionAnterior,instanteEvento(plan),
                            plan.velocidadKmh,plan.distanciaNodoKm,bloqueados,calendarioBloqueos,plan.ancho,plan.alto);
                    plan.salidasCamino.clear();
                    if (tramo.isEmpty()) {
                        plan.creditoHoras = 0;
                        cancelarRutaProgramada(plan);
                        if (!plan.sinRutaDisponible) {
                            plan.sinRutaDisponible = true;
                            programarPlanificacionInmediata();
                        }
                        break;
                    }
                    plan.sinRutaDisponible = false;
                    plan.camino.addAll(tramo.get().nodos());
                    plan.salidasCamino.addAll(tramo.get().salidas());
                    programarRutaVisual(plan);
                }
                LocalDateTime inicioMovimiento = plan.salidasCamino.peekFirst();
                if(inicioMovimiento != null) {
                    LocalDateTime disponible=instanteEvento(plan);
                    if(inicioMovimiento.isAfter(disponible)) {
                        if(inicioMovimiento.isAfter(reloj)) { plan.creditoHoras=0; break; }
                        double espera=JornadaOperativa.horasEfectivas(disponible,inicioMovimiento);
                        plan.creditoHoras=Math.max(0,plan.creditoHoras-espera);
                    }
                }

                double horasPorNodo = plan.distanciaNodoKm / plan.velocidadKmh;
                if (plan.creditoHoras + 1e-12 < horasPorNodo) {
                    break;
                }

                Nodo siguiente = plan.camino.peekFirst();
                if (siguiente == null || !pe.edu.pucp.sisrap.planificador.dominio.modelo.DistanciaReticula.pasoTemporalPermitido(
                        plan.posicion, siguiente, plan.posicionAnterior,
                        mismaPosicion(siguiente, plan.destinoActual), instanteEvento(plan), horasPorNodo,
                        bloqueados, calendarioBloqueos)) {
                    plan.camino.clear();
                    plan.salidasCamino.clear();
                    cancelarRutaProgramada(plan);
                    programarPlanificacionInmediata();
                    continue;
                }

                plan.creditoHoras -= horasPorNodo;
                plan.camino.removeFirst();
                if(!plan.salidasCamino.isEmpty()) plan.salidasCamino.removeFirst();
                plan.posicionAnterior = plan.posicion;
                plan.posicion = siguiente;
                registrarAvanceDesdeSalida(plan);
                if (plan.reoptimizarEnSiguienteNodo) {
                    plan.reoptimizarEnSiguienteNodo = false; programarPlanificacionInmediata();
                }
                indicadores.registrarTramo(plan.idVehiculo, plan.distanciaNodoKm);
                LocalDateTime finMovimiento = instanteEvento(plan);
                registrarMovimientoRecorrido(plan, inicioMovimiento, finMovimiento, horasPorNodo);

                if (plan.camino.isEmpty() && mismaPosicion(plan.posicion, plan.destinoActual)) {
                    procesarLlegada(plan, finalizados);
                    if (finalizados.contains(plan.idVehiculo)) {
                        break;
                    }
                }
            }
            if (!finalizados.contains(plan.idVehiculo) && faseInicial != plan.fase) {
                registrarEventoRecorrido(plan, "CAMBIO_FASE");
            }
        }

        Map<String, PuntoSimulacion> posicionesFinales = new HashMap<>();
        for (String id : finalizados) {
            PlanUnidad terminado = planes.remove(id);
            if (terminado != null) {
                PuntoSimulacion posicion = new PuntoSimulacion(terminado.posicion.getX(), terminado.posicion.getY());
                if (!posicion.equals(posicionesPersistidas.get(id))) posicionesFinales.put(id, posicion);
            }
        }
        if (!posicionesFinales.isEmpty()) {
            repositorio.actualizarPosiciones(posicionesFinales);
            posicionesPersistidas.putAll(posicionesFinales);
        }
    }

    private boolean prepararDestinoSegunFase(
            PlanUnidad plan,
            List<String> finalizados) {

        return switch (plan.fase) {
            case IR_ALMACEN -> {
                plan.destinoActual = plan.almacenOrigen.getUbicacion();
                yield true;
            }
            case IR_RECOGER -> {
                plan.destinoActual = plan.origenRescate.ubicacionCarga;
                yield true;
            }
            case IR_PEDIDO -> {
                if (plan.pedidoObjetivo == null) {
                    if (plan.pedidosPendientes.isEmpty()) {
                        prepararRetornoOFinalizar(plan, finalizados);
                        yield false;
                    }
                    plan.pedidoObjetivo = plan.pedidosPendientes.removeFirst();
                }
                plan.destinoActual = plan.pedidoObjetivo.getUbicacion();
                yield true;
            }
            case RETORNANDO -> {
                plan.destinoActual = plan.almacenRetorno.getUbicacion();
                yield true;
            }
            case ATENDIENDO -> false;
        };
    }

    private void procesarLlegada(
            PlanUnidad plan,
            List<String> finalizados) {

        cancelarRutaProgramada(plan);
        plan.camino.clear();
            plan.salidasCamino.clear();
        plan.destinoActual = null;

        switch (plan.fase) {
            case IR_ALMACEN -> {
                if (!plan.stockTomado) {
                    boolean ok = repositorio.consumirStock(
                            plan.almacenOrigen.getIdAlmacen(),
                            plan.cargaInicial);
                    if (!ok) {
                        reencolarPedidos(plan);
                        repositorio.actualizarEstadoVehiculo(plan.idVehiculo, "DISPONIBLE");
                        finalizados.add(plan.idVehiculo);
                        mensajeEstado = "Ruta cancelada por stock insuficiente en "
                                + plan.almacenOrigen.getIdAlmacen();
                        proximaPlanificacionVirtual = reloj.plusMinutes(1);
                        return;
                    }
                    plan.stockTomado = true;
                }
                plan.fase = FaseUnidad.IR_PEDIDO;
                marcarSalida(plan, instanteEvento(plan));
            }
            case IR_RECOGER -> {
                CargaAveriada carga = plan.origenRescate;
                for (Pedido pedido : plan.pedidosPendientes) {
                    if (!carga.pendientes.remove(pedido)) {
                        throw new IllegalStateException(
                                "El paquete ya no está en el punto de trasvase: "
                                        + pedido.getIdPedido());
                    }
                    carga.reservados.remove(pedido.getIdPedido());
                }
                List<Pedido> trasladados = new ArrayList<>(plan.pedidosPendientes);
                List<Pedido> recogidos = repositorio.registrarTrasvase(trasladados, plan.idVehiculo);
                for (int i = 0; i < recogidos.size(); i++) {
                    envios.registrarTrasvase(plan.idVehiculo,
                            trasladados.get(i).getIdPedido(), recogidos.get(i).getIdPedido());
                }
                plan.pedidosPendientes.clear();
                plan.pedidosPendientes.addAll(recogidos);
                plan.trasvaseRestanteHoras = parametrosAverias.duracionTrasvaseHoras();
                plan.stockTomado = true;
                plan.fase = FaseUnidad.IR_PEDIDO;
                marcarSalida(plan, JornadaOperativa.avanzar(instanteEvento(plan), parametrosAverias.duracionTrasvaseHoras()));
            }
            case IR_PEDIDO -> {
                // Varias fracciones del mismo cliente se descargan en una sola parada.
                plan.entregasEnParada.clear();
                plan.entregasEnParada.add(plan.pedidoObjetivo);
                while (!plan.pedidosPendientes.isEmpty()) {
                    Pedido siguiente = plan.pedidosPendientes.peekFirst();
                    if (!mismaPosicion(siguiente.getUbicacion(),
                            plan.pedidoObjetivo.getUbicacion())
                            || !siguiente.getIdCliente().equals(
                                    plan.pedidoObjetivo.getIdCliente())) break;
                    plan.entregasEnParada.add(plan.pedidosPendientes.removeFirst());
                }
                plan.arriboParada = instanteEvento(plan);
                for (Pedido entrega : plan.entregasEnParada) {
                    repositorio.registrarArribo(entrega.getIdPedido(), plan.arriboParada);
                    envios.registrarLlegada(plan.idVehiculo, entrega.getIdPedido(),
                            plan.arriboParada, List.copyOf(plan.recorrido));
                }
                plan.fase = FaseUnidad.ATENDIENDO;
                plan.servicioRestanteHoras = plan.servicioHoras;
                if (plan.servicioRestanteHoras <= 0) {
                    for (Pedido entrega : plan.entregasEnParada) {
                        entregarPedido(entrega.getIdPedido(), instanteEvento(plan));
                    }
                    plan.entregasEnParada.clear();
                    plan.pedidoObjetivo = null;
                    prepararDespuesDeEntrega(plan, finalizados);
                }
            }
            case RETORNANDO -> finalizarPlan(plan, finalizados);
            case ATENDIENDO -> {
                // No aplica.
            }
        }
    }

    private void prepararDespuesDeEntrega(
            PlanUnidad plan,
            List<String> finalizados) {
        if (!plan.pedidosPendientes.isEmpty()) {
            plan.fase = FaseUnidad.IR_PEDIDO;
            plan.destinoActual = null;
            return;
        }
        prepararRetornoOFinalizar(plan, finalizados);
    }

    private void prepararRetornoOFinalizar(
            PlanUnidad plan,
            List<String> finalizados) {
        if(plan.incluirRetorno) {
            ContextoPlanificacion c=repositorio.cargarContexto(perfil,reloj,fechaHoraFinOperativa()).contexto();
            Almacen elegido=null; LocalDateTime mejor=null;
            for(Almacen a:c.getAlmacenes()) {
                if(!a.tieneStockDisponible()) continue;
                var t=pe.edu.pucp.sisrap.planificador.dominio.modelo.DistanciaReticula.trayectoTemporal(
                        plan.posicion,a.getUbicacion(),plan.posicionAnterior,reloj,plan.velocidadKmh,
                        plan.distanciaNodoKm,bloqueados,calendarioBloqueos,plan.ancho,plan.alto);
                if(t.isPresent() && (mejor==null || t.get().llegada().isBefore(mejor))) {
                    elegido=a;mejor=t.get().llegada();
                }
            }
            if(elegido!=null) plan.almacenRetorno=elegido;
        }
        if (plan.incluirRetorno
                && !mismaPosicion(plan.posicion, plan.almacenRetorno.getUbicacion())) {
            plan.fase = FaseUnidad.RETORNANDO;
            plan.destinoActual = null;
            return;
        }
        finalizarPlan(plan, finalizados);
    }

    private void finalizarPlan(
            PlanUnidad plan,
            List<String> finalizados) {
        cancelarRutaProgramada(plan);
        if (plan.retornoMantenimiento) {
            reencolarPedidos(plan);
            if (plan.stockTomado) repositorio.devolverStock(plan.almacenRetorno.getIdAlmacen(), plan.cantidadNoEntregada());
        } else repositorio.actualizarEstadoVehiculo(plan.idVehiculo, "DISPONIBLE");
        finalizados.add(plan.idVehiculo);
        ultimoEstadoSupervisorSla.remove(plan.idVehiculo);
        ultimaReoptimizacionSla.remove(plan.idVehiculo);
        proximaPlanificacionVirtual = reloj;
        firmaUltimaPlanificacion = null;
    }

    /** Reconstruye el instante virtual del evento dentro del tick de simulación. */
    private LocalDateTime instanteEvento(PlanUnidad plan) {
        LocalDateTime estimado = JornadaOperativa.retroceder(reloj, Math.max(0.0, plan.creditoHoras));
        return estimado.isBefore(configuracion.fechaHoraInicio())
                ? configuracion.fechaHoraInicio() : estimado;
    }

    private void persistirPosiciones() {
        if (planes.isEmpty()) {
            return;
        }
        Map<String, PuntoSimulacion> posiciones = new HashMap<>();
        for (PlanUnidad plan : planes.values()) {
            PuntoSimulacion posicion = new PuntoSimulacion(plan.posicion.getX(), plan.posicion.getY());
            if (!posicion.equals(posicionesPersistidas.get(plan.idVehiculo)))
                posiciones.put(plan.idVehiculo, posicion);
        }
        if (!posiciones.isEmpty()) {
            repositorio.actualizarPosiciones(posiciones);
            posicionesPersistidas.putAll(posiciones);
        }
    }

    private void finalizar(boolean natural, String mensaje) {
        registrarEstadoRecorrido("FIN");
        vaciarRecorridos();
        if (!colaPersistenciaRecorridos.esperarHastaVacio(1_500L)) {
            LOG.warn("Corrida {} finalizada con {} puntos del historial todavía en cola",
                    idSimulacion, colaPersistenciaRecorridos.registrosPendientes());
        }
        // Cierre de observación: los pedidos, las cargas y los vehículos conservan
        // exactamente el estado físico del instante de corte. Una reasignación
        // solamente ocurre si hubo una operación logística real de reasignación.
        // La siguiente corrida regenerará su flota y limpiará datos operativos
        // después de archivar la ejecución actual.
        cerrarVistaEnvios();
        planes.clear();
        cacheDisponibilidadesRiesgo.clear();
        cargasAveriadas.clear();
        entregasEnCliente.clear();

        estado = natural ? EstadoSimulacion.FINALIZADA : EstadoSimulacion.DETENIDA;
        mensajeEstado = mensaje;

        long tiempoMs = Math.max(
                0L,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - nanoInicioReal));

        repositorio.finalizarEjecucion(
                idSimulacion,
                estado,
                reloj,
                tiempoMs);

        /*
         * El propietario se libera automáticamente al terminar la ejecución.
         * No existe lease ni endpoint público de liberación.
         */
        control.liberarInternamente();
        publicarSnapshot(true);
    }

    private void fallar(Throwable error) {
        if (estado == EstadoSimulacion.DETENIDA
                || estado == EstadoSimulacion.FINALIZADA
                || estado == EstadoSimulacion.ERROR) {
            return;
        }

        try {
            registrarEstadoRecorrido("ERROR");
            vaciarRecorridos();
        } catch (Exception ignored) {
            // El registro de error no debe ocultar el error original.
        }
        cerrarVistaEnvios();
        estado = EstadoSimulacion.ERROR;
        mensajeEstado = "Error de simulación: " + mensaje(error);

        try {
            // Ante un error se archiva el último estado consistente conocido;
            // los pedidos no se marcan artificialmente como reasignados.
            planes.clear();
            cacheDisponibilidadesRiesgo.clear();
            cargasAveriadas.clear();
            entregasEnCliente.clear();

            if (idSimulacion != null) {
                long tiempoMs = Math.max(
                        0L,
                        TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - nanoInicioReal));
                repositorio.finalizarEjecucion(
                        idSimulacion,
                        estado,
                        reloj,
                        tiempoMs);
            }
        } catch (Exception ignored) {
            // Se conserva el error original en mensajeEstado.
        } finally {
            /*
             * Ante un error, el control también se libera para no bloquear
             * futuras ejecuciones.
             */
            control.liberarInternamente();
        }

        publicarSnapshot(true);
    }

    /** Registra cada nodo alcanzado, no solamente el último plan generado. */
    private void registrarEventoRecorrido(PlanUnidad plan, String evento) {
        registrarPuntoRecorrido(plan.idVehiculo, reloj, plan.posicion.getX(),
                plan.posicion.getY(), "EN_RUTA", plan.fase.name(), evento,
                plan.stockTomado ? plan.cantidadNoEntregada() : 0,
                plan.pedidoObjetivo == null ? null : plan.pedidoObjetivo.getIdPedido(), 0, false);
    }

    private void registrarMovimientoRecorrido(PlanUnidad plan, LocalDateTime inicioMovimiento,
                                              LocalDateTime finMovimiento, double horasPorNodo) {
        long secuencia = secuenciasVisuales.merge(plan.idVehiculo, 1L, Long::sum);
        // La salida viene del calendario temporal del trayecto. Solo se usa
        // el cálculo inverso como salvaguarda si no existe una salida asociada.
        LocalDateTime inicio = inicioMovimiento;
        if (inicio == null || inicio.isAfter(finMovimiento)) {
            long duracionNanos = Math.max(1L, Math.round(horasPorNodo * NANOS_POR_HORA));
            inicio = finMovimiento.minusNanos(duracionNanos);
        }
        movimientosPendientesPublicacion.add(new LoteMovimientosVehiculo.Movimiento(
                plan.idVehiculo,
                secuencia,
                new PuntoSimulacion(plan.posicionAnterior.getX(), plan.posicionAnterior.getY()),
                new PuntoSimulacion(plan.posicion.getX(), plan.posicion.getY()),
                inicio,
                finMovimiento));

        registrarPuntoRecorrido(plan.idVehiculo, finMovimiento, plan.posicion.getX(),
                plan.posicion.getY(), "EN_RUTA", plan.fase.name(), "MOVIMIENTO",
                plan.stockTomado ? plan.cantidadNoEntregada() : 0,
                plan.pedidoObjetivo == null ? null : plan.pedidoObjetivo.getIdPedido(),
                plan.distanciaNodoKm, true);
    }

    /** Conserva estados en reposo, tiempos de servicio, mantenimiento y cambios de plan. */
    private void registrarEstadoRecorrido(String evento) {
        if (idSimulacion == null || reloj == null) return;
        registrarEstadoRecorrido(evento, repositorio.cargarVehiculosPersistidos());
    }

    private void registrarEstadoRecorrido(String evento, Map<String, VehiculoPersistido> vehiculos) {
        if (idSimulacion == null || reloj == null) return;
        for (VehiculoPersistido vehiculo : vehiculos.values()) {
            PlanUnidad plan = planes.get(vehiculo.idVehiculo());
            CargaAveriada averiada = cargasAveriadas.get(vehiculo.idVehiculo());
            int x = plan == null ? vehiculo.x() : plan.posicion.getX();
            int y = plan == null ? vehiculo.y() : plan.posicion.getY();
            String fase = plan != null ? plan.fase.name()
                    : averiada != null ? "AVERIADO" : vehiculo.estado();
            int carga = plan != null ? (plan.stockTomado ? plan.cantidadNoEntregada() : 0)
                    : averiada != null && !averiada.trasladadaAlCentral
                        ? averiada.pendientes.stream().mapToInt(Pedido::getCantidadQq).sum() : 0;
            Long objetivo = plan == null || plan.pedidoObjetivo == null
                    ? null : plan.pedidoObjetivo.getIdPedido();
            registrarPuntoRecorrido(vehiculo.idVehiculo(), reloj, x, y,
                    plan != null && !plan.retornoMantenimiento ? "EN_RUTA" : vehiculo.estado(),
                    fase, evento, carga, objetivo, 0, false);
        }
    }

    private void registrarPuntoRecorrido(String vehiculo, LocalDateTime instante, int x, int y,
                                        String estado, String fase, String evento,
                                        int carga, Long objetivo, double distancia, boolean movimiento) {
        RecorridoVehiculo.Punto anterior = ultimosPuntos.get(vehiculo);
        if (anterior != null) {
            if (instante.isBefore(anterior.instante())) instante = anterior.instante();
            boolean igual = anterior.x() == x && anterior.y() == y
                    && anterior.estado().equals(estado) && anterior.fase().equals(fase)
                    && anterior.cargaPaquetes() == carga
                    && java.util.Objects.equals(anterior.pedidoObjetivo(), objetivo);
            long intervaloReposoMin = configuracion != null
                    && configuracion.escenario() == EscenarioSimulacion.COLAPSO_LOGISTICO
                    ? 60 : INTERVALO_PUNTO_ESTACIONARIO_MIN;
            boolean reciente = java.time.Duration.between(anterior.instante(), instante)
                    .toMinutes() < intervaloReposoMin;
            if (!movimiento && "ESTADO".equals(evento) && igual && reciente) return;
        }
        RecorridoVehiculo.Punto punto = new RecorridoVehiculo.Punto(instante, x, y,
                estado, fase, evento, Math.max(0, carga), objetivo, distancia);
        ultimosPuntos.put(vehiculo, punto);
        registrosRecorrido.add(new RecorridoVehiculo.Registro(vehiculo, punto));
        if (registrosRecorrido.size() >= MAX_LOTE_RECORRIDO) vaciarRecorridos();
    }

    /**
     * Entrega el historial a una cola independiente. La simulación no espera
     * conexiones, escrituras ni commits de MySQL para continuar avanzando.
     */
    private void vaciarRecorridos() {
        if (idSimulacion == null) return;
        long pendientesActuales = colaPersistenciaRecorridos.registrosPendientes();
        if (registrosRecorrido.isEmpty()) {
            if (pendientesActuales < 20_000L && advertenciaRecorrido != null
                    && advertenciaRecorrido.startsWith("Historial de vehículos en cola")) {
                advertenciaRecorrido = null;
            }
            return;
        }
        long ahora = System.nanoTime();
        if (ahora < nanoProximoReintentoRecorrido) return;
        try {
            colaPersistenciaRecorridos.encolar(idSimulacion, registrosRecorrido);
            registrosRecorrido.clear();
            nanoProximoReintentoRecorrido = 0L;
            long pendientes = colaPersistenciaRecorridos.registrosPendientes();
            advertenciaRecorrido = pendientes >= 20_000L
                    ? "Historial de vehículos en cola de persistencia (" + pendientes + " puntos)"
                    : null;
        } catch (RuntimeException e) {
            nanoProximoReintentoRecorrido = ahora + REINTENTO_RECORRIDO_NS;
            if (nanoUltimoLogErrorRecorrido == 0L
                    || ahora - nanoUltimoLogErrorRecorrido >= LOG_RECORRIDO_NS) {
                LOG.error("Corrida {}: no se pudo encolar el historial de {} puntos; "
                                + "se conservará en el motor para reintento",
                        idSimulacion, registrosRecorrido.size(), e);
                nanoUltimoLogErrorRecorrido = ahora;
            }
            advertenciaRecorrido = "Aviso: historial de vehículos pendiente de encolar ("
                    + registrosRecorrido.size() + " puntos)";
        }
    }

    private static VehiculoSnapshot conTipoAveria(
            VehiculoSnapshot vehiculo, TipoAveria tipoAveria) {
        return new VehiculoSnapshot(
                vehiculo.idVehiculo(), vehiculo.estado(), vehiculo.x(), vehiculo.y(),
                vehiculo.pedidoObjetivo(), vehiculo.caminoActual(),
                vehiculo.capacidadPaquetes(), vehiculo.cargaActualPaquetes(),
                vehiculo.cargaPorRecogerPaquetes(), vehiculo.entregasPendientes(),
                vehiculo.xVisual(), vehiculo.yVisual(), vehiculo.secuenciaMovimiento(),
                vehiculo.movimientosRecientes(), vehiculo.horaSalida(),
                vehiculo.horaLlegadaEstimada(), vehiculo.distanciaRecorridaKm(),
                vehiculo.distanciaPorRecorrerKm(), tipoAveria);
    }

    /**
     * Construye una orden de ruta completa a partir del calendario de salidas.
     * Cada tramo se divide en intervalos de movimiento continuo para que el
     * navegador mantenga el vehículo quieto durante el refrigerio reglamentario.
     */
    private void programarRutaVisual(PlanUnidad plan) {
        if (idSimulacion == null || plan == null) return;
        List<Nodo> nodos = new ArrayList<>(plan.camino.size() + 1);
        nodos.add(plan.posicion);
        nodos.addAll(plan.camino);
        List<LocalDateTime> salidas = new ArrayList<>(plan.salidasCamino);
        List<LoteRutasProgramadas.TramoProgramado> tramos = new ArrayList<>();
        int cantidad = Math.min(nodos.size() - 1, salidas.size());
        long secuencia = 1L;
        for (int i = 0; i < cantidad; i++) {
            LocalDateTime inicio = salidas.get(i);
            if (inicio == null) continue;
            Nodo origen = nodos.get(i);
            Nodo destino = nodos.get(i + 1);
            secuencia = agregarTramosVisuales(
                    tramos, secuencia, origen, destino, inicio,
                    plan.velocidadKmh, plan.distanciaNodoKm);
        }
        publicarRutaVisual(plan.idVehiculo, posicionVisualActual(plan), !tramos.isEmpty(), tramos);
    }

    /**
     * Divide un desplazamiento si atraviesa el refrigerio. Cada fragmento se
     * mueve a velocidad constante; entre fragmentos el navegador conserva el
     * último punto, reproduciendo la pausa sin interpolar a través de ella.
     */
    private long agregarTramosVisuales(
            List<LoteRutasProgramadas.TramoProgramado> destino,
            long secuenciaInicial,
            Nodo origen,
            Nodo fin,
            LocalDateTime salida,
            double velocidadKmh,
            double distanciaKm) {
        if (velocidadKmh <= 0 || distanciaKm <= 0) return secuenciaInicial;

        final double nanosPorHora = 3_600_000_000_000.0;
        double horasTotales = distanciaKm / velocidadKmh;
        double horasRestantes = horasTotales;
        double fraccionInicial = 0.0;
        LocalDateTime cursor = JornadaOperativa.avanzar(salida, 0.0);
        long secuencia = secuenciaInicial;
        int guardia = 0;

        while (horasRestantes > 1e-12 && guardia++ < 8) {
            cursor = JornadaOperativa.avanzar(cursor, 0.0);
            LocalDateTime turno = JornadaOperativa.inicioTurno(cursor);
            LocalDateTime inicioComida = JornadaOperativa.inicioRefrigerio(turno);
            LocalDateTime limite = cursor.isBefore(inicioComida)
                    ? inicioComida : JornadaOperativa.finTurno(turno);
            long disponiblesNanos = java.time.Duration.between(cursor, limite).toNanos();
            if (disponiblesNanos <= 0) {
                LocalDateTime siguiente = JornadaOperativa.avanzar(cursor, 0.0);
                if (siguiente.equals(cursor)) break;
                cursor = siguiente;
                continue;
            }

            long necesariosNanos = Math.max(1L, Math.round(horasRestantes * nanosPorHora));
            long consumidosNanos = Math.min(disponiblesNanos, necesariosNanos);
            LocalDateTime termina = cursor.plusNanos(consumidosNanos);
            double horasMovimiento = consumidosNanos / nanosPorHora;
            double fraccionFinal = Math.min(1.0,
                    fraccionInicial + horasMovimiento / horasTotales);

            LoteRutasProgramadas.PuntoRutaVisual puntoInicio = interpolarPuntoRuta(
                    origen, fin, fraccionInicial);
            LoteRutasProgramadas.PuntoRutaVisual puntoFin = interpolarPuntoRuta(
                    origen, fin, fraccionFinal);
            double distanciaFragmento = distanciaKm * (fraccionFinal - fraccionInicial);
            if (distanciaFragmento > 1e-12 && termina.isAfter(cursor)) {
                destino.add(new LoteRutasProgramadas.TramoProgramado(
                        secuencia++, puntoInicio, puntoFin, cursor, termina,
                        velocidadKmh, distanciaFragmento));
            }

            fraccionInicial = fraccionFinal;
            horasRestantes = Math.max(0.0, horasTotales * (1.0 - fraccionInicial));
            cursor = termina;
        }

        if (horasRestantes > 1e-9) {
            throw new IllegalStateException("No se pudo construir el calendario visual del tramo "
                    + origen.getX() + "," + origen.getY() + " -> " + fin.getX() + "," + fin.getY());
        }
        return secuencia;
    }

    private static LoteRutasProgramadas.PuntoRutaVisual interpolarPuntoRuta(
            Nodo origen, Nodo destino, double fraccion) {
        double p = Math.max(0.0, Math.min(1.0, fraccion));
        return new LoteRutasProgramadas.PuntoRutaVisual(
                origen.getX() + (destino.getX() - origen.getX()) * p,
                origen.getY() + (destino.getY() - origen.getY()) * p);
    }

    /** Posición fraccionaria actual, incluso si la orden debe cancelarse a mitad de arco. */
    private static LoteRutasProgramadas.PuntoRutaVisual posicionVisualActual(PlanUnidad plan) {
        double x = plan.posicion.getX();
        double y = plan.posicion.getY();
        Nodo siguiente = plan.camino.peekFirst();
        double horasPorTramo = plan.velocidadKmh > 0
                ? plan.distanciaNodoKm / plan.velocidadKmh : 0.0;
        if (siguiente != null && horasPorTramo > 0 && plan.creditoHoras > 0) {
            double fraccion = Math.max(0.0, Math.min(1.0, plan.creditoHoras / horasPorTramo));
            x += (siguiente.getX() - x) * fraccion;
            y += (siguiente.getY() - y) * fraccion;
        }
        return new LoteRutasProgramadas.PuntoRutaVisual(x, y);
    }

    /** Invalida cualquier ruta visual antigua tras una parada o cambio de plan. */
    private void cancelarRutaProgramada(PlanUnidad plan) {
        if (plan == null) return;
        publicarRutaVisual(plan.idVehiculo, posicionVisualActual(plan), false, List.of());
    }

    private void publicarRutaVisual(String idVehiculo,
                                    LoteRutasProgramadas.PuntoRutaVisual posicionActual,
                                    boolean activa,
                                    List<LoteRutasProgramadas.TramoProgramado> tramos) {
        if (idSimulacion == null || idVehiculo == null || posicionActual == null) return;
        long revision = revisionesRutasVisuales.merge(idVehiculo, 1L, Long::sum);
        LoteRutasProgramadas.RutaProgramada ruta = new LoteRutasProgramadas.RutaProgramada(
                idVehiculo,
                revision,
                posicionActual,
                activa,
                tramos);
        rutasVisualesPendientes.put(idVehiculo, ruta);
    }

    /** Envía solo la última revisión pendiente por vehículo; no crea backlog. */
    private void publicarRutasProgramadasPendientes() {
        if (idSimulacion == null || rutasVisualesPendientes.isEmpty()) return;
        List<LoteRutasProgramadas.RutaProgramada> rutas =
                List.copyOf(rutasVisualesPendientes.values());
        rutasVisualesPendientes.clear();
        sse.publicarRutasProgramadas(new LoteRutasProgramadas(
                idSimulacion, reloj, Instant.now().toEpochMilli(), factorTemporalInterno, rutas));
    }

    private void publicarSnapshot(boolean forzar) {
        long ahora = System.nanoTime();
        // Los snapshots completos son costosos (consultas, indicadores y lista
        // de flota). Los movimientos viajan en lotes del registro de eventos;
        // el estado completo se renueva cada segundo. Los cambios operativos
        // siguen usando forzar=true y se notifican inmediatamente.
        if (!forzar && ahora - nanoUltimaPublicacion < NANO_SEGUNDO) return;
        if (configuracion == null || reloj == null) {
            snapshotActual = SnapshotSimulacion.detenida(ALGORITMO_OPERATIVO, perfil);
            sse.publicar(snapshotActual);
            return;
        }

        if (forzar) revisionOperativa++;

        var resumen = repositorio.resumirPedidos(
                configuracion.fechaHoraInicio(),
                configuracion.fechaHoraFin(),
                reloj);
        int cantidadBloqueos = repositorio.contarBloqueosActivos(reloj);

        List<VehiculoSnapshot> base = repositorio.cargarVehiculosSnapshot();
        Map<String, VehiculoSnapshot> porId = new LinkedHashMap<>();
        for (VehiculoSnapshot v : base) {
            porId.put(v.idVehiculo(), v);
        }

        for (PlanUnidad plan : planes.values()) {
            VehiculoSnapshot persistido = porId.get(plan.idVehiculo);
            String estadoVehiculo = persistido == null ? "EN_RUTA" : persistido.estado();
            int paquetesPendientes = plan.cantidadNoEntregada();
            int cargaActual = plan.stockTomado ? paquetesPendientes : 0;
            int porRecoger = plan.stockTomado ? 0 : paquetesPendientes;
            int capacidad = persistido == null ? 0 : persistido.capacidadPaquetes();
            // El snapshot es estado operativo, no telemetría de movimiento.
            // Se conserva una fracción aproximada solo para los indicadores de
            // distancia; la posición continua la calcula el navegador a partir
            // de los tramos programados y sus tiempos.
            double horasPorTramo = plan.distanciaNodoKm / plan.velocidadKmh;
            double fraccion = horasPorTramo > 0
                    ? Math.max(0.0, Math.min(1.0, plan.creditoHoras / horasPorTramo))
                    : 0.0;
            Nodo siguiente = plan.camino.peekFirst();
            double xVisual = plan.posicion.getX();
            double yVisual = plan.posicion.getY();
            if (siguiente != null && fraccion > 0) {
                xVisual += (siguiente.getX() - plan.posicion.getX()) * fraccion;
                yVisual += (siguiente.getY() - plan.posicion.getY()) * fraccion;
            }
            AvanceRuta avance = medirAvance(plan, fraccion);
            porId.put(
                    plan.idVehiculo,
                    new VehiculoSnapshot(
                            plan.idVehiculo,
                            estadoVehiculo,
                            plan.posicion.getX(),
                            plan.posicion.getY(),
                            plan.pedidoObjetivo == null ? null
                                    : repositorio.idPedidoVisible(plan.pedidoObjetivo.getIdPedido()),
                            plan.camino.stream()
                                    .map(n -> new PuntoSimulacion(n.getX(), n.getY()))
                                    .toList(),
                            capacidad,
                            cargaActual,
                            porRecoger,
                            plan.idsNoEntregados().size(), xVisual, yVisual,
                            secuenciasVisuales.getOrDefault(plan.idVehiculo, 0L),
                            List.of(),
                            plan.horaSalida, avance.horaLlegada(),
                            avance.recorridaKm(), avance.porRecorrerKm()));
        }

        // La severidad se transmite para toda unidad averiada, incluso si no
        // transportaba pedidos y por ello no existe una CargaAveriada asociada.
        for (AveriaVehiculo averia : averiasActivasSnapshot.values()) {
            VehiculoSnapshot vehiculo = porId.get(averia.idVehiculo());
            if (vehiculo != null && "EN_AVERIA".equals(vehiculo.estado())) {
                porId.put(vehiculo.idVehiculo(), conTipoAveria(vehiculo, averia.tipoAveria()));
            }
        }

        for (CargaAveriada carga : cargasAveriadas.values()) {
            VehiculoSnapshot averiado = porId.get(carga.averia.idVehiculo());
            if (averiado == null) continue;
            int paquetes = carga.pendientes.stream().mapToInt(Pedido::getCantidadQq).sum();
            int aBordo = carga.trasladadaAlCentral ? 0 : paquetes;
            porId.put(averiado.idVehiculo(), new VehiculoSnapshot(
                    averiado.idVehiculo(), averiado.estado(), averiado.x(), averiado.y(),
                    null, List.of(), averiado.capacidadPaquetes(), aBordo, 0,
                    carga.trasladadaAlCentral ? 0 : carga.pendientes.size(),
                    carga.averia.tipoAveria()));
        }

        // Conservar el último tramo y los metadatos de avería al terminar una ruta.
        porId.replaceAll((id, v) -> planes.containsKey(id) ? v : new VehiculoSnapshot(
                v.idVehiculo(), v.estado(), v.x(), v.y(), v.pedidoObjetivo(), v.caminoActual(),
                v.capacidadPaquetes(), v.cargaActualPaquetes(), v.cargaPorRecogerPaquetes(),
                v.entregasPendientes(), v.x(), v.y(), secuenciasVisuales.getOrDefault(id, 0L),
                List.of(), v.horaSalida(), v.horaLlegadaEstimada(),
                v.distanciaRecorridaKm(), v.distanciaPorRecorrerKm(), v.tipoAveria()));

        var indicadoresActuales = indicadores.obtener(reloj,
                new LinkedHashSet<>(planes.keySet()), resumen, true);

        snapshotActual = new SnapshotSimulacion(
                idSimulacion,
                estado,
                configuracion.escenario(),
                reloj,
                configuracion.fechaHoraInicio(),
                configuracion.fechaHoraFin(),
                ALGORITMO_OPERATIVO,
                perfil,
                resumen,
                cantidadBloqueos,
                new ArrayList<>(porId.values()),
                advertenciaRecorrido == null ? mensajeEstado
                        : (mensajeEstado == null || mensajeEstado.isBlank()
                                ? advertenciaRecorrido
                                : mensajeEstado + " | " + advertenciaRecorrido),
                indicadoresActuales,
                revisionOperativa,
                JornadaOperativa.refrigerio(reloj));

        LoteMovimientosVehiculo loteMovimientos = movimientosPendientesPublicacion.isEmpty()
                ? null
                : new LoteMovimientosVehiculo(idSimulacion,
                        List.copyOf(movimientosPendientesPublicacion));
        // Primero se difunden las órdenes de movimiento vigentes. El snapshot
        // es solo estado operativo; no determina la interpolación del vehículo.
        publicarRutasProgramadasPendientes();
        // SseSimulacion registra el historial en memoria antes de notificar.
        // La persistencia MySQL se realiza en segundo plano por lotes.
        sse.publicar(snapshotActual, loteMovimientos, forzar);
        if (loteMovimientos != null) movimientosPendientesPublicacion.clear();
        nanoUltimaPublicacion = ahora;
        renovarVistaEnvios(ahora);
    }

    /** Sin consultas recientes no se gasta tiempo del motor: la vista se construye al pedirla. */
    private void renovarVistaEnvios(long ahora) {
        if (estado != EstadoSimulacion.EJECUTANDO && estado != EstadoSimulacion.PAUSADA) return;
        if (ahora - nanoUltimaConsultaEnvios >= CONSULTA_ENVIOS_RECIENTE_NS) {
            vistaEnvios = null;
        } else if (ahora - nanoUltimaVistaEnvios >= NANO_SEGUNDO) {
            nanoUltimaVistaEnvios = ahora;
            try {
                vistaEnvios = construirVistaEnvios();
            } catch (RuntimeException e) {
                // La lista es auxiliar: un fallo al armarla no debe detener la corrida.
                LOG.error("Corrida {}: no se pudo renovar la vista de envíos", idSimulacion, e);
                vistaEnvios = null;
            }
        }
    }

    /** Conserva las horas y rutas previstas antes de vaciar los planes al terminar. */
    private void cerrarVistaEnvios() {
        try {
            refrescarEstimaciones();
        } catch (RuntimeException e) {
            LOG.error("Corrida {}: no se pudieron conservar las estimaciones de envíos", idSimulacion, e);
        }
        vistaEnvios = null;
    }

    private VistaEnvios construirVistaEnvios() {
        refrescarEstimaciones();
        return new VistaEnvios(idSimulacion, reloj, envios.construir(repositorio.listarPedidosCorrida()));
    }

    private void registrarAsignaciones(PlanUnidad plan) {
        for (Pedido pedido : plan.pedidosPendientes) {
            envios.asignar(plan.idVehiculo, pedido.getIdPedido(),
                    repositorio.idPedidoVisible(pedido.getIdPedido()), pedido.getCantidadQq());
        }
    }

    private void reencolarPedidos(PlanUnidad plan) {
        List<Long> ids = plan.idsNoEntregados();
        repositorio.reencolarPedidos(ids, reloj);
        envios.registrarReasignacion(plan.idVehiculo, ids, List.copyOf(plan.recorrido));
    }

    private void entregarPedido(long idPedido, LocalDateTime instante) {
        repositorio.entregarPedido(idPedido, instante);
        envios.registrarEntrega(idPedido, instante);
    }

    /** Actualiza la hora y la ruta prevista de lo que cada unidad aún no entrega. */
    private void refrescarEstimaciones() {
        for (PlanUnidad plan : planes.values()) {
            List<PuntoSimulacion> recorrido = List.copyOf(plan.recorrido);
            // Una unidad que retorna con carga va a mantenimiento: esos pedidos se reencolarán.
            if (plan.fase == FaseUnidad.RETORNANDO) {
                for (long id : plan.idsNoEntregados()) {
                    envios.estimar(plan.idVehiculo, id, null, recorrido, List.of(), List.of());
                }
                continue;
            }
            Nodo base = destinoPrevisto(plan);
            if (base == null) continue;

            boolean atendiendo = plan.fase == FaseUnidad.ATENDIENDO;
            double horasNodo = plan.distanciaNodoKm / plan.velocidadKmh;
            double km = atendiendo ? 0 : plan.camino.isEmpty()
                    ? EstimadorRuta.kmManhattan(plan.posicion, base, plan.distanciaNodoKm)
                    : plan.camino.size() * plan.distanciaNodoKm;
            LocalDateTime llegada = atendiendo ? reloj : EstimadorRuta.llegadaAlDestino(
                    reloj, plan.salidasCamino.peekLast(), horasNodo,
                    plan.trasvaseRestanteHoras, km, plan.velocidadKmh);

            List<PuntoSimulacion> pendiente = caminoPendiente(plan);
            List<PuntoSimulacion> tramoEstimado = new ArrayList<>();
            if (!atendiendo && plan.camino.isEmpty() && km > 0) {
                tramoEstimado.add(EstimadorRuta.punto(plan.posicion));
                EstimadorRuta.agregarOrtogonal(tramoEstimado, EstimadorRuta.punto(base));
            }

            EstimadorRuta.Parada objetivo = plan.pedidoObjetivo == null ? null : parada(plan.pedidoObjetivo);
            if (objetivo != null && !atendiendo) {
                envios.estimar(plan.idVehiculo, objetivo.idPlanificado(), llegada,
                        recorrido, pendiente, List.copyOf(tramoEstimado));
            }
            double horasEnBase = atendiendo ? plan.servicioRestanteHoras
                    : plan.fase == FaseUnidad.IR_RECOGER ? parametrosAverias.duracionTrasvaseHoras()
                    : objetivo != null ? plan.servicioHoras : 0;
            var estimadas = EstimadorRuta.estimarParadas(llegada, base, objetivo, horasEnBase,
                    tramoEstimado, plan.pedidosPendientes.stream().map(MotorSimulacion::parada).toList(),
                    plan.servicioHoras, plan.distanciaNodoKm, plan.velocidadKmh);
            for (var estimada : estimadas) {
                envios.estimar(plan.idVehiculo, estimada.idPlanificado(), estimada.llegada(),
                        recorrido, pendiente, estimada.ruta());
            }
        }
    }

    private static EstimadorRuta.Parada parada(Pedido pedido) {
        return new EstimadorRuta.Parada(pedido.getIdPedido(), pedido.getUbicacion(), pedido.getIdCliente());
    }

    /** Tramo en curso desde la posición de la unidad, solo con sus esquinas. */
    private static List<PuntoSimulacion> caminoPendiente(PlanUnidad plan) {
        if (plan.camino.isEmpty()) return List.of();
        List<PuntoSimulacion> ruta = new ArrayList<>();
        ruta.add(EstimadorRuta.punto(plan.posicion));
        for (Nodo nodo : plan.camino) EstimadorRuta.agregarNodo(ruta, EstimadorRuta.punto(nodo));
        return List.copyOf(ruta);
    }

    /** Lo que se publica de la ruta de una unidad: siempre hacia su destino inmediato. */
    private record AvanceRuta(LocalDateTime horaLlegada, Double recorridaKm, Double porRecorrerKm) { }

    /**
     * Mide la ruta con el reloj simulado y la velocidad de la unidad. Mientras
     * descarga, la unidad ya llegó: se informa su arribo real.
     *
     * @param fraccion avance sobre el tramo en curso, entre 0 y 1
     */
    private AvanceRuta medirAvance(PlanUnidad plan, double fraccion) {
        Double recorrida = plan.horaSalida == null ? null
                : EstimadorRuta.redondearKm(plan.kmDesdeSalida + fraccion * plan.distanciaNodoKm);
        if (plan.fase == FaseUnidad.ATENDIENDO) {
            return new AvanceRuta(plan.arriboParada, recorrida, 0.0);
        }
        Nodo destino = destinoPrevisto(plan);
        if (destino == null) return new AvanceRuta(null, recorrida, null);

        double pendiente = plan.camino.isEmpty()
                ? EstimadorRuta.kmManhattan(plan.posicion, destino, plan.distanciaNodoKm)
                : (plan.camino.size() - fraccion) * plan.distanciaNodoKm;
        LocalDateTime llegada = EstimadorRuta.llegadaAlDestino(
                reloj, plan.salidasCamino.peekLast(), plan.distanciaNodoKm / plan.velocidadKmh,
                plan.trasvaseRestanteHoras, pendiente, plan.velocidadKmh);
        return new AvanceRuta(llegada, recorrida, EstimadorRuta.redondearKm(pendiente));
    }

    /** Destino inmediato, también en el instante en que aún no se calculó el tramo. */
    private Nodo destinoPrevisto(PlanUnidad plan) {
        if (plan.destinoActual != null) return plan.destinoActual;
        return switch (plan.fase) {
            case IR_ALMACEN -> plan.almacenOrigen.getUbicacion();
            case IR_RECOGER -> plan.origenRescate == null ? null : plan.origenRescate.ubicacionCarga;
            case RETORNANDO -> plan.almacenRetorno.getUbicacion();
            case ATENDIENDO -> plan.posicion;
            case IR_PEDIDO -> {
                Pedido siguiente = plan.pedidoObjetivo != null
                        ? plan.pedidoObjetivo : plan.pedidosPendientes.peekFirst();
                yield siguiente == null ? null : siguiente.getUbicacion();
            }
        };
    }

    private void marcarSalida(PlanUnidad plan, LocalDateTime instante) {
        plan.horaSalida = instante;
        plan.kmDesdeSalida = 0;
        plan.recorrido.clear();
        plan.recorrido.add(EstimadorRuta.punto(plan.posicion));
        envios.registrarSalida(plan.idVehiculo, plan.idsNoEntregados(), instante);
    }

    private void registrarAvanceDesdeSalida(PlanUnidad plan) {
        if (plan.horaSalida == null) return;
        plan.kmDesdeSalida += plan.distanciaNodoKm;
        EstimadorRuta.agregarNodo(plan.recorrido, EstimadorRuta.punto(plan.posicion));
    }

    private void exigirEstado(EstadoSimulacion requerido, String mensaje) {
        if (estado != requerido) {
            throw new ConflictoSimulacionException(mensaje);
        }
    }

    private static boolean mismaPosicion(Nodo a, Nodo b) {
        return a.getX() == b.getX() && a.getY() == b.getY();
    }

    private static String clave(Nodo nodo) {
        return nodo.getX() + "," + nodo.getY();
    }

    private static String mensaje(Throwable error) {
        String m = error.getMessage();
        return m == null || m.isBlank() ? error.getClass().getSimpleName() : m;
    }

    private enum FaseUnidad {
        IR_ALMACEN,
        IR_RECOGER,
        IR_PEDIDO,
        ATENDIENDO,
        RETORNANDO
    }

    private static final class CargaAveriada {
        private final AveriaVehiculo averia;
        private final PlanUnidad planSuspendido;
        private final List<Pedido> pendientes = new ArrayList<>();
        private final Map<Long, String> reservados = new HashMap<>();
        private Nodo ubicacionCarga;
        private boolean trasladadaAlCentral;

        private CargaAveriada(AveriaVehiculo averia, PlanUnidad plan, Nodo ubicacion) {
            this.averia = averia;
            this.planSuspendido = plan;
            this.ubicacionCarga = ubicacion;
            if (plan.pedidoObjetivo != null) pendientes.add(plan.pedidoObjetivo);
            pendientes.addAll(plan.pedidosPendientes);
        }
    }

    private static final class EntregaEnCliente {
        private final long idPedido;
        private double horasRestantes;

        private EntregaEnCliente(long idPedido, double horasRestantes) {
            this.idPedido = idPedido;
            this.horasRestantes = horasRestantes;
        }
    }

    private static final class PlanUnidad {
        private final String idVehiculo;
        private final Almacen almacenOrigen;
        private Almacen almacenRetorno;
        private final Deque<Pedido> pedidosPendientes;
        private double velocidadKmh;
        private final double distanciaNodoKm;
        private final double servicioHoras;
        private final boolean servicioDentroPlazo;
        private final boolean incluirRetorno;
        private final int ancho;
        private final int alto;
        private final int cargaInicial;
        private LocalDateTime disponibleHasta;
        private CargaAveriada origenRescate;

        private Nodo posicion;
        // Nodo usado para entrar al último punto de la red; permite vuelta en U.
        private Nodo posicionAnterior;
        private FaseUnidad fase = FaseUnidad.IR_ALMACEN;
        private Nodo destinoActual;
        private Pedido pedidoObjetivo;
        private final List<Pedido> entregasEnParada = new ArrayList<>();
        private final Deque<Nodo> camino = new ArrayDeque<>();
        private boolean sinRutaDisponible;
        private final Deque<LocalDateTime> salidasCamino = new ArrayDeque<>();
        private double creditoHoras;
        private double trasvaseRestanteHoras;
        private boolean retornoMantenimiento;
        private boolean reoptimizarEnSiguienteNodo;
        private double servicioRestanteHoras;
        private boolean stockTomado;
        private LocalDateTime horaSalida;
        private double kmDesdeSalida;
        private LocalDateTime arriboParada;
        private final List<PuntoSimulacion> recorrido = new ArrayList<>();

        private PlanUnidad(
                String idVehiculo,
                Almacen almacenOrigen,
                Almacen almacenRetorno,
                Deque<Pedido> pedidosPendientes,
                double velocidadKmh,
                double distanciaNodoKm,
                double servicioHoras,
                boolean servicioDentroPlazo,
                boolean incluirRetorno,
                int ancho,
                int alto,
                int cargaInicial,
                Nodo posicion) {
            this.idVehiculo = idVehiculo;
            this.almacenOrigen = almacenOrigen;
            this.almacenRetorno = almacenRetorno;
            this.pedidosPendientes = pedidosPendientes;
            this.velocidadKmh = velocidadKmh;
            this.distanciaNodoKm = distanciaNodoKm;
            this.servicioHoras = servicioHoras;
            this.servicioDentroPlazo = servicioDentroPlazo;
            this.incluirRetorno = incluirRetorno;
            this.ancho = ancho;
            this.alto = alto;
            this.cargaInicial = cargaInicial;
            this.posicion = posicion;
        }

        private static PlanUnidad desde(Ruta ruta, ContextoPlanificacion contexto) {
            Deque<Pedido> pedidos = new ArrayDeque<>(ruta.getSecuenciaPedidos());
            int carga = ruta.getSecuenciaPedidos().stream()
                    .mapToInt(Pedido::getCantidadQq)
                    .sum();
            Nodo actual = ruta.getVehiculo().getPosicionActual();
            if (actual == null) {
                actual = ruta.getAlmacenOrigen().getUbicacion();
            }
            PlanUnidad plan = new PlanUnidad(
                    ruta.getVehiculo().getIdVehiculo(),
                    ruta.getAlmacenOrigen(),
                    ruta.getAlmacenRetorno(),
                    pedidos,
                    ruta.getVehiculo().getVelocidadKmh(),
                    contexto.reglas().distanciaNodoKm(),
                    contexto.reglas().servicioHoras(),
                    contexto.reglas().servicioDentroPlazo(),
                    contexto.reglas().incluirRetorno(),
                    contexto.reglas().anchoCiudad(),
                    contexto.reglas().altoCiudad(),
                    carga,
                    new Nodo(actual.getX(), actual.getY()));
            plan.disponibleHasta = contexto.disponibleHasta().get(plan.idVehiculo);
            return plan;
        }

        private static PlanUnidad desdeRescate(Vehiculo vehiculo, CargaAveriada carga,
                List<Pedido> pedidos, ContextoPlanificacion contexto) {
            int cantidad = pedidos.stream().mapToInt(Pedido::getCantidadQq).sum();
            PlanUnidad plan = new PlanUnidad(vehiculo.getIdVehiculo(),
                    carga.planSuspendido.almacenOrigen,
                    carga.planSuspendido.almacenRetorno, new ArrayDeque<>(pedidos),
                    vehiculo.getVelocidadKmh(), contexto.reglas().distanciaNodoKm(),
                    contexto.reglas().servicioHoras(), contexto.reglas().servicioDentroPlazo(),
                    contexto.reglas().incluirRetorno(),
                    contexto.reglas().anchoCiudad(), contexto.reglas().altoCiudad(),
                    cantidad, vehiculo.getPosicionActual());
            plan.origenRescate = carga;
            plan.disponibleHasta = contexto.disponibleHasta().get(plan.idVehiculo);
            plan.fase = FaseUnidad.IR_RECOGER;
            return plan;
        }

        private List<Long> idsNoEntregados() {
            List<Long> ids = new ArrayList<>();
            if (pedidoObjetivo != null) ids.add(pedidoObjetivo.getIdPedido());
            for (Pedido p : entregasEnParada) {
                if (pedidoObjetivo != p) ids.add(p.getIdPedido());
            }
            for (Pedido p : pedidosPendientes) ids.add(p.getIdPedido());
            return ids;
        }

        private int cantidadNoEntregada() {
            int cantidad = pedidoObjetivo == null ? 0 : pedidoObjetivo.getCantidadQq();
            for (Pedido p : entregasEnParada) {
                if (pedidoObjetivo != p) cantidad += p.getCantidadQq();
            }
            for (Pedido p : pedidosPendientes) cantidad += p.getCantidadQq();
            return cantidad;
        }
    }

    public static final class ConflictoSimulacionException extends RuntimeException {
        public ConflictoSimulacionException(String mensaje) {
            super(mensaje);
        }
    }
}
