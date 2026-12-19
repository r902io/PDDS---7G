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
import java.util.HashSet;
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
    /** Revisión global de la cola: los eventos reales siguen provocando una ejecución inmediata. */
    private static final int INTERVALO_PLANIFICACION_MIN = 5;
    /** Reintento corto solo cuando quedan pedidos y no había vehículos utilizables. */
    private static final int INTERVALO_REINTENTO_PENDIENTES_MIN = 5;
    /** El supervisor es diagnóstico/preventivo ligero; no debe repetirse por cada evento SSE/operativo. */
    private static final int INTERVALO_SUPERVISION_SLA_MIN = 5;
    private static final int MAX_PEDIDOS_SUPERVISION = 80;
    /** Semilla futura voraz, sin ejecutar un segundo algoritmo genético. */
    private static final long PRESUPUESTO_ANTICIPO_NS = TimeUnit.MILLISECONDS.toNanos(40);
    /** Límite de evaluaciones extra por ruta para no monopolizar el hilo del motor. */
    private static final int MAX_CANDIDATOS_REOPTIMIZACION_RUTA = 24;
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
    /** Evita repetir el mismo diagnóstico en cada tick si falta la línea de custodia. */
    private final Set<String> entregasSinRegistroAdvertidas = new HashSet<>();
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
    private LocalDateTime proximaSupervisionSla;
    private String mensajeEstado;
    private boolean primerIncumplimientoRegistrado;
    private LocalDate fechaDemandaAnticipada;
    private LocalDateTime turnoAnticipado;
    private record ClavePedidoAnticipado(String cliente, int x, int y, int cantidad,
                                         pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad prioridad,
                                         LocalDateTime llegada, int horasLimite) { }
    private Map<ClavePedidoAnticipado, Integer> ordenAnticipado = Map.of();
    private Map<ClavePedidoAnticipado, String> vehiculoAnticipado = Map.of();
    private String firmaUltimaPlanificacion;
    /** Nueva demanda operativa pendiente de comparar contra asignaciones activas. */
    private boolean replanificacionPorNuevaDemandaPendiente;
    /** Fragmentos aún pendientes que pueden sustituir carga genérica en vehículos en ruta. */
    private final List<Pedido> pedidosPendientesReplanificacion = new ArrayList<>();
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
        entregasSinRegistroAdvertidas.clear();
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

        mensajeEstado = nuevaConfiguracion.escenario() == EscenarioSimulacion.OPERACION_DIARIA
                ? "Operación diaria iniciada. Reloj operativo en tiempo real."
                : "Simulación iniciada: " + nuevaConfiguracion.escenario().name()
                        + " (duración real objetivo ~"
                        + nuevaConfiguracion.duracionRealObjetivo().toMinutes() + " min)";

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
        proximaSupervisionSla = null;
        fechaDemandaAnticipada = null;
        turnoAnticipado = null;
        ordenAnticipado = Map.of();
        vehiculoAnticipado = Map.of();
        firmaUltimaPlanificacion = null;
        replanificacionPorNuevaDemandaPendiente = false;
        pedidosPendientesReplanificacion.clear();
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
        proximaPlanificacionVirtual = reloj.plusMinutes(INTERVALO_PLANIFICACION_MIN);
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

        Set<String> bloqueosAntes = bloqueados;
        boolean cambioActivos = actualizarBloqueosActivos();
        boolean cambioCalendario = firmaAnterior != firmaCalendarioBloqueos;
        boolean seAgregaronTramosActivos = bloqueados.stream()
                .anyMatch(nodo -> !bloqueosAntes.contains(nodo));

        /*
         * Un cambio de calendario debe recalcular también los bloqueos futuros
         * y las cancelaciones manuales. Si el cambio activó un cierre nuevo,
         * actualizarBloqueosActivos ya recalculó las rutas y no repetimos el trabajo.
         */
        int rutasDesviadas = 0;
        if (cambioCalendario && !seAgregaronTramosActivos) {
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

    /**
     * Compatibilidad con el registro manual inmediato: un pedido sin fecha programada
     * queda disponible desde el reloj actual de la simulación.
     */
    public synchronized pe.edu.pucp.sisrap.pedido.dominio.PedidoOperativo registrarPedidoManual(
            String cliente, int cantidad,
            pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad prioridad, int x, int y) {
        return registrarPedidoManual(cliente, cantidad, prioridad, x, y, reloj);
    }

    /**
     * Registra un archivo de pedidos como una sola llegada operativa.
     * El reloj se captura una única vez mientras se mantiene el bloqueo del motor;
     * por ello ningún tick puede dejar obsoleta la fecha entre filas.
     */
    public synchronized List<pe.edu.pucp.sisrap.pedido.dominio.PedidoOperativo>
    registrarPedidosManualLote(List<RepositorioSimulacion.PedidoManualLote> solicitudes) {
        if (estado != EstadoSimulacion.EJECUTANDO && estado != EstadoSimulacion.PAUSADA) {
            throw new ConflictoSimulacionException(
                    "La simulación debe estar activa para registrar pedidos");
        }
        if (reloj == null) {
            throw new IllegalStateException("No existe un reloj simulado activo");
        }
        if (solicitudes == null || solicitudes.isEmpty()) {
            throw new IllegalArgumentException("El archivo no contiene pedidos para registrar");
        }
        if (solicitudes.size() > 500) {
            throw new IllegalArgumentException("El archivo no puede contener más de 500 pedidos por carga");
        }
        for (int i = 0; i < solicitudes.size(); i++) {
            RepositorioSimulacion.PedidoManualLote solicitud = solicitudes.get(i);
            if (solicitud == null) {
                throw new IllegalArgumentException("La fila " + (i + 1) + " está vacía");
            }
            String cliente = solicitud.cliente() == null ? "" : solicitud.cliente().trim();
            if (cliente.isBlank() || cliente.length() > 20) {
                throw new IllegalArgumentException("Fila " + (i + 1)
                        + ": el identificador del cliente debe tener entre 1 y 20 caracteres");
            }
            if (solicitud.cantidad() <= 0 || solicitud.cantidad() > 100_000) {
                throw new IllegalArgumentException("Fila " + (i + 1)
                        + ": la cantidad debe estar entre 1 y 100000");
            }
            if (solicitud.prioridad() == null) {
                throw new IllegalArgumentException("Fila " + (i + 1) + ": el plazo no es válido");
            }
        }

        // La hora del servidor/simulación se fija para el archivo completo.
        LocalDateTime fechaLlegadaLote = reloj;
        var registrados = repositorio.registrarPedidosManualLote(solicitudes, fechaLlegadaLote);

        proximaPlanificacionVirtual = reloj;
        nanoUltimaPlanificacion = 0L;
        firmaUltimaPlanificacion = null;
        fechaDemandaAnticipada = null;
        turnoAnticipado = null;
        replanificacionPorNuevaDemandaPendiente =
                configuracion.escenario() == EscenarioSimulacion.OPERACION_DIARIA;
        publicarSnapshot(true);
        return registrados;
    }

    /**
     * Registra un pedido conocido cuya disponibilidad puede ser futura.
     * El pedido se guarda desde ahora para que la agenda de capacidad lo conozca,
     * pero el repositorio lo mantiene fuera de la cola operativa hasta su fecha de ingreso.
     */
    public synchronized pe.edu.pucp.sisrap.pedido.dominio.PedidoOperativo registrarPedidoManual(
            String cliente, int cantidad,
            pe.edu.pucp.sisrap.pedido.dominio.TipoPrioridad prioridad,
            int x, int y, LocalDateTime fechaIngreso) {
        if (estado != EstadoSimulacion.EJECUTANDO && estado != EstadoSimulacion.PAUSADA) {
            throw new ConflictoSimulacionException("La simulación debe estar activa para registrar pedidos");
        }
        if (reloj == null) {
            throw new IllegalStateException("No existe un reloj simulado activo");
        }

        LocalDateTime ingreso = fechaIngreso == null ? reloj : fechaIngreso;
        LocalDateTime limiteIngreso = reloj.plusHours(36);
        if (configuracion != null && configuracion.fechaHoraFin().isBefore(limiteIngreso)) {
            limiteIngreso = configuracion.fechaHoraFin();
        }
        if (ingreso.isBefore(reloj)) {
            throw new IllegalArgumentException(
                    "La fecha de ingreso del pedido no puede ser anterior al reloj simulado");
        }
        if (ingreso.isAfter(limiteIngreso)) {
            throw new IllegalArgumentException(
                    "La fecha programada debe estar dentro de las próximas 36 horas y del período de simulación");
        }

        var pedido = repositorio.registrarPedidoManual(
                cliente, cantidad, prioridad, x, y, ingreso);

        // Se invalida la semilla de previsión para incorporar inmediatamente
        // el nuevo pedido conocido, sin hacerlo elegible antes de su ingreso.
        proximaPlanificacionVirtual = reloj;
        nanoUltimaPlanificacion = 0L;
        firmaUltimaPlanificacion = null;
        fechaDemandaAnticipada = null;
        turnoAnticipado = null;
        if (!ingreso.isAfter(reloj)
                && configuracion.escenario() == EscenarioSimulacion.OPERACION_DIARIA) {
            replanificacionPorNuevaDemandaPendiente = true;
        }
        publicarSnapshot(true);
        return pedido;
    }

    private void tickSeguro() {
        synchronized (this) {
            try {
                tick();
            } catch (Throwable e) {
                // Los diagnósticos son telemetría auxiliar: un identificador de
                // fracción inválido nunca debe derribar Operaciones día a día.
                // Los errores de inventario, rutas o persistencia operativa sí
                // conservan el tratamiento crítico de fallar().
                if (configuracion != null
                        && configuracion.escenario() == EscenarioSimulacion.OPERACION_DIARIA
                        && esFalloDiagnosticoAuxiliar(e)) {
                    LOG.error("DIAGNOSTICO_AUXILIAR_IGNORADO corrida={} reloj={} "
                                    + "La operación continúa; se omitió el diagnóstico defectuoso",
                            idSimulacion, reloj, e);
                    mensajeEstado = "Operación activa. Se omitió un diagnóstico auxiliar inválido.";
                    try {
                        publicarSnapshot(true);
                    } catch (Throwable publicacion) {
                        LOG.warn("No se pudo publicar el estado después de omitir un diagnóstico auxiliar",
                                publicacion);
                    }
                    return;
                }
                fallar(e);
            }
        }
    }

    private static boolean esFalloDiagnosticoAuxiliar(Throwable error) {
        for (Throwable actual = error; actual != null; actual = actual.getCause()) {
            String mensaje = actual.getMessage();
            if (mensaje == null) continue;
            String normalizado = mensaje.toLowerCase(java.util.Locale.ROOT);
            if (normalizado.contains("diagnóstico incompleto")
                    || normalizado.contains("diagnostico incompleto")
                    || normalizado.contains("diagnóstico de planificación")
                    || normalizado.contains("diagnostico de planificacion")
                    || normalizado.contains("simulacion_diagnostico")) {
                return true;
            }
        }
        return false;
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
        long disponibles=Duration.between(reloj,configuracion.fechaHoraFin()).toNanos();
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
            LocalDateTime turno=JornadaOperativa.inicioTurno(reloj);
            List<LocalDateTime> limitesOperativos = new ArrayList<>(List.of(
                    JornadaOperativa.finTurno(turno),
                    reloj.toLocalDate().atTime(23,59,59),
                    reloj.toLocalDate().plusDays(1).atStartOfDay()));
            if (JornadaOperativa.refrigerioHabilitado()) {
                limitesOperativos.add(JornadaOperativa.inicioRefrigerio(turno));
                limitesOperativos.add(JornadaOperativa.finRefrigerio(turno));
            }
            for (LocalDateTime limite : limitesOperativos) {
                if(limite.isAfter(reloj)&&limite.isBefore(hasta)) hasta=limite;
            }
            if(proximaPlanificacionVirtual!=null && proximaPlanificacionVirtual.isAfter(reloj)
                    && proximaPlanificacionVirtual.isBefore(hasta)) hasta=proximaPlanificacionVirtual;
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

        // No crear más rutas ni anticipar demanda después de alcanzar el horizonte.
        if (!reloj.isBefore(configuracion.fechaHoraFin())) {
            String descripcion = switch (configuracion.escenario()) {
                case OPERACION_DIARIA -> "Operación diaria finalizada";
                case SIMULACION_CINCO_DIAS -> "Simulación de cinco días completada: 120 horas simuladas";
                case COLAPSO_LOGISTICO -> "Se alcanzó el horizonte máximo de la simulación de colapso sin incumplimientos";
            };
            finalizar(true, descripcion);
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

    /**
     * Previsión liviana de demanda futura. No ejecuta un segundo algoritmo genético:
     * utiliza una inserción voraz acotada para obtener una semilla orientativa.
     * La previsión nunca reserva ni inmoviliza vehículos y no desplaza pedidos actuales.
     */
    private void prepararAnticipoSiCorresponde(ContextoPlanificacion base) {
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

        LocalDateTime finHorizonte = reloj.plusHours(36);
        if (finHorizonte.isAfter(configuracion.fechaHoraFin())) {
            finHorizonte = configuracion.fechaHoraFin();
        }
        final LocalDateTime horizonteAnticipo = finHorizonte;
        List<Pedido> previstos = new ArrayList<>();
        for (LocalDate fecha = dia; !fecha.isAfter(finHorizonte.toLocalDate()); fecha = fecha.plusDays(1)) {
            previstos.addAll(repositorio.cargarPrevisionDiaria(fecha, reloj));
        }
        List<Pedido> candidatos = previstos.stream()
                .filter(p -> p.getFechaLlegada().isAfter(reloj))
                .filter(p -> !p.getFechaLlegada().isAfter(horizonteAnticipo))
                .sorted(Comparator.comparing(Pedido::getFechaLimite)
                        .thenComparing(Pedido::getFechaLlegada)
                        .thenComparing(Pedido::getIdPedido))
                .limit(MAX_PEDIDOS_ANTICIPADOS)
                .toList();
        if (candidatos.isEmpty()) return;

        int capacidadMaxima = base.getVehiculos().stream()
                .filter(Vehiculo::isDisponible)
                .mapToInt(Vehiculo::getCapacidadPaquetes).max().orElse(0);
        if (capacidadMaxima <= 0) {
            // Se conserva el orden EDD para desempates; no se fabrican reservas.
            Map<ClavePedidoAnticipado, Integer> orden = new HashMap<>();
            int secuencia = 0;
            for (Pedido pedido : candidatos) orden.put(clavePedidoAnticipado(pedido), secuencia++);
            ordenAnticipado = Map.copyOf(orden);
            return;
        }

        List<Pedido> porPlanificar = new ArrayList<>();
        for (Pedido pedido : candidatos) {
            int restante = pedido.getCantidadQq();
            int parte = 0;
            while (restante > 0) {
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

        ContextoPlanificacion contexto = new ContextoPlanificacion(
                porPlanificar, base.getVehiculos(), base.getAlmacenes(), reloj,
                base.reglas(), base.nodosBloqueados(), true,
                base.calendarioBloqueos(), base.disponibleHasta());
        long inicioNs = System.nanoTime();
        List<Ruta> rutas = ConstructorVoraz.crearRutasVacias(contexto);
        List<Pedido> noAsignados = new ArrayList<>();
        ConstructorVoraz.insertarPedidos(
                rutas,
                ConstructorVoraz.ordenarPorUrgencia(contexto),
                noAsignados,
                false,
                inicioNs + PRESUPUESTO_ANTICIPO_NS);

        Map<ClavePedidoAnticipado, Integer> orden = new HashMap<>();
        Map<ClavePedidoAnticipado, String> vehiculos = new HashMap<>();
        int secuencia = 0;
        for (Ruta ruta : rutas) {
            for (Pedido pedido : ruta.getSecuenciaPedidos()) {
                ClavePedidoAnticipado clave = clavePedidoAnticipado(pedido);
                orden.putIfAbsent(clave, secuencia++);
                vehiculos.putIfAbsent(clave, ruta.getVehiculo().getIdVehiculo());
            }
        }
        for (Pedido pedido : candidatos) {
            orden.putIfAbsent(clavePedidoAnticipado(pedido), secuencia++);
        }
        ordenAnticipado = Map.copyOf(orden);
        vehiculoAnticipado = Map.copyOf(vehiculos);
        LOG.info("ANTICIPO_LIVIANO corrida={} pedidos_futuros={} asignados_semilla={} tiempo_ms={} presupuesto_ms={}",
                idSimulacion, candidatos.size(), vehiculos.size(),
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - inicioNs),
                TimeUnit.NANOSECONDS.toMillis(PRESUPUESTO_ANTICIPO_NS));
    }

    private static ClavePedidoAnticipado clavePedidoAnticipado(Pedido pedido) {
        return new ClavePedidoAnticipado(pedido.getIdCliente(),
                pedido.getUbicacion().getX(), pedido.getUbicacion().getY(),
                pedido.getCantidadQq(), pedido.getPrioridad(),
                pedido.getFechaLlegada(), pedido.getHorasLimite());
    }

    /**
     * Aumenta la búsqueda solo cuando el número de fracciones lo exige.
     * En operación real se limita el tiempo de espera del operador; para lotes
     * grandes se da margen adicional al constructor y a la cobertura.
     */
    private static long presupuestoGaOperativoMs(int cantidadTareas) {
        if (cantidadTareas <= 24) return 180L;
        if (cantidadTareas <= 64) return 350L;
        if (cantidadTareas <= 128) return 650L;
        if (cantidadTareas <= 256) return 1_000L;
        return 1_400L;
    }

    private static Configuracion parametrosAcotados(Configuracion base,
                                                   int poblacionMaxima,
                                                   int generacionesMaximas,
                                                   long presupuestoMs) {
        Map<String, String> valores = new HashMap<>(base.valores());
        int poblacion = Math.max(3, Math.min(base.entero("ga.poblacion"), poblacionMaxima));
        int elitismo = Math.max(1, Math.min(base.entero("ga.elitismo"), poblacion - 1));
        int torneo = Math.max(2, Math.min(base.entero("ga.torneo"), poblacion));
        valores.put("planificador.maxTiempoMs", Long.toString(Math.max(1L, presupuestoMs)));
        valores.put("ga.poblacion", Integer.toString(poblacion));
        valores.put("ga.generaciones", Integer.toString(
                Math.max(1, Math.min(base.entero("ga.generaciones"), generacionesMaximas))));
        valores.put("ga.elitismo", Integer.toString(elitismo));
        valores.put("ga.torneo", Integer.toString(torneo));
        return new Configuracion(valores);
    }

    private Solucion semillaDesdePrevision(ContextoPlanificacion contexto) {
        Solucion semilla = new Solucion();
        List<Ruta> rutas = ConstructorVoraz.crearRutasVacias(contexto);
        Map<String, Ruta> porVehiculo = new HashMap<>();
        rutas.forEach(r -> porVehiculo.put(r.getVehiculo().getIdVehiculo(), r));
        List<Pedido> ordenados = new ArrayList<>(contexto.getPedidos());
        ordenados.sort(Comparator
                .comparing(Pedido::getFechaLimite)
                .thenComparingInt(p -> ordenAnticipado.getOrDefault(
                        clavePedidoAnticipado(p), Integer.MAX_VALUE))
                .thenComparing(Pedido::getFechaLlegada)
                .thenComparing(Pedido::getIdPedido));
        for (Pedido pedido : ordenados) {
            Ruta ruta = porVehiculo.get(vehiculoAnticipado.get(clavePedidoAnticipado(pedido)));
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

    /** Reoptimiza pedidos físicamente a bordo; nunca los traslada a otra unidad. */
    private int reoptimizarRutasEnCurso() {
        return reoptimizarRutasEnCurso(null, false);
    }

    /**
     * Reoptimiza todas las rutas o una unidad concreta cuando ya alcanzó un nodo.
     * La variante en nodo evita volver a diferir la revisión por el crédito temporal
     * que pueda quedar disponible dentro del mismo tick.
     */
    private int reoptimizarRutasEnCurso(String soloVehiculo, boolean yaEnNodo) {
        int modificadas = 0;
        for (PlanUnidad plan : planes.values()) {
            if (soloVehiculo != null && !soloVehiculo.equals(plan.idVehiculo)) continue;
            if (plan.fase != FaseUnidad.IR_PEDIDO || !plan.stockTomado
                    || plan.origenRescate != null || !plan.entregasEnParada.isEmpty()) {
                continue;
            }
            if (plan.creditoHoras > 1e-12 && !yaEnNodo) {
                plan.reoptimizarEnSiguienteNodo = true;
                continue;
            }
            List<Pedido> original = new ArrayList<>();
            if (plan.pedidoObjetivo != null) original.add(plan.pedidoObjetivo);
            original.addAll(plan.pedidosPendientes);
            // En operación diaria se limita por número de paradas reales, no por
            // número de fracciones. Un mismo cliente puede aparecer en muchas
            // fracciones de 2/4/8 paquetes y debe seguir contando como una visita.
            boolean operacionDiaria = configuracion.escenario()
                    == EscenarioSimulacion.OPERACION_DIARIA;
            List<GrupoEntrega> gruposOperativos = operacionDiaria
                    ? agruparEntregas(original) : List.of();
            if (operacionDiaria) {
                if (gruposOperativos.size() < 2 || gruposOperativos.size() > 48) {
                    plan.reoptimizarEnSiguienteNodo = false;
                    continue;
                }
            } else if (original.size() < 2 || original.size() > 24) {
                plan.reoptimizarEnSiguienteNodo = false;
                continue;
            }

            // En Operaciones día a día la secuencia respeta estrictamente EDD
            // (vencimiento más próximo), incluso cuando la ETA ya sea tardía.
            // La cercanía se usa como desempate entre vencimientos equivalentes.
            if (operacionDiaria) {
                List<GrupoEntrega> ordenOperativo = recorridoOperativoPorUrgenciaYCercania(plan, gruposOperativos);
                EvaluacionRuta evaluacionBase = evaluarRutaActiva(plan, gruposOperativos);
                EvaluacionRuta evaluacionOperativa = evaluarRutaActiva(plan, ordenOperativo);
                // Si la secuencia de proximidad no es transitable por incidencias,
                // probar la alternativa que usa los caminos temporales exactos.
                if (evaluacionOperativa == null) {
                    List<GrupoEntrega> ordenConBloqueos = recorridoPorProximidad(plan, gruposOperativos);
                    EvaluacionRuta evaluacionConBloqueos = ordenConBloqueos.isEmpty()
                            ? null : evaluarRutaActiva(plan, ordenConBloqueos);
                    if (evaluacionConBloqueos != null) {
                        ordenOperativo = ordenConBloqueos;
                        evaluacionOperativa = evaluacionConBloqueos;
                    }
                }
                if (evaluacionOperativa != null
                        && (evaluacionBase == null
                            || evaluacionOperativa.mejorQuePorUrgencia(evaluacionBase))) {
                    List<Pedido> nuevoOrden = ordenOperativo.stream()
                            .flatMap(g -> g.pedidos().stream()).toList();
                    if (!nuevoOrden.equals(original)) {
                        plan.pedidoObjetivo = nuevoOrden.get(0);
                        plan.pedidosPendientes.clear();
                        for (int i = 1; i < nuevoOrden.size(); i++) {
                            plan.pedidosPendientes.addLast(nuevoOrden.get(i));
                        }
                        plan.destinoActual = plan.pedidoObjetivo.getUbicacion();
                        cancelarRutaProgramada(plan);
                        plan.camino.clear();
                        plan.salidasCamino.clear();
                        registrarEventoRecorrido(plan, "REPLANIFICACION_URGENCIA_CERCANIA");
                        modificadas++;
                    }
                }
                plan.reoptimizarEnSiguienteNodo = false;
                continue;
            }

            List<GrupoEntrega> grupos = agruparEntregas(original);
            if (grupos.size() < 2) {
                plan.reoptimizarEnSiguienteNodo = false;
                continue;
            }
            List<GrupoEntrega> porPlazo = new ArrayList<>(grupos);
            porPlazo.sort(comparadorUrgenciaGrupo());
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
            porUrgencia.sort(comparadorUrgenciaGrupo());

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

            if (mejor == grupos || mejorValor == null) {
                plan.reoptimizarEnSiguienteNodo = false;
                continue;
            }
            List<Pedido> nuevoOrden = mejor.stream()
                    .flatMap(g -> g.pedidos().stream()).toList();
            if (nuevoOrden.equals(original)) {
                plan.reoptimizarEnSiguienteNodo = false;
                continue;
            }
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

    /** Resultado de agrupar fracciones pendientes que representan una misma parada. */
    private record GrupoPedidoUrgente(Pedido representante, List<Pedido> fragmentos,
                                       int cantidad, long idPedidoVisible) { }
    private record OrigenReasignacion(Pedido pedido, int cantidad) { }
    private record EvaluacionReasignacion(GrupoPedidoUrgente grupo,
                                          List<OrigenReasignacion> origenes,
                                          int cantidad, EvaluacionRuta evaluacion) { }

    /**
     * Reasigna carga en lote, no una sola fracción por visita al nodo.
     *
     * Los pedidos pendientes pueden llegar al motor ya fragmentados (2, 4 u 8
     * paquetes) por reasignaciones anteriores. Primero se agrupan por cliente,
     * coordenadas y vencimiento. Después se compara el grupo completo contra
     * toda la carga menos urgente que lleva la unidad. Así un auto con 24
     * paquetes disponibles para redirigir puede asumir hasta 24 paquetes del
     * nuevo cliente en una sola decisión, aunque el pedido destino esté
     * representado por muchas fracciones pequeñas.
     */
    private boolean reasignarCargaAOrdenesUrgentes(PlanUnidad plan) {
        if (plan == null || configuracion.escenario() != EscenarioSimulacion.OPERACION_DIARIA
                || pedidosPendientesReplanificacion.isEmpty()) {
            if (plan != null) plan.replanificacionPrioritariaEnSiguienteNodo = false;
            limpiarColaReplanificacionSiTermino();
            return false;
        }
        if (!puedeReasignarCargaAhora(plan)) {
            plan.replanificacionPrioritariaEnSiguienteNodo =
                    plan.stockTomado && plan.fase == FaseUnidad.ATENDIENDO
                            && hayCandidatoMasUrgenteParaPlan(plan);
            limpiarColaReplanificacionSiTermino();
            return false;
        }

        List<Pedido> actuales = pedidosPlanificados(plan);
        if (actuales.isEmpty()) {
            plan.replanificacionPrioritariaEnSiguienteNodo = false;
            limpiarColaReplanificacionSiTermino();
            return false;
        }

        List<GrupoPedidoUrgente> grupos = agruparCandidatosReasignacion(
                pedidosPendientesReplanificacion);
        // Línea base: una reasignación no puede empeorar las entregas que el
        // vehículo ya tenía comprometidas. El pedido urgente nuevo debe caber
        // en la secuencia sin provocar más tardanzas ni más retraso acumulado.
        EvaluacionRuta evaluacionActual = evaluarRutaActiva(plan, agruparEntregas(actuales));
        EvaluacionReasignacion mejor = null;
        long siguienteIdSintetico = Long.MIN_VALUE / 2;

        for (GrupoPedidoUrgente grupo : grupos) {
            Pedido candidato = grupo.representante();
            List<Pedido> origenes = actuales.stream()
                    .filter(origen -> origen != null && origen.getCantidadQq() > 0
                            && esMasUrgente(candidato, origen))
                    // Primero se libera la carga menos crítica. Entre vencimientos
                    // iguales se conserva la de mayor prioridad y se redirige la
                    // que tenga mayor recorrido restante hasta su cliente.
                    .sorted(Comparator.comparing(Pedido::getFechaLimite).reversed()
                            .thenComparingInt(p -> p.getPrioridad().ordinal())
                            .thenComparing(Comparator.comparingInt(Pedido::getCantidadQq).reversed())
                            .thenComparingLong(Pedido::getIdPedido))
                    .toList();
            if (origenes.isEmpty()) continue;

            int disponible = origenes.stream().mapToInt(Pedido::getCantidadQq).sum();
            int cantidadLote = Math.min(grupo.cantidad(), disponible);
            if (cantidadLote <= 0) continue;

            List<OrigenReasignacion> seleccionados = new ArrayList<>();
            int restante = cantidadLote;
            for (Pedido origen : origenes) {
                if (restante <= 0) break;
                int tomar = Math.min(restante, origen.getCantidadQq());
                seleccionados.add(new OrigenReasignacion(origen, tomar));
                restante -= tomar;
            }
            if (restante > 0) continue;

            long idCandidatoSintetico = siguienteIdSintetico++;
            Pedido candidatoEvaluacion = new Pedido(idCandidatoSintetico,
                    candidato.getIdCliente(), cantidadLote, candidato.getPrioridad(),
                    candidato.getUbicacion(), candidato.getFechaLlegada(),
                    candidato.getHorasLimite());

            Map<Long, Integer> cantidadesOrigen = new HashMap<>();
            seleccionados.forEach(o -> cantidadesOrigen.put(
                    o.pedido().getIdPedido(), o.cantidad()));
            List<Pedido> propuesta = new ArrayList<>();
            for (Pedido actual : actuales) {
                Integer tomar = cantidadesOrigen.get(actual.getIdPedido());
                if (tomar == null) {
                    propuesta.add(actual);
                    continue;
                }
                int sobrante = actual.getCantidadQq() - tomar;
                if (sobrante > 0) {
                    propuesta.add(new Pedido(siguienteIdSintetico++, actual.getIdCliente(),
                            sobrante, actual.getPrioridad(), actual.getUbicacion(),
                            actual.getFechaLlegada(), actual.getHorasLimite()));
                }
            }
            propuesta.add(candidatoEvaluacion);
            propuesta.sort(ConstructorVoraz.comparadorUrgencia());

            EvaluacionRuta evaluacion = evaluarRutaActiva(plan, agruparEntregas(propuesta));
            if (evaluacion == null) continue;

            // No intercambiar carga si la nueva secuencia hace que una entrega
            // previamente comprometida llegue tarde o aumente el retraso total.
            // Así la urgencia de un pedido nuevo no provoca una cascada ciega de
            // redirecciones sobre toda la flota.
            if (evaluacionActual != null
                    && (evaluacion.tardios() > evaluacionActual.tardios()
                        || evaluacion.retrasoNanos() > evaluacionActual.retrasoNanos())) {
                continue;
            }

            EvaluacionReasignacion valor = new EvaluacionReasignacion(
                    grupo, List.copyOf(seleccionados), cantidadLote, evaluacion);
            boolean mejoraRuta = mejor != null
                    && valor.evaluacion().mejorQue(mejor.evaluacion());
            boolean empateRuta = mejor != null
                    && !valor.evaluacion().mejorQue(mejor.evaluacion())
                    && !mejor.evaluacion().mejorQue(valor.evaluacion());
            boolean venceAntes = mejor != null
                    && ConstructorVoraz.comparadorUrgencia().compare(
                            valor.grupo().representante(), mejor.grupo().representante()) < 0;
            if (mejor == null || mejoraRuta || (empateRuta && venceAntes)) {
                mejor = valor;
            }
        }

        if (mejor == null) {
            plan.replanificacionPrioritariaEnSiguienteNodo = hayCandidatoMasUrgenteParaPlan(plan);
            LOG.info("REASIGNACION_PRIORIDAD_PENDIENTE corrida={} hora={} vehiculo={} "
                            + "candidatos={} motivo={} posicion=({}, {})",
                    idSimulacion, reloj, plan.idVehiculo, pedidosPendientesReplanificacion.size(),
                    "SIN_RUTA_PUNTUAL_O_TRANSITABLE", plan.posicion.getX(), plan.posicion.getY());
            limpiarColaReplanificacionSiTermino();
            return false;
        }

        List<Pedido> actualizados = new ArrayList<>(actuales);
        List<Pedido> destinos = new ArrayList<>(mejor.grupo().fragmentos());
        destinos.sort(ConstructorVoraz.comparadorUrgencia());
        int paquetesReasignados = 0;
        int transferencias = 0;
        int origenesAfectados = 0;

        for (OrigenReasignacion reemplazo : mejor.origenes()) {
            Pedido origenOriginal = reemplazo.pedido();
            int cantidadSeleccionada = reemplazo.cantidad();
            List<Pedido> partesOrigen = origenOriginal.getCantidadQq() > cantidadSeleccionada
                    ? repositorio.dividirPedidoEnRuta(
                            origenOriginal, cantidadSeleccionada, plan.idVehiculo)
                    : List.of(origenOriginal);
            if (partesOrigen.isEmpty()
                    || partesOrigen.get(0).getCantidadQq() != cantidadSeleccionada) {
                throw new IllegalStateException("No se pudo conservar la cantidad de carga al preparar la reasignación");
            }
            if (partesOrigen.size() > 1) {
                envios.dividir(origenOriginal.getIdPedido(), partesOrigen.stream()
                        .map(p -> new RegistroEnvios.Parte(p.getIdPedido(), p.getCantidadQq()))
                        .toList(), plan.idVehiculo);
            }
            actualizados.removeIf(p -> p.getIdPedido() == origenOriginal.getIdPedido());
            if (partesOrigen.size() > 1) {
                // Estas partes no se redirigen: siguen físicamente a bordo para
                // atender al cliente original.
                actualizados.addAll(partesOrigen.subList(1, partesOrigen.size()));
            }

            Deque<Pedido> origenesLote = new ArrayDeque<>();
            origenesLote.add(partesOrigen.get(0));
            int cantidadPendienteOrigen = cantidadSeleccionada;

            while (cantidadPendienteOrigen > 0 && !origenesLote.isEmpty() && !destinos.isEmpty()) {
                Pedido origenActual = origenesLote.removeFirst();
                Pedido destinoActual = destinos.get(0);
                int cantidad = Math.min(origenActual.getCantidadQq(), destinoActual.getCantidadQq());
                cantidad = Math.min(cantidad, cantidadPendienteOrigen);
                if (cantidad <= 0) break;

                Pedido fraccionOrigen;
                if (origenActual.getCantidadQq() > cantidad) {
                    List<Pedido> partes = repositorio.dividirPedidoEnRuta(
                            origenActual, cantidad, plan.idVehiculo);
                    if (partes.isEmpty() || partes.get(0).getCantidadQq() != cantidad) {
                        throw new IllegalStateException("No se pudo fraccionar la carga de origen para el lote");
                    }
                    envios.dividir(origenActual.getIdPedido(), partes.stream()
                            .map(p -> new RegistroEnvios.Parte(p.getIdPedido(), p.getCantidadQq()))
                            .toList(), plan.idVehiculo);
                    fraccionOrigen = partes.get(0);
                    // Las partes restantes pertenecen al mismo lote que se está
                    // reasignando; se procesan contra los siguientes fragmentos destino.
                    for (int i = partes.size() - 1; i >= 1; i--) {
                        origenesLote.addFirst(partes.get(i));
                    }
                } else {
                    fraccionOrigen = origenActual;
                }

                Pedido fraccionDestino;
                if (destinoActual.getCantidadQq() > cantidad) {
                    List<Pedido> partesDestino = repositorio.dividirPedidoPendiente(
                            destinoActual, cantidad);
                    if (partesDestino.size() != 2 || partesDestino.get(0).getCantidadQq() != cantidad) {
                        throw new IllegalStateException("No se pudo fraccionar el pedido destino para el lote");
                    }
                    envios.dividir(destinoActual.getIdPedido(), partesDestino.stream()
                            .map(p -> new RegistroEnvios.Parte(p.getIdPedido(), p.getCantidadQq()))
                            .toList());
                    fraccionDestino = partesDestino.get(0);
                    destinos.set(0, partesDestino.get(1));
                    pedidosPendientesReplanificacion.removeIf(
                            p -> p.getIdPedido() == destinoActual.getIdPedido());
                    pedidosPendientesReplanificacion.add(partesDestino.get(1));
                } else {
                    fraccionDestino = destinoActual;
                    destinos.remove(0);
                    pedidosPendientesReplanificacion.removeIf(
                            p -> p.getIdPedido() == destinoActual.getIdPedido());
                }

                Pedido asignado = repositorio.reasignarCargaEnRuta(
                        fraccionOrigen, fraccionDestino, plan.idVehiculo, instanteEvento(plan));
                envios.registrarReasignacion(plan.idVehiculo,
                        List.of(fraccionOrigen.getIdPedido()), List.copyOf(plan.recorrido));
                envios.asignar(plan.idVehiculo, asignado.getIdPedido(),
                        repositorio.idPedidoVisible(asignado.getIdPedido()), asignado.getCantidadQq());
                // La carga ya está físicamente en el vehículo: esta fracción
                // comienza su recorrido desde el nodo seguro de reasignación,
                // no desde una nueva salida de almacén.
                envios.registrarSalida(plan.idVehiculo,
                        List.of(asignado.getIdPedido()), instanteEvento(plan));
                actualizados.add(asignado);

                cantidadPendienteOrigen -= cantidad;
                paquetesReasignados += cantidad;
                transferencias++;
            }

            // Si un destino ya no tuvo fracciones suficientes por una condición
            // concurrente, la carga no transferida permanece a bordo y no se pierde.
            actualizados.addAll(origenesLote);
            origenesAfectados++;
        }

        if (paquetesReasignados <= 0) {
            plan.replanificacionPrioritariaEnSiguienteNodo = hayCandidatoMasUrgenteParaPlan(plan);
            limpiarColaReplanificacionSiTermino();
            return false;
        }

        pedidosPendientesReplanificacion.sort(ConstructorVoraz.comparadorUrgencia());
        List<GrupoEntrega> gruposFinales = agruparEntregas(actualizados);
        List<GrupoEntrega> ordenFinal = recorridoOperativoPorUrgenciaYCercania(plan, gruposFinales);
        EvaluacionRuta evaluacionFinal = ordenFinal.isEmpty()
                ? null : evaluarRutaActiva(plan, ordenFinal);

        // La heurística de proximidad es una semilla, no una autorización para
        // romper el SLA o atravesar un bloqueo. Se valida con el camino real y,
        // si falla, se vuelve al orden EDD que ya fue validado al seleccionar el lote.
        List<GrupoEntrega> ordenEDD = new ArrayList<>(gruposFinales);
        ordenEDD.sort(comparadorUrgenciaGrupo());
        EvaluacionRuta evaluacionEDD = evaluarRutaActiva(plan, ordenEDD);
        if (evaluacionFinal == null
                || (evaluacionEDD != null && evaluacionEDD.mejorQue(evaluacionFinal))) {
            ordenFinal = ordenEDD;
            evaluacionFinal = evaluacionEDD;
        }
        if (ordenFinal.isEmpty()) {
            // La secuencia anterior evaluada durante la selección del lote se
            // conserva como último recurso; no se descarta físicamente la carga.
            actualizados.sort(ConstructorVoraz.comparadorUrgencia());
        } else {
            actualizados = ordenFinal.stream().flatMap(g -> g.pedidos().stream())
                    .collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        }
        aplicarNuevaSecuencia(plan, actualizados);
        plan.replanificacionPrioritariaEnSiguienteNodo = hayCandidatoMasUrgenteParaPlan(plan);
        registrarEventoRecorrido(plan, "REASIGNACION_POR_PRIORIDAD");
        LOG.info("REASIGNACION_LOTE corrida={} hora={} vehiculo={} pedido_destino={} "
                        + "paquetes={} paquetes_objetivo={} transferencias={} pedidos_origen={} destinos_pendientes={} "
                        + "eta_consolidada={} tardios_ruta={} km_ruta={}",
                idSimulacion, reloj, plan.idVehiculo,
                mejor.grupo().idPedidoVisible(), paquetesReasignados, mejor.cantidad(),
                transferencias, origenesAfectados,
                pedidosPendientesReplanificacion.size(), mejor.evaluacion().tiempoAtencion(),
                mejor.evaluacion().tardios(), mejor.evaluacion().distanciaKm());
        limpiarColaReplanificacionSiTermino();
        return true;
    }

    private boolean mismaUrgencia(Pedido a, Pedido b) {
        return a.getFechaLimite().equals(b.getFechaLimite())
                && a.getPrioridad().ordinal() == b.getPrioridad().ordinal();
    }

    private List<GrupoPedidoUrgente> agruparCandidatosReasignacion(List<Pedido> candidatos) {
        Map<String, List<Pedido>> grupos = new LinkedHashMap<>();
        for (Pedido pedido : candidatos) {
            if (pedido == null || pedido.getCantidadQq() <= 0) continue;
            Nodo destino = pedido.getUbicacion();
            String clave = String.valueOf(pedido.getIdCliente()) + '@'
                    + destino.getX() + ',' + destino.getY() + '|'
                    + pedido.getFechaLlegada() + '|' + pedido.getFechaLimite() + '|'
                    + pedido.getPrioridad().name();
            grupos.computeIfAbsent(clave, ignored -> new ArrayList<>()).add(pedido);
        }
        List<GrupoPedidoUrgente> resultado = new ArrayList<>();
        for (List<Pedido> partes : grupos.values()) {
            partes.sort(ConstructorVoraz.comparadorUrgencia());
            int cantidad = partes.stream().mapToInt(Pedido::getCantidadQq).sum();
            resultado.add(new GrupoPedidoUrgente(partes.get(0), List.copyOf(partes), cantidad,
                    repositorio.idPedidoVisible(partes.get(0).getIdPedido())));
        }
        resultado.sort(Comparator.comparing(GrupoPedidoUrgente::representante,
                ConstructorVoraz.comparadorUrgencia()));
        return resultado;
    }

    /** La reasignación solo se ejecuta cuando el vehículo está físicamente en un nodo. */
    private boolean puedeReasignarCargaAhora(PlanUnidad plan) {
        return plan != null && plan.stockTomado && plan.origenRescate == null
                && plan.fase == FaseUnidad.IR_PEDIDO && plan.entregasEnParada.isEmpty()
                && !pedidosPlanificados(plan).isEmpty();
    }

    private int marcarCargasEnRutaParaReasignacion() {
        int marcados = 0;
        for (PlanUnidad plan : planes.values()) {
            if (plan == null || !plan.stockTomado || plan.origenRescate != null
                    || (plan.fase != FaseUnidad.IR_PEDIDO && plan.fase != FaseUnidad.ATENDIENDO)) {
                continue;
            }
            if (hayCandidatoMasUrgenteParaPlan(plan)) {
                plan.replanificacionPrioritariaEnSiguienteNodo = true;
                marcados++;
            }
        }
        return marcados;
    }

    private boolean hayCandidatoMasUrgenteParaPlan(PlanUnidad plan) {
        if (plan == null || pedidosPendientesReplanificacion.isEmpty()) return false;
        List<Pedido> actuales = pedidosPlanificados(plan);
        for (Pedido candidato : pedidosPendientesReplanificacion) {
            if (candidato == null || candidato.getCantidadQq() <= 0) continue;
            for (Pedido actual : actuales) {
                if (actual != null && actual.getCantidadQq() > 0
                        && esMasUrgente(candidato, actual)) return true;
            }
        }
        return false;
    }

    private void limpiarColaReplanificacionSiTermino() {
        boolean quedaUnidadMarcada = planes.values().stream()
                .anyMatch(p -> p.replanificacionPrioritariaEnSiguienteNodo);
        if (!quedaUnidadMarcada) pedidosPendientesReplanificacion.clear();
    }

    private List<Pedido> pedidosPlanificados(PlanUnidad plan) {
        List<Pedido> pedidos = new ArrayList<>();
        // Durante ATENDIENDO el objetivo y entregasEnParada están físicamente en
        // descarga: no se pueden cambiar de destinatario. Solo se comparan las
        // entregas que aún permanecen a bordo para rutas posteriores.
        if (plan.fase != FaseUnidad.ATENDIENDO && plan.pedidoObjetivo != null) {
            pedidos.add(plan.pedidoObjetivo);
        }
        pedidos.addAll(plan.pedidosPendientes);
        return pedidos;
    }

    private boolean esMasUrgente(Pedido candidato, Pedido actual) {
        int comparacion = candidato.getFechaLimite().compareTo(actual.getFechaLimite());
        if (comparacion != 0) return comparacion < 0;
        return candidato.getPrioridad().ordinal() > actual.getPrioridad().ordinal();
    }

    private void aplicarNuevaSecuencia(PlanUnidad plan, List<Pedido> pedidos) {
        if (pedidos.isEmpty()) return;
        plan.pedidoObjetivo = pedidos.get(0);
        plan.pedidosPendientes.clear();
        for (int i = 1; i < pedidos.size(); i++) plan.pedidosPendientes.addLast(pedidos.get(i));
        plan.destinoActual = plan.pedidoObjetivo.getUbicacion();
        cancelarRutaProgramada(plan);
        plan.camino.clear();
        plan.salidasCamino.clear();
        plan.reoptimizarEnSiguienteNodo = false;
    }

    private boolean hayOportunidadDeReasignacion(List<Pedido> pedidosPendientes) {
        if (pedidosPendientes == null || pedidosPendientes.isEmpty()) return false;
        for (Pedido candidato : pedidosPendientes) {
            for (PlanUnidad plan : planes.values()) {
                if (plan == null || !plan.stockTomado || plan.origenRescate != null
                        || (plan.fase != FaseUnidad.IR_PEDIDO && plan.fase != FaseUnidad.ATENDIENDO)) continue;
                for (Pedido actual : pedidosPlanificados(plan)) {
                    if (actual.getIdPedido() < 0
                            && actual.getCantidadQq() > 0
                            && candidato.getCantidadQq() > 0
                            && esMasUrgente(candidato, actual)) return true;
                }
            }
        }
        return false;
    }

    /**
     * Marca las unidades que todavía se dirigen al almacén sin haber tomado stock.
     * Al llegar al siguiente nodo se liberarán y sus pedidos volverán a la cola,
     * para competir con la nueva demanda en una planificación conjunta.
     */
    private int marcarPlanesSinCargaParaReasignacion() {
        int marcados = 0;
        for (PlanUnidad plan : planes.values()) {
            if (plan.stockTomado || plan.origenRescate != null
                    || plan.fase != FaseUnidad.IR_ALMACEN) {
                continue;
            }
            plan.reoptimizarEnSiguienteNodo = true;
            marcados++;
        }
        return marcados;
    }

    /**
     * Libera inmediatamente las unidades sin carga que ya están detenidas en un
     * nodo de la retícula. Las que tienen crédito temporal positivo están a mitad
     * de tramo y se liberan desde liberarUnidadSinCargaMarcada() al alcanzar el
     * siguiente nodo. Así se evita un salto visual o una teletransportación.
     */
    private int liberarPlanesSinCargaEnNodoParaReasignacion() {
        List<PlanUnidad> candidatos = new ArrayList<>(planes.values());
        List<String> idsLiberados = new ArrayList<>();
        Map<String, PuntoSimulacion> posiciones = new HashMap<>();

        for (PlanUnidad plan : candidatos) {
            if (!plan.reoptimizarEnSiguienteNodo || plan.stockTomado
                    || plan.origenRescate != null || plan.fase != FaseUnidad.IR_ALMACEN
                    || plan.creditoHoras > 1e-12) {
                continue;
            }

            cancelarRutaProgramada(plan);
            plan.camino.clear();
            plan.salidasCamino.clear();
            plan.destinoActual = null;
            reencolarPedidos(plan);
            repositorio.actualizarEstadoVehiculo(plan.idVehiculo, "DISPONIBLE");
            registrarEventoRecorrido(plan, "REPLANIFICACION");

            posiciones.put(plan.idVehiculo,
                    new PuntoSimulacion(plan.posicion.getX(), plan.posicion.getY()));
            idsLiberados.add(plan.idVehiculo);
        }

        for (String idVehiculo : idsLiberados) {
            planes.remove(idVehiculo);
        }
        if (!posiciones.isEmpty()) {
            repositorio.actualizarPosiciones(posiciones);
            posicionesPersistidas.putAll(posiciones);
            programarPlanificacionInmediata();
        }
        return idsLiberados.size();
    }

    /** Si la nueva demanda llega durante una descarga, reoptimiza al terminar el servicio. */
    private int marcarServiciosEnCursoParaReoptimizacion() {
        int marcados = 0;
        for (PlanUnidad plan : planes.values()) {
            if (!plan.stockTomado || plan.origenRescate != null
                    || plan.fase != FaseUnidad.ATENDIENDO) {
                continue;
            }
            plan.reoptimizarEnSiguienteNodo = true;
            marcados++;
        }
        return marcados;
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

    private record RetrasoPorVencimiento(LocalDateTime vencimiento,
                                           int prioridad,
                                           LocalDateTime llegadaPedido,
                                           long idPedido,
                                           long retrasoNanos) { }

    private record EvaluacionRuta(int tardios, long retrasoNanos, double tiempoAtencion,
                                 double margenMinimo, double distanciaKm,
                                 List<RetrasoPorVencimiento> prioridad) {
        /**
         * Prioriza primero cumplir la mayor cantidad de SLA y reducir el retraso total;
         * después compara el orden de las paradas, dando precedencia al vencimiento
         * más próximo. La lista prioridad conserva el orden real de la ruta evaluada.
         */
        boolean mejorQue(EvaluacionRuta otra) {
            if (tardios != otra.tardios) return tardios < otra.tardios;
            if (retrasoNanos != otra.retrasoNanos) return retrasoNanos < otra.retrasoNanos;

            int limite = Math.min(prioridad.size(), otra.prioridad.size());
            for (int i = 0; i < limite; i++) {
                RetrasoPorVencimiento a = prioridad.get(i);
                RetrasoPorVencimiento b = otra.prioridad.get(i);
                int c = a.vencimiento().compareTo(b.vencimiento());
                if (c != 0) return c < 0;
                c = Integer.compare(b.prioridad(), a.prioridad());
                if (c != 0) return c < 0;
                c = a.llegadaPedido().compareTo(b.llegadaPedido());
                if (c != 0) return c < 0;
                c = Long.compare(a.retrasoNanos(), b.retrasoNanos());
                if (c != 0) return c < 0;
            }
            if (prioridad.size() != otra.prioridad.size())
                return prioridad.size() > otra.prioridad.size();
            if (Math.abs(distanciaKm - otra.distanciaKm) > 1e-6)
                return distanciaKm < otra.distanciaKm;
            if (Math.abs(margenMinimo - otra.margenMinimo) > 1e-6)
                return margenMinimo > otra.margenMinimo;
            return tiempoAtencion + 1e-6 < otra.tiempoAtencion;
        }

        /**
         * Comparación para Operaciones día a día. Primero respeta el orden de
         * vencimientos (EDD), incluso si el pedido más urgente ya llegará tarde.
         * Solo cuando vencimiento/prioridad/antigüedad empatan se compara retraso;
         * la distancia queda como criterio posterior.
         */
        boolean mejorQuePorUrgencia(EvaluacionRuta otra) {
            int limite = Math.min(prioridad.size(), otra.prioridad.size());
            for (int i = 0; i < limite; i++) {
                RetrasoPorVencimiento a = prioridad.get(i);
                RetrasoPorVencimiento b = otra.prioridad.get(i);
                int c = a.vencimiento().compareTo(b.vencimiento());
                if (c != 0) return c < 0;
                c = Integer.compare(b.prioridad(), a.prioridad());
                if (c != 0) return c < 0;
                c = a.llegadaPedido().compareTo(b.llegadaPedido());
                if (c != 0) return c < 0;
                c = Long.compare(a.retrasoNanos(), b.retrasoNanos());
                if (c != 0) return c < 0;
            }
            if (prioridad.size() != otra.prioridad.size())
                return prioridad.size() > otra.prioridad.size();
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

    private Comparator<GrupoEntrega> comparadorUrgenciaGrupo() {
        return Comparator.comparing(GrupoEntrega::plazo)
                .thenComparing(Comparator.comparingInt((GrupoEntrega grupo) ->
                        grupo.pedidos().stream()
                                .mapToInt(pedido -> pedido.getPrioridad().ordinal())
                                .max().orElse(0)).reversed())
                .thenComparing(grupo -> grupo.primero().getIdPedido());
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

    /**
     * Secuencia operativa con prioridad y proximidad. Primero elige las paradas
     * que todavía pueden cumplir su vencimiento; entre ellas respeta el plazo
     * más próximo y usa el tiempo/distancia de llegada como desempate. Si ninguna
     * puede llegar puntual, elige la de menor tardanza estimada y luego la más
     * próxima. Esto evita los recorridos de ida y vuelta que produce ordenar solo
     * por ID o por vencimiento cuando muchos clientes comparten el mismo SLA.
     */
    private List<GrupoEntrega> recorridoOperativoPorUrgenciaYCercania(
            PlanUnidad plan, List<GrupoEntrega> paradas) {
        // EDD es el criterio dominante: nunca se adelanta una parada con
        // vencimiento posterior solo porque resulte más cercana o pueda cumplir.
        // Para igual vencimiento y prioridad, se usa la ETA Manhattan como
        // estimación barata y se confirma la ruta completa con la retícula real.
        List<GrupoEntrega> restantes = new ArrayList<>(paradas);
        List<GrupoEntrega> orden = new ArrayList<>(paradas.size());
        Nodo actual = plan.posicion;
        LocalDateTime tiempo = instanteEvento(plan);

        while (!restantes.isEmpty()) {
            GrupoEntrega elegida = null;
            LocalDateTime mejorLlegada = null;
            double mejorDistancia = Double.POSITIVE_INFINITY;

            for (GrupoEntrega parada : restantes) {
                double distancia = actual.distanciaManhattan(parada.destino())
                        * plan.distanciaNodoKm;
                LocalDateTime llegada = JornadaOperativa.avanzar(tiempo,
                        distancia / Math.max(1e-9, plan.velocidadKmh));
                if (llegada.isBefore(parada.primero().getFechaLlegada())) {
                    llegada = parada.primero().getFechaLlegada();
                }

                if (elegida == null
                        || parada.plazo().isBefore(elegida.plazo())
                        || (parada.plazo().equals(elegida.plazo())
                            && prioridadGrupo(parada) > prioridadGrupo(elegida))
                        || (parada.plazo().equals(elegida.plazo())
                            && prioridadGrupo(parada) == prioridadGrupo(elegida)
                            && (llegada.isBefore(mejorLlegada)
                                || (llegada.equals(mejorLlegada)
                                    && distancia < mejorDistancia)))) {
                    elegida = parada;
                    mejorLlegada = llegada;
                    mejorDistancia = distancia;
                }
            }

            if (elegida == null) return List.of();
            double distanciaElegida = actual.distanciaManhattan(elegida.destino())
                    * plan.distanciaNodoKm;
            LocalDateTime llegada = JornadaOperativa.avanzar(tiempo,
                    distanciaElegida / Math.max(1e-9, plan.velocidadKmh));
            if (llegada.isBefore(elegida.primero().getFechaLlegada())) {
                llegada = elegida.primero().getFechaLlegada();
            }
            tiempo = plan.servicioHoras > 0
                    ? JornadaOperativa.avanzar(llegada, plan.servicioHoras) : llegada;
            actual = elegida.destino();
            orden.add(elegida);
            restantes.remove(elegida);
        }
        return orden;
    }

    private int prioridadGrupo(GrupoEntrega grupo) {
        return grupo.pedidos().stream()
                .mapToInt(pedido -> pedido.getPrioridad().ordinal())
                .max().orElse(0);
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
        List<RetrasoPorVencimiento> prioridad = new ArrayList<>();
        for(int i=0;i<ruta.getSecuenciaPedidos().size();i++) {
            Pedido pedido = ruta.getSecuenciaPedidos().get(i);
            tiempoAtencion+=ruta.tiempoAtencionDe(i);
            double demora=ruta.retrasoDe(i);
            if(demora>0) tardios++;
            long demoraNs = !Double.isFinite(demora) ? Long.MAX_VALUE
                    : Math.max(0L, Math.round(demora*NANOS_POR_HORA));
            retraso=Math.addExact(retraso,Math.min(demoraNs, Long.MAX_VALUE - retraso));
            prioridad.add(new RetrasoPorVencimiento(pedido.getFechaLimite(),
                    pedido.getPrioridad().ordinal(), pedido.getFechaLlegada(),
                    pedido.getIdPedido(), demoraNs));
            margen=Math.min(margen,Duration.between(ruta.getInicio(),
                    pedido.getFechaLimite()).toNanos()/NANOS_POR_HORA
                    - ruta.horaCumplimientoSlaDe(i));
        }
        // No ordenar esta lista por vencimiento: el orden de inserción representa
        // la secuencia real de entregas y permite comparar si la ruta puso primero
        // el pedido cuyo plazo vence antes.
        return new EvaluacionRuta(tardios,retraso,tiempoAtencion,margen,
                ruta.getDistanciaTotalKm(),List.copyOf(prioridad));
    }

    private Ruta rutaEnCurso(PlanUnidad plan,List<Pedido> pedidos) {
        Vehiculo v=new Vehiculo(plan.idVehiculo,plan.capacidadPaquetes,plan.velocidadKmh,0,plan.posicion);
        var reglas=new pe.edu.pucp.sisrap.parametros.dominio.ReglasPlanificacion(
                plan.servicioHoras,plan.distanciaNodoKm,plan.servicioDentroPlazo,
                plan.incluirRetorno,plan.ancho,plan.alto);
        LocalDateTime inicio=instanteEvento(plan);
        if(plan.fase==FaseUnidad.ATENDIENDO)
            inicio=JornadaOperativa.avanzar(inicio,plan.servicioRestanteHoras);
        Ruta ruta=new Ruta(v,plan.almacenOrigen,plan.posicion,true,inicio,reglas);
        if(plan.stockTomado) ruta.continuarConCarga(plan.posicionAnterior);
        ruta.setAlmacenRetorno(plan.almacenRetorno);
        ruta.setNodosBloqueados(bloqueados);ruta.setCalendarioBloqueos(calendarioBloqueos);
        ruta.getSecuenciaPedidos().addAll(pedidos);
        return ruta;
    }

    private void intentarPlanificar() {
        long inicioPlanificacionTotalNs = System.nanoTime();
        actualizarCalendarioBloqueos(repositorio.cargarCalendarioBloqueos(reloj,reloj.plusHours(48)));
        // No ejecutar una búsqueda local de todas las rutas activas en cada
        // planificación global. Las rutas ya fueron ordenadas por vencimiento
        // al despacharse; los bloqueos y averías actualizan sus tramos por sus
        // propios manejadores de eventos. Reoptimizar cada vehículo al llegar a
        // cada nodo disparaba replanificaciones globales en cascada y consumía
        // el hilo que también hace avanzar el reloj simulado.
        ContextoOperativo operativo = repositorio.cargarContexto(
                perfil,
                reloj,
                configuracion.fechaHoraFin());

        ContextoPlanificacion base = operativo.contexto();
        if (configuracion.escenario() == EscenarioSimulacion.OPERACION_DIARIA
                && replanificacionPorNuevaDemandaPendiente) {
            // Se conserva una cola en memoria con los pedidos que siguen pendientes.
            // No intentamos cambiar una ruta desde mitad de un tramo: cada unidad
            // cargada queda marcada y ejecutará la comparación al llegar al siguiente
            // nodo seguro. Así la decisión no depende de que creditoHoras sea cero
            // justo en el tick de llegada del nuevo pedido.
            pedidosPendientesReplanificacion.clear();
            pedidosPendientesReplanificacion.addAll(base.getPedidos());
            int unidadesConCargaMarcadas = marcarCargasEnRutaParaReasignacion();

            // Las unidades que aún no recogieron stock sí pueden volver a competir
            // por los pedidos nuevos; se liberan ahora si ya están en un nodo, o en
            // su siguiente nodo si están recorriendo un tramo.
            int unidadesSinCargaMarcadas = marcarPlanesSinCargaParaReasignacion();
            int unidadesLiberadasEnNodo = liberarPlanesSinCargaEnNodoParaReasignacion();
            int unidadesAtendiendo = marcarServiciosEnCursoParaReoptimizacion();
            int cargasReasignadasEnSitio = 0;
            for (PlanUnidad plan : new ArrayList<>(planes.values())) {
                if (plan.replanificacionPrioritariaEnSiguienteNodo
                        && plan.stockTomado && plan.fase == FaseUnidad.IR_PEDIDO
                        && plan.entregasEnParada.isEmpty()) {
                    if (reasignarCargaAOrdenesUrgentes(plan)) cargasReasignadasEnSitio++;
                }
            }
            int rutasAjustadas = reoptimizarRutasEnCurso();
            firmaUltimaPlanificacion = null;
            // La replanificación de carga ya quedó delegada a los eventos de nodo;
            // no repetir el barrido global cada minuto simulado.
            replanificacionPorNuevaDemandaPendiente = false;

            if (unidadesLiberadasEnNodo > 0) {
                operativo = repositorio.cargarContexto(perfil, reloj, configuracion.fechaHoraFin());
                base = operativo.contexto();
            }

            long unidadesConCarga = planes.values().stream()
                    .filter(plan -> plan.stockTomado && plan.origenRescate == null)
                    .count();
            LOG.info("REPLANIFICACION_DEMANDA corrida={} hora={} pedidos_candidatos={} "
                            + "unidades_cargadas_marcadas={} unidades_sin_carga_marcadas={} "
                            + "unidades_liberadas_en_nodo={} unidades_con_carga={} "
                            + "unidades_en_servicio_marcadas={} reasignaciones_inmediatas={} rutas_reordenadas={}",
                    idSimulacion, reloj, pedidosPendientesReplanificacion.size(),
                    unidadesConCargaMarcadas, unidadesSinCargaMarcadas, unidadesLiberadasEnNodo,
                    unidadesConCarga, unidadesAtendiendo, cargasReasignadasEnSitio, rutasAjustadas);
            if (unidadesConCargaMarcadas > 0 || unidadesSinCargaMarcadas > 0) {
                mensajeEstado = "Nueva demanda prioritaria: se evaluarán las asignaciones en el siguiente nodo seguro";
            } else if (unidadesLiberadasEnNodo > 0) {
                mensajeEstado = "Nueva demanda: unidades sin carga liberadas y pedidos reevaluados";
            }
        }
        // Si una unidad aún no recogió la carga y los cambios de reloj/bloqueos
        // vuelven tardía su ruta, se libera de forma segura y se replanifica con
        // toda la flota disponible. No se transfiere mercancía que ya está a bordo.
        int liberadosSinCarga = liberarPlanesSinCargaFueraDeSla(base);
        if (liberadosSinCarga > 0) {
            operativo = repositorio.cargarContexto(perfil, reloj, configuracion.fechaHoraFin());
            base = operativo.contexto();
            firmaUltimaPlanificacion = null;
            mensajeEstado = "Se liberaron " + liberadosSinCarga
                    + " rutas sin carga por riesgo de SLA; se redistribuirán con la flota disponible";
        }
        // Una sola carga de contexto sirve tanto para la previsión como para la
        // planificación actual. La previsión usa inserción voraz acotada (40 ms),
        // no un segundo GA completo sobre pedidos que aún no han ingresado.
        prepararAnticipoSiCorresponde(base);
        int rescates = planificarRescates(base);
        if (rescates > 0) firmaUltimaPlanificacion = null;

        // Un pedido vencido pero físicamente a bordo no se puede despachar de nuevo.
        ContextoPlanificacion disponibles = excluirPedidosYaComprometidos(base);
        List<Pedido> vencidos = disponibles.getPedidos().stream()
                .filter(p -> p.getFechaLimite().isBefore(reloj)).toList();
        // Toda la cola participa en la misma planificación: primero el vencimiento
        // absoluto más próximo, aunque la ETA estimada ya sea posterior al SLA.
        List<Pedido> priorizados = ConstructorVoraz.ordenarPorUrgencia(disponibles);
        long vehiculosDisponibles = disponibles.getVehiculos().stream()
                .filter(Vehiculo::isDisponible).count();
        LOG.info("SLA_DEMANDA corrida={} hora={} pedidos_sin_compromiso={} "
                        + "pedidos_dentro_plazo={} pedidos_vencidos={} vehiculos_disponibles={}",
                idSimulacion, reloj, disponibles.getPedidos().size(),
                priorizados.size() - vencidos.size(), vencidos.size(), vehiculosDisponibles);

        // La planificación principal nunca confirma una ruta que ya proyecta
        // incumplir el SLA. Los pedidos vencidos se excluyen de esta cola y se
        // atienden en el flujo de recuperación posterior, con el retraso visible.
        try {
            planificarPedidosPorVencimiento(disponibles, priorizados, operativo);
        } finally {
            if (proximaSupervisionSla == null || !reloj.isBefore(proximaSupervisionSla)) {
                revisarRiesgoPendientes(disponibles, priorizados);
                proximaSupervisionSla = reloj.plusMinutes(INTERVALO_SUPERVISION_SLA_MIN);
            }
            // Los rescates de carga averiada ya se intentaron antes de planificar
            // la cola EDD. Repetir el mismo constructor en este punto duplicaba
            // evaluaciones sin añadir vehículos ni stock.
            if (!vencidos.isEmpty()) {
                ContextoPlanificacion despuesDeGa = contextoConPedidos(disponibles, vencidos);
                boolean hayVehiculoLibre = base.getVehiculos().stream()
                        .anyMatch(v -> v.isDisponible() && !planes.containsKey(v.getIdVehiculo()));
                if (hayVehiculoLibre) {
                    planificarRecuperacionVencidos(despuesDeGa, vencidos, operativo);
                }
            }

            // Si algún vencido sigue físicamente pendiente (por ejemplo, porque
            // toda la flota está ocupada), no esperar al ciclo normal de cinco
            // minutos: volver a intentar apenas pueda liberarse una unidad.
            if (quedanVencidosSinAsignacion(vencidos)) {
                proximaPlanificacionVirtual = reloj.plusMinutes(
                        INTERVALO_REINTENTO_PENDIENTES_MIN);
            }
        }
        LOG.info("PLANIFICACION_CICLO corrida={} hora={} total_ms={} pedidos_comprometidos={} planes_activos={}",
                idSimulacion, reloj,
                TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - inicioPlanificacionTotalNs),
                planes.values().stream().mapToInt(p -> p.idsNoEntregados().size()).sum(),
                planes.size());
    }

    /**
     * Reencola planes que todavía no recogieron paquetes cuando su ruta ya no
     * es físicamente operativa o deja de cumplir el SLA. Una unidad con carga
     * a bordo nunca se reasigna mediante este mecanismo.
     */
    private int liberarPlanesSinCargaFueraDeSla(ContextoPlanificacion contexto) {
        int liberados = 0;
        for (PlanUnidad plan : new ArrayList<>(planes.values())) {
            if (plan.stockTomado || plan.origenRescate != null
                    || plan.fase != FaseUnidad.IR_ALMACEN) continue;
            List<Pedido> pendientes = new ArrayList<>();
            if (plan.pedidoObjetivo != null) pendientes.add(plan.pedidoObjetivo);
            pendientes.addAll(plan.pedidosPendientes);
            if (pendientes.isEmpty()) continue;

            Ruta estimada = rutaEnCurso(plan, pendientes);
            estimada.setNodosBloqueados(contexto.nodosBloqueados());
            estimada.setCalendarioBloqueos(contexto.calendarioBloqueos());
            estimada.setDisponibleHasta(contexto.disponibleHasta().get(plan.idVehiculo));
            estimada.recalcular();
            // Si la unidad todavía no recogió mercancía, no debe salir a ejecutar
            // una ruta cuya ETA ya incumple el SLA. Se libera y el pedido vuelve
            // a la cola para que el planificador busque una alternativa puntual.
            // Una vez que existe carga a bordo, la custodia física se conserva y
            // la recuperación se realiza en un nodo seguro mediante el flujo de rescate.
            if (ValidadorSla.fisicamenteViable(estimada)
                    && ValidadorSla.cumplePlazos(estimada)) {
                continue;
            }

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

    private void revisarRiesgoPendientes(ContextoPlanificacion contexto, List<Pedido> pedidos) {
        List<DiagnosticoPlanificacion> diagnosticos = new ArrayList<>();
        // El diagnóstico preventivo no debe hacer producto cartesiano entre
        // miles de pedidos y toda la flota en cada evento. Se revisa el primer
        // bloque EDD; el siguiente ciclo avanza con los pedidos que sigan pendientes.
        List<Pedido> muestraPrioritaria = pedidos.stream()
                .sorted(Comparator.comparing(Pedido::getFechaLimite)
                        .thenComparing(Pedido::getFechaLlegada)
                        .thenComparing(Pedido::getIdPedido))
                .limit(MAX_PEDIDOS_SUPERVISION)
                .toList();

        Set<Long> comprometidos = new java.util.HashSet<>(Math.max(16, planes.size() * 4));
        for (PlanUnidad plan : planes.values()) {
            comprometidos.addAll(plan.idsNoEntregados());
        }

        // Primero se calcula la cota con los vehículos disponibles actualmente.
        // Si ya existe margen superior a 60 minutos, ningún vehículo futuro puede
        // mejorar la clasificación del pedido y no hace falta calcular rutas activas.
        Map<Long, Double> margenesBase = new HashMap<>(Math.max(16, pedidos.size() * 2));
        boolean necesitaDisponibilidadesFuturas = false;
        for (Pedido pedido : muestraPrioritaria) {
            if (comprometidos.contains(pedido.getIdPedido())) continue;
            double margenBase = ConstructorVoraz.holguraOptimista(pedido, contexto);
            margenesBase.put(pedido.getIdPedido(), margenBase);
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

        for (Pedido pedido : muestraPrioritaria) {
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

            String motivo = Double.isFinite(margen)
                    ? (margen < 0 ? "RIESGO_SIN_LLEGADA_PUNTUAL_ESTIMADA"
                    : margen <= 1 ? "RIESGO_PLAZO_MARGEN_MENOR_60_MIN"
                    : "PENDIENTE_REQUIERE_CONFIRMAR_RUTA")
                    : "RIESGO_SIN_VEHICULO_COMPATIBLE";
            DiagnosticoPlanificacion diagnostico = crearDiagnosticoSeguro(idPedido, motivo);
            if (diagnostico != null
                    && !motivo.equals(ultimoDiagnosticoRiesgo.put(diagnostico.idPedido(), motivo))) {
                diagnosticos.add(diagnostico);
            }
            if (margen <= 1 || !Double.isFinite(margen)) {
                // La alerta se registra en cada evaluación, pero no provoca un
                // algoritmo genético completo cada minuto simulado. Los eventos
                // reales (pedido nuevo, vehículo liberado, avería o bloqueo)
                // siguen solicitando replanificación inmediata. Como respaldo,
                // el horizonte de riesgo se reevalúa cada 5 minutos simulados.
                LocalDateTime siguienteRevision = reloj.plusMinutes(INTERVALO_PLANIFICACION_MIN);
                if (proximaPlanificacionVirtual == null
                        || proximaPlanificacionVirtual.isBefore(reloj)
                        || proximaPlanificacionVirtual.isAfter(siguienteRevision)) {
                    proximaPlanificacionVirtual = siguienteRevision;
                }
                mensajeEstado = "Alerta de plazo: existen pedidos pendientes sin margen suficiente; "
                        + "se revisarán alternativas";
            }
        }
        registrarDiagnosticosMejorEsfuerzo(diagnosticos, "supervisión de vencimientos");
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

    private void planificarPedidosPorVencimiento(
            ContextoPlanificacion disponibles,
            List<Pedido> pedidosPriorizados,
            ContextoOperativo operativo) {
        if (pedidosPriorizados.isEmpty()) {
            firmaUltimaPlanificacion = null;
            return;
        }
        boolean operacionDiaria = configuracion.escenario()
                == EscenarioSimulacion.OPERACION_DIARIA;
        // En operación diaria la planificación principal solo promete pedidos
        // cuyo SLA todavía puede cumplirse. Los ya vencidos se atienden mediante
        // planificarRecuperacionVencidos(), que registra el incumplimiento y
        // continúa la entrega sin confundirla con una entrega puntual.
        List<Pedido> demandaVigente = operacionDiaria
                ? pedidosPriorizados.stream()
                    .filter(p -> p.getFechaLimite().isAfter(reloj))
                    .toList()
                : pedidosPriorizados;
        if (demandaVigente.isEmpty()) {
            firmaUltimaPlanificacion = null;
            return;
        }
        ContextoPlanificacion contextoCola = contextoConPedidos(disponibles, demandaVigente);
        List<Pedido> pedidosDespachables;
        if (operacionDiaria) {
            // En operaciones reales, la prioridad de 36 h es un compromiso de
            // entrega, no una instrucción para ocultar el pedido hasta una ventana
            // JIT. Todos los pedidos registrados y aún vigentes entran al mismo
            // planificador; este decide vehículos, consolidación y rutas utilizando
            // capacidades, costos, ubicaciones, bloqueos y SLA reales.
            // La salida física se produce únicamente para las rutas aceptadas por
            // las validaciones operativas que siguen a la optimización.
            pedidosDespachables = PoliticaDespachoOperativo.seleccionar(demandaVigente);
            long urgentes = pedidosDespachables.stream()
                    .filter(p -> p.getPrioridad().esPriorizado()).count();
            long regularesIncluidos = pedidosDespachables.stream()
                    .filter(p -> !p.getPrioridad().esPriorizado()).count();
            LOG.info("PLANIFICACION_DEMANDA_REGISTRADA corrida={} hora={} priorizados={} "
                            + "regulares_incluidos={} total_pedidos={}",
                    idSimulacion, reloj, urgentes, regularesIncluidos,
                    pedidosDespachables.size());
        } else {
            pedidosDespachables = ConsolidadorDespachos
                    .seleccionarPedidosDespachables(pedidosPriorizados, contextoCola, false);
        }
        if (pedidosDespachables.isEmpty()) {
            mensajeEstado = "No hay pedidos vigentes disponibles para planificar";
            firmaUltimaPlanificacion = null;
            proximaPlanificacionVirtual = reloj.plusMinutes(INTERVALO_REINTENTO_PENDIENTES_MIN);
            LOG.info("PLANIFICACION_SIN_DEMANDA corrida={} hora={} pedidos_recibidos={}",
                    idSimulacion, reloj, pedidosPriorizados.size());
            return;
        }
        if (pedidosDespachables.size() < demandaVigente.size()) {
            LOG.warn("PLANIFICACION_DEMANDA_INCOMPLETA corrida={} hora={} incluidos={} vigentes={}",
                    idSimulacion, reloj, pedidosDespachables.size(), demandaVigente.size());
        }
        // Operación Día a Día planifica todos los pedidos reales ya registrados.
        // 5D/colapso conservan su política experimental de ventana segura.
        ContextoPlanificacion contexto = contextoConPedidos(disponibles, pedidosDespachables);
        boolean hayDisponibles = contexto.getVehiculos().stream()
                .anyMatch(v -> v.isDisponible() && !planes.containsKey(v.getIdVehiculo()));
        if (!hayDisponibles) {
            registrarDiagnosticosSinRuta(contexto.getPedidos(), "SIN_VEHICULOS_DISPONIBLES");
            long unidadesConCarga = planes.values().stream()
                    .filter(plan -> plan.stockTomado && plan.origenRescate == null)
                    .count();
            long unidadesPendientesDeLiberacion = planes.values().stream()
                    .filter(plan -> !plan.stockTomado && plan.origenRescate == null
                            && plan.fase == FaseUnidad.IR_ALMACEN
                            && plan.reoptimizarEnSiguienteNodo)
                    .count();
            LOG.info("DEMANDA_EN_ESPERA corrida={} hora={} pedidos_pendientes={} "
                            + "unidades_con_carga={} unidades_esperando_nodo_seguro={}",
                    idSimulacion, reloj, contexto.getPedidos().size(),
                    unidadesConCarga, unidadesPendientesDeLiberacion);
            // La carga física ya recogida no se transfiere a otra unidad. Esos
            // pedidos nuevos permanecen priorizados en cola hasta que una unidad
            // complete su ruta; las unidades aún sin carga se liberan al nodo seguro.
            mensajeEstado = unidadesPendientesDeLiberacion > 0
                    ? "Pedidos pendientes priorizados; se liberarán unidades sin carga al llegar al siguiente nodo"
                    : "Pedidos pendientes priorizados; la flota transporta carga y se reasignará al quedar disponible";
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
        int cantidadTareas = contexto.getPedidos().size();
        int poblacionMaxima = operacionDiaria
                ? (cantidadTareas > 192 ? 4 : cantidadTareas > 64 ? 6 : 12) : 12;
        int generacionesMaximas = operacionDiaria
                ? (cantidadTareas > 192 ? 2 : cantidadTareas > 64 ? 4 : 14) : 14;
        long presupuestoGaMs = operacionDiaria
                ? presupuestoGaOperativoMs(cantidadTareas) : 120L;
        ParametrosAlgoritmo parametros = new ParametrosAlgoritmo(
                parametrosAcotados(operativo.configuracion(), poblacionMaxima,
                        generacionesMaximas, presupuestoGaMs),
                semilla);
        FuncionObjetivo objetivo = new FuncionObjetivo(
                operativo.configuracion(),
                contexto);
        AlgoritmoGenetico planificador = new AlgoritmoGenetico(parametros, objetivo,
                presupuestoGaMs);

        Solucion solucion = vehiculoAnticipado.isEmpty()
                ? planificador.planificar(contexto)
                : planificador.replanificar(semillaDesdePrevision(contexto), contexto);
        // `disponibles` ya descuenta, en excluirPedidosYaComprometidos(),
        // el stock reservado por las unidades que todavía se dirigen al almacén.
        // Volver a pasar esas mismas reservas al consolidador/protector las restaba
        // por segunda vez y hacía aparecer almacenes sin stock antes de tiempo.
        Map<String, Integer> reservasAdicionales = Map.of();
        // Ninguna ruta que ya se sabe tardía se despacha como si fuese una
        // solución operativa aceptable. En Operaciones Día a Día, los pedidos
        // que vencen se separan arriba y pasan al flujo explícito de recuperación.
        // Así el operador recibe el déficit antes del vencimiento y puede añadir
        // capacidad, en lugar de descubrirlo cuando el vehículo llega tarde.
        boolean permitirTardios = false;
        ConsolidadorDespachos.consolidar(solucion, contexto, reservasAdicionales, permitirTardios);
        // Validar después de elegir el retorno, incluyendo su mantenimiento.
        int pedidosPropuestosPorGa = solucion.getRutas().stream()
                .mapToInt(r -> r.getSecuenciaPedidos().size()).sum();
        long vehiculosLibresAntes = contexto.getVehiculos().stream()
                .filter(Vehiculo::isDisponible)
                .filter(v -> !planes.containsKey(v.getIdVehiculo()))
                .count();
        long inicioProteccionNs = System.nanoTime();
        solucion = ProtectorPlazos.proteger(contexto, solucion, objetivo, semilla,
                reservasAdicionales, permitirTardios);
        // El protector puede agregar rutas de cobertura después de la primera
        // compactación. Volver a compactar aquí evita despachar esas rutas nuevas
        // sin intentar consolidarlas con las ya abiertas en el mismo plan.
        ConsolidadorDespachos.consolidar(solucion, contexto, reservasAdicionales, permitirTardios);
        objetivo.actualizarContexto(contexto);
        objetivo.calcular(solucion);
        long proteccionMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - inicioProteccionNs);
        int pedidosDespuesProtector = solucion.getRutas().stream()
                .mapToInt(r -> r.getSecuenciaPedidos().size()).sum();
        int pedidosSinRuta = solucion.getPedidosNoAsignados().size();
        LOG.info("SLA_COBERTURA corrida={} hora={} pedidos_elegibles={} vehiculos_libres={} "
                        + "pedidos_GA={} pedidos_finales={} recuperados_en_cobertura={} "
                        + "sin_asignar={} tardios={} protector_ms={}",
                idSimulacion, reloj, contexto.getPedidos().size(), vehiculosLibresAntes,
                pedidosPropuestosPorGa, pedidosDespuesProtector,
                Math.max(0, pedidosDespuesProtector - pedidosPropuestosPorGa),
                pedidosSinRuta, solucion.getPedidosTardios(), proteccionMs);
        if (pedidosSinRuta > 0 && vehiculosLibresAntes > 0) {
            LOG.warn("SLA_COBERTURA_INCOMPLETA corrida={} hora={} quedan_pedidos={} "
                            + "vehiculos_libres={} revisar_factibilidad_SLA_capacidad_stock_bloqueos_o_presupuesto",
                    idSimulacion, reloj, pedidosSinRuta, vehiculosLibresAntes);
        }

        List<PlanUnidad> nuevos = new ArrayList<>();
        List<Ruta> rutasAceptadas = new ArrayList<>();
        List<Long> pedidosAsignados = new ArrayList<>();
        List<Pedido> rutasRechazadasPorSla = new ArrayList<>();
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
                    || ruta.cargaTotal() > ruta.getVehiculo().getCapacidadPaquetes()) {
                continue;
            }
            if (!permitirTardios && !ValidadorSla.cumplePlazos(ruta)) {
                rutasRechazadasPorSla.addAll(ruta.getSecuenciaPedidos());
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
            if (!rutasRechazadasPorSla.isEmpty()) {
                registrarDiagnosticosSinRuta(rutasRechazadasPorSla,
                        "RECHAZADO_POR_ETA_TARDIA_SLA");
            }
            registrarDiagnosticosSinRuta(contexto.getPedidos(), "SIN_RUTA_ACEPTADA");
            int paquetesUrgentesSinRuta = paquetesPrioritariosSinRuta(contexto.getPedidos());
            if (paquetesUrgentesSinRuta > 0) {
                registrarAlertaCapacidadSla(paquetesUrgentesSinRuta, 0);
                mensajeEstado = mensajeAlertaCapacidadSla(paquetesUrgentesSinRuta);
            } else {
                mensajeEstado = solucion.getPedidosNoAsignados().isEmpty()
                        ? "No hubo rutas nuevas"
                        : "Hay pedidos pendientes sin vehículo/ruta físicamente factible";
            }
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
        // Última barrera transaccional: exige integridad física y puntualidad
        // para todas las rutas nuevas. Los pedidos que ya vencieron se recuperan
        // por el flujo separado y conservan su incumplimiento visible.
        boolean incumpleSla = ejecutable.getPedidosTardios() > 0
                || rutasAceptadas.stream().anyMatch(r -> !ValidadorSla.cumplePlazos(r));
        if (ejecutable.getValorV() > 0.0 || ejecutable.getValorN() > 0
                || (!permitirTardios && incumpleSla)) {
            registrarDiagnosticosSinRuta(pedidosDespachados,
                    "PLAN_RECHAZADO_POR_RESTRICCIONES_OPERATIVAS");
            mensajeEstado = "No se despachó el plan por restricciones físicas u operativas";
            firmaUltimaPlanificacion = null;
            return;
        }

        Set<Long> idsEnRutasRechazadasPorSla = rutasRechazadasPorSla.stream()
                .map(Pedido::getIdPedido)
                .collect(java.util.stream.Collectors.toSet());
        if (!rutasRechazadasPorSla.isEmpty()) {
            registrarDiagnosticosSinRuta(rutasRechazadasPorSla,
                    "RUTA_RECHAZADA_POR_ETA_FUERA_DE_SLA");
        }
        registrarDiagnosticosSinRuta(contexto.getPedidos().stream()
                .filter(p -> !pedidosAsignados.contains(p.getIdPedido()))
                .filter(p -> !idsEnRutasRechazadasPorSla.contains(p.getIdPedido()))
                .toList(), "SIN_ASIGNACION_EN_CICLO");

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
        if (!pedidosPendientesReplanificacion.isEmpty()) {
            Set<Long> asignadosEnEsteCiclo = new HashSet<>(pedidosAsignados);
            pedidosPendientesReplanificacion.removeIf(
                    pedido -> asignadosEnEsteCiclo.contains(pedido.getIdPedido()));
            limpiarColaReplanificacionSiTermino();
        }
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

        // Contar desde el contexto original y descontar únicamente pedidos que
        // realmente quedaron en rutas aceptadas. Una ruta propuesta por el GA
        // pero rechazada por ETA/SLA no debe desaparecer del diagnóstico.
        Set<Long> idsConRutaAceptada = new HashSet<>(pedidosAsignados);
        List<Pedido> pedidosSinRutaAceptada = contexto.getPedidos().stream()
                .filter(p -> !idsConRutaAceptada.contains(p.getIdPedido()))
                .toList();
        int paquetesUrgentesSinRuta = paquetesPrioritariosSinRuta(pedidosSinRutaAceptada);
        if (paquetesUrgentesSinRuta > 0) {
            mensajeEstado = mensajeAlertaCapacidadSla(paquetesUrgentesSinRuta);
            registrarAlertaCapacidadSla(paquetesUrgentesSinRuta, nuevos.size());
        } else {
            mensajeEstado = "Planificación generada: " + nuevos.size()
                    + " rutas nuevas | todas las rutas nuevas tienen ETA dentro del SLA";
        }
    }

    private int paquetesPrioritariosSinRuta(List<Pedido> pedidos) {
        if (pedidos == null || pedidos.isEmpty()) return 0;
        return pedidos.stream()
                .filter(p -> p.getPrioridad().esPriorizado())
                .filter(p -> p.getFechaLimite().isAfter(reloj))
                .mapToInt(Pedido::getCantidadQq)
                .sum();
    }

    private void registrarAlertaCapacidadSla(int paquetes, int rutasNuevas) {
        LOG.error("ALERTA_CAPACIDAD_SLA corrida={} hora={} paquetes_urgentes_sin_ruta={} "
                        + "equivalencia_teorica_motos={} equivalencia_teorica_autos={} rutas_nuevas={}",
                idSimulacion, reloj, paquetes, (paquetes + 7) / 8,
                (paquetes + 23) / 24, rutasNuevas);
    }

    private String mensajeAlertaCapacidadSla(int paquetes) {
        int motos = (paquetes + 7) / 8;
        int autos = (paquetes + 23) / 24;
        return "ALERTA SLA: " + paquetes + " paquetes prioritarios sin ruta puntual. "
                + "Refuerzo teórico equivalente: " + motos + " motos o " + autos
                + " autos. La equivalencia es de capacidad; confirmar ubicación y ETA antes de aceptar el compromiso.";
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
        for (PlanUnidad plan : planes.values()) {
            if (!plan.stockTomado && plan.origenRescate == null
                    && plan.fase == FaseUnidad.IR_ALMACEN) {
                // Stock ya comprometido para unidades que aún van a cargar.
                reservas.merge(plan.almacenOrigen.getIdAlmacen(),
                        plan.cargaInicial, Integer::sum);
            } else if (plan.fase == FaseUnidad.RETORNANDO && !plan.retornoMantenimiento
                    && plan.almacenRetorno != null) {
                // Reservar capacidad de recarga para la unidad que vuelve vacía.
                // Sin esta reserva, una ruta nueva puede consumir el saldo y dejar
                // a la unidad retornada otra vez sin carga disponible.
                reservas.merge(plan.almacenRetorno.getIdAlmacen(),
                        plan.capacidadPaquetes, Integer::sum);
            }
        }
        List<Almacen> libres = base.getAlmacenes().stream().map(a -> {
            if (a.getCapacidadMaxima() == null) return a;
            int stockFisico = a.getStockActual() == null ? 0 : a.getStockActual();
            int stockLibre = Math.max(0, stockFisico - reservas.getOrDefault(a.getIdAlmacen(), 0));
            return new Almacen(a.getIdAlmacen(), a.getUbicacion(), a.getCapacidadMaxima(), stockLibre);
        }).toList();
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

    /**
     * Convierte el identificador operativo (que puede ser negativo si representa
     * una fracción interna) al identificador visible del pedido padre. Si no se
     * puede resolver a un ID persistente positivo, omite el diagnóstico: nunca
     * se debe fabricar un ID ni interrumpir el movimiento de los vehículos.
     */
    private DiagnosticoPlanificacion crearDiagnosticoSeguro(long idPedidoPlanificado,
                                                              String motivo) {
        if (idSimulacion == null || reloj == null || motivo == null || motivo.isBlank()) return null;
        try {
            long visible = repositorio.idPedidoVisible(idPedidoPlanificado);
            if (visible <= 0) {
                LOG.warn("DIAGNOSTICO_OMITIDO corrida={} reloj={} id_planificado={} motivo={} "
                                + "causa=ID_VISIBLE_NO_RESOLUBLE",
                        idSimulacion, reloj, idPedidoPlanificado, motivo);
                return null;
            }
            return new DiagnosticoPlanificacion(reloj, visible, motivo);
        } catch (RuntimeException ex) {
            LOG.warn("DIAGNOSTICO_OMITIDO corrida={} reloj={} id_planificado={} motivo={}",
                    idSimulacion, reloj, idPedidoPlanificado, motivo, ex);
            return null;
        }
    }

    /** La escritura de diagnósticos es best-effort y nunca es parte del ciclo operativo. */
    private void registrarDiagnosticosMejorEsfuerzo(List<DiagnosticoPlanificacion> diagnosticos,
                                                     String origen) {
        if (idSimulacion == null || diagnosticos == null || diagnosticos.isEmpty()) return;
        try {
            repositorio.registrarDiagnosticos(idSimulacion, diagnosticos);
        } catch (RuntimeException ex) {
            LOG.warn("DIAGNOSTICOS_NO_PERSISTIDOS corrida={} reloj={} origen={} cantidad={}; "
                            + "la operación continúa",
                    idSimulacion, reloj, origen, diagnosticos.size(), ex);
        }
    }

    private void registrarDiagnosticosRecuperacion(List<Pedido> pedidos, String motivo) {
        if (idSimulacion == null || reloj == null || pedidos == null || pedidos.isEmpty()) return;
        Map<Long, DiagnosticoPlanificacion> registros = new LinkedHashMap<>();
        for (Pedido pedido : pedidos) {
            if (pedido == null) continue;
            DiagnosticoPlanificacion diagnostico = crearDiagnosticoSeguro(
                    pedido.getIdPedido(), motivo);
            if (diagnostico != null) registros.putIfAbsent(diagnostico.idPedido(), diagnostico);
        }
        registrarDiagnosticosMejorEsfuerzo(new ArrayList<>(registros.values()),
                "recuperación de pedidos");
    }

    private void registrarDiagnosticosSinRuta(List<Pedido> pedidos, String motivo) {
        if (idSimulacion == null || reloj == null || pedidos == null) return;
        Map<Long, DiagnosticoPlanificacion> registros = new LinkedHashMap<>();
        for (Pedido pedido : pedidos) {
            if (pedido == null || pedido.getFechaLimite() == null) continue;
            long restante = java.time.Duration.between(reloj, pedido.getFechaLimite()).toMinutes();
            if (restante > 240) continue;
            DiagnosticoPlanificacion diagnostico = crearDiagnosticoSeguro(
                    pedido.getIdPedido(), motivo);
            if (diagnostico != null) registros.putIfAbsent(diagnostico.idPedido(), diagnostico);
        }
        registrarDiagnosticosMejorEsfuerzo(new ArrayList<>(registros.values()),
                "pedidos sin ruta");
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
                            entregasEnCliente.add(new EntregaEnCliente(
                                    plan.idVehiculo, entrega.getIdPedido(), plan.servicioRestanteHoras));
                        plan.entregasEnParada.clear(); plan.pedidoObjetivo = null;
                    } else if (plan.pedidoObjetivo != null) {
                        plan.pedidosPendientes.addFirst(plan.pedidoObjetivo); plan.pedidoObjetivo = null;
                    }
                    var c = repositorio.cargarContexto(perfil,reloj,configuracion.fechaHoraFin()).contexto();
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
                        plan.idVehiculo, entrega.getIdPedido(), plan.servicioRestanteHoras));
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
                        perfil, reloj, configuracion.fechaHoraFin());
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
            entrega.horasRestantes = Math.max(0.0, entrega.horasRestantes - horasEfectivas);
            if (entrega.horasRestantes <= 1e-9
                    && entregarPedido(entrega.idVehiculo, entrega.idPedido, reloj)) {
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
                        .map(p -> new RegistroEnvios.Parte(p.getIdPedido(), p.getCantidadQq())).toList(),
                        carga.planSuspendido.idVehiculo);
                carga.pendientes.remove(i); carga.pendientes.addAll(i,partes); i+=partes.size()-1;
            }
            List<Pedido> candidatos=carga.pendientes.stream()
                    .filter(p -> !carga.reservados.containsKey(p.getIdPedido()))
                    // En el primer intento se atiende toda la cola por vencimiento;
                    // el segundo intento queda como respaldo específico de vencidos.
                    .filter(p -> !recuperarVencidos || p.getFechaLimite().isBefore(reloj))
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
                    // La carga averiada también se rescata aunque la ETA sea tardía.
                    // Se respeta el orden por vencimiento y se registra el retraso.
                    ruta=prueba;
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
        Set<String> anteriores = bloqueados;
        Set<String> actuales = repositorio.cargarNodosBloqueados(reloj);
        if (actuales.equals(anteriores)) {
            return false;
        }

        Set<String> tramosNuevos = new java.util.HashSet<>(actuales);
        tramosNuevos.removeAll(anteriores);
        bloqueados = actuales;

        if (!tramosNuevos.isEmpty()) {
            // Un cierre que empieza puede invalidar tramos varios nodos por
            // delante: recalculamos desde el siguiente nodo seguro.
            recalcularRutasActivasPorBloqueos();
            proximaPlanificacionVirtual = reloj;
            nanoUltimaPlanificacion = 0L;
            firmaUltimaPlanificacion = null;
        }
        // Si un cierre termina naturalmente, no forzamos a los vehículos a
        // abandonar un desvío válido para volver bruscamente a la ruta anterior.
        // Las rutas que esperaban la reapertura ya tienen su hora de salida
        // programada y continuarán por el tramo directo al llegar ese instante.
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
                    List<Pedido> sinConfirmar = new ArrayList<>();
                    for (Pedido entregado : plan.entregasEnParada) {
                        if (!entregarPedido(plan.idVehiculo, entregado.getIdPedido(), instanteEvento(plan))) {
                            sinConfirmar.add(entregado);
                        }
                    }
                    if (!sinConfirmar.isEmpty()) {
                        // El vehículo ya atendió al cliente, pero no se pudo
                        // confirmar la custodia exacta del envío. Mantenerlo en
                        // el nodo y reintentar; nunca descartar el pedido.
                        plan.entregasEnParada.clear();
                        plan.entregasEnParada.addAll(sinConfirmar);
                        plan.pedidoObjetivo = sinConfirmar.get(0);
                        plan.servicioRestanteHoras = 0;
                        plan.creditoHoras = 0;
                        break;
                    }
                    plan.entregasEnParada.clear();
                    plan.pedidoObjetivo = null;
                    prepararDespuesDeEntrega(plan, finalizados);
                    if (finalizados.contains(plan.idVehiculo)) {
                        break;
                    }
                    // Terminó la descarga: la unidad está en un nodo seguro y la
                    // carga restante aún puede redirigirse a clientes más urgentes.
                    if (plan.replanificacionPrioritariaEnSiguienteNodo
                            && plan.stockTomado && plan.fase == FaseUnidad.IR_PEDIDO
                            && plan.entregasEnParada.isEmpty()) {
                        reasignarCargaAOrdenesUrgentes(plan);
                    }
                    if (plan.reoptimizarEnSiguienteNodo && plan.stockTomado
                            && plan.fase == FaseUnidad.IR_PEDIDO
                            && plan.entregasEnParada.isEmpty()) {
                        reoptimizarRutasEnCurso(plan.idVehiculo, true);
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
                    if (liberarUnidadSinCargaMarcada(plan, finalizados)) {
                        break;
                    }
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
                // La marca se conserva hasta procesar la decisión en este nodo:
                // liberar una unidad que aún no cargó o reordenar las entregas a bordo.
                indicadores.registrarTramo(plan.idVehiculo, plan.distanciaNodoKm);
                LocalDateTime finMovimiento = instanteEvento(plan);
                registrarMovimientoRecorrido(plan, inicioMovimiento, finMovimiento, horasPorNodo);

                if (liberarUnidadSinCargaMarcada(plan, finalizados)) {
                    break;
                }

                if (plan.camino.isEmpty() && mismaPosicion(plan.posicion, plan.destinoActual)) {
                    procesarLlegada(plan, finalizados);
                    if (finalizados.contains(plan.idVehiculo)) {
                        break;
                    }
                }
                // La unidad acaba de alcanzar un nodo de la retícula. Se puede
                // cambiar aquí el destinatario de la carga genérica sin alterar
                // la posición visual ni interrumpir un tramo en curso.
                if (plan.replanificacionPrioritariaEnSiguienteNodo
                        && plan.stockTomado && plan.fase == FaseUnidad.IR_PEDIDO
                        && plan.entregasEnParada.isEmpty()) {
                    reasignarCargaAOrdenesUrgentes(plan);
                }
                if (plan.reoptimizarEnSiguienteNodo && plan.stockTomado
                        && plan.fase == FaseUnidad.IR_PEDIDO
                        && plan.entregasEnParada.isEmpty()) {
                    reoptimizarRutasEnCurso(plan.idVehiculo, true);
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
                    List<Pedido> sinConfirmar = new ArrayList<>();
                    for (Pedido entrega : plan.entregasEnParada) {
                        if (!entregarPedido(plan.idVehiculo, entrega.getIdPedido(), instanteEvento(plan))) {
                            sinConfirmar.add(entrega);
                        }
                    }
                    if (sinConfirmar.isEmpty()) {
                        plan.entregasEnParada.clear();
                        plan.pedidoObjetivo = null;
                        prepararDespuesDeEntrega(plan, finalizados);
                    } else {
                        plan.entregasEnParada.clear();
                        plan.entregasEnParada.addAll(sinConfirmar);
                        plan.pedidoObjetivo = sinConfirmar.get(0);
                        // Evita consumir el crédito restante y repetir el intento
                        // dentro del mismo tick si falta confirmar la custodia.
                        plan.creditoHoras = 0;
                    }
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
        // Las unidades que regresan por mantenimiento deben volver al Central,
        // donde se concentra la recepción de mercancía recuperada.
        if (plan.incluirRetorno && !plan.retornoMantenimiento) {
            ContextoPlanificacion c = repositorio.cargarContexto(
                    perfil, reloj, configuracion.fechaHoraFin()).contexto();
            Almacen elegido = null;
            LocalDateTime mejor = null;

            for (Almacen almacen : c.getAlmacenes()) {
                if (!puedeAbastecerVehiculoAlRegresar(almacen, plan)) continue;
                var trayecto = pe.edu.pucp.sisrap.planificador.dominio.modelo.DistanciaReticula
                        .trayectoTemporal(plan.posicion, almacen.getUbicacion(), plan.posicionAnterior,
                                reloj, plan.velocidadKmh, plan.distanciaNodoKm,
                                bloqueados, calendarioBloqueos, plan.ancho, plan.alto);
                if (trayecto.isPresent() && (mejor == null
                        || trayecto.get().llegada().isBefore(mejor))) {
                    elegido = almacen;
                    mejor = trayecto.get().llegada();
                }
            }

            // Si el Central y los intermedios con capacidad suficiente están
            // inaccesibles por bloqueos, se permite el almacén alcanzable con
            // saldo parcial. Es preferible a dejar la unidad sin retorno; al
            // siguiente ciclo solo se le asignará una carga que quepa en ese stock.
            if (elegido == null) {
                for (Almacen almacen : c.getAlmacenes()) {
                    if (stockLibreParaRecarga(almacen, plan) <= 0) continue;
                    var trayecto = pe.edu.pucp.sisrap.planificador.dominio.modelo.DistanciaReticula
                            .trayectoTemporal(plan.posicion, almacen.getUbicacion(), plan.posicionAnterior,
                                    reloj, plan.velocidadKmh, plan.distanciaNodoKm,
                                    bloqueados, calendarioBloqueos, plan.ancho, plan.alto);
                    if (trayecto.isPresent() && (mejor == null
                            || trayecto.get().llegada().isBefore(mejor))) {
                        elegido = almacen;
                        mejor = trayecto.get().llegada();
                    }
                }
                if (elegido != null) {
                    LOG.warn("RETORNO_CON_STOCK_PARCIAL corrida={} vehiculo={} almacen={} stock_disponible={} capacidad_vehiculo={}",
                            idSimulacion, plan.idVehiculo, elegido.getIdAlmacen(),
                            stockLibreParaRecarga(elegido, plan), plan.capacidadPaquetes);
                }
            }

            // El Central tiene inventario ilimitado y queda como alternativa
            // natural cuando un intermedio ya no puede cargar la capacidad útil
            // del vehículo. Si no hay ningún trayecto alcanzable, se conserva el
            // retorno previamente validado por la ruta.
            if (elegido != null) {
                if (plan.almacenRetorno == null
                        || !plan.almacenRetorno.getIdAlmacen().equals(elegido.getIdAlmacen())) {
                    LOG.info("ALMACEN_RETORNO_REASIGNADO corrida={} vehiculo={} almacen={} stock={} capacidad={}",
                            idSimulacion, plan.idVehiculo, elegido.getIdAlmacen(),
                            elegido.getStockActual(), plan.capacidadPaquetes);
                }
                plan.almacenRetorno = elegido;
            }
        }
        if (plan.incluirRetorno && plan.almacenRetorno != null
                && !mismaPosicion(plan.posicion, plan.almacenRetorno.getUbicacion())) {
            plan.fase = FaseUnidad.RETORNANDO;
            plan.destinoActual = null;
            return;
        }
        finalizarPlan(plan, finalizados);
    }

    /**
     * Evita devolver una unidad a un almacén intermedio con saldo insuficiente
     * para volver a ponerla a trabajar a plena capacidad. También reserva stock
     * para vehículos que ya están retornando o que todavía van a recoger carga.
     */
    private boolean puedeAbastecerVehiculoAlRegresar(Almacen almacen, PlanUnidad plan) {
        return almacen.getCapacidadMaxima() == null
                || stockLibreParaRecarga(almacen, plan) >= plan.capacidadPaquetes;
    }

    private long stockLibreParaRecarga(Almacen almacen, PlanUnidad plan) {
        if (almacen.getCapacidadMaxima() == null) return Long.MAX_VALUE;
        Integer stockActual = almacen.getStockActual();
        if (stockActual == null || stockActual <= 0) return 0L;

        long comprometido = 0L;
        for (PlanUnidad otro : planes.values()) {
            if (otro.idVehiculo.equals(plan.idVehiculo)) continue;
            if (!otro.almacenOrigen.getIdAlmacen().equals(almacen.getIdAlmacen())
                    && (otro.almacenRetorno == null
                    || !otro.almacenRetorno.getIdAlmacen().equals(almacen.getIdAlmacen()))) {
                continue;
            }
            // La carga de una ruta que aún va al almacén ya está reservada en
            // el stock lógico; no permitir que un retorno prometa ese mismo stock.
            if (!otro.stockTomado && otro.origenRescate == null
                    && otro.fase == FaseUnidad.IR_ALMACEN
                    && otro.almacenOrigen.getIdAlmacen().equals(almacen.getIdAlmacen())) {
                comprometido += otro.cargaInicial;
            } else if (otro.fase == FaseUnidad.RETORNANDO && !otro.retornoMantenimiento
                    && otro.almacenRetorno != null
                    && otro.almacenRetorno.getIdAlmacen().equals(almacen.getIdAlmacen())) {
                comprometido += otro.capacidadPaquetes;
            }
        }
        return Math.max(0L, (long) stockActual - comprometido);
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

    /**
     * Libera una asignación todavía no cargada al alcanzar un nodo de la retícula.
     * Nunca cancela mercancía que ya fue retirada del almacén ni unidades de rescate.
     */
    private boolean liberarUnidadSinCargaMarcada(PlanUnidad plan, List<String> finalizados) {
        if (plan == null || !plan.reoptimizarEnSiguienteNodo || plan.stockTomado
                || plan.origenRescate != null || plan.fase != FaseUnidad.IR_ALMACEN) {
            return false;
        }

        plan.reoptimizarEnSiguienteNodo = false;
        plan.creditoHoras = 0.0;
        plan.camino.clear();
        plan.salidasCamino.clear();
        cancelarRutaProgramada(plan);
        reencolarPedidos(plan);
        repositorio.actualizarEstadoVehiculo(plan.idVehiculo, "DISPONIBLE");
        registrarEventoRecorrido(plan, "REPLANIFICACION");
        finalizados.add(plan.idVehiculo);
        programarPlanificacionInmediata();
        mensajeEstado = "Nueva demanda: una unidad sin carga fue liberada para reasignar pedidos por urgencia";
        return true;
    }

    private boolean entregarPedido(String idVehiculo, long idPedido, LocalDateTime instante) {
        // La llegada real y el fin del servicio deben corresponder al mismo
        // vehículo que posee la fracción. No se permite marcar una reserva de
        // rescate o una línea todavía programada como entrega efectiva.
        String claveEntrega = idVehiculo + "|" + idPedido;
        if (!envios.puedeRegistrarEntrega(idVehiculo, idPedido)) {
            if (entregasSinRegistroAdvertidas.add(claveEntrega)) {
                LOG.error("Corrida {}: entrega pendiente de confirmación; falta llegada válida "
                                + "para la custodia vehiculo={} pedido={} hora={}",
                        idSimulacion, idVehiculo, idPedido, instante);
            }
            return false;
        }
        if (!repositorio.entregarPedido(idPedido, instante)) {
            if (entregasSinRegistroAdvertidas.add(claveEntrega)) {
                LOG.error("Corrida {}: la persistencia rechazó la entrega; pedido={} vehículo={} hora={}",
                        idSimulacion, idPedido, idVehiculo, instante);
            }
            return false;
        }
        if (!envios.registrarEntrega(idVehiculo, idPedido, instante)) {
            throw new IllegalStateException("La línea de envío cambió durante la confirmación de entrega: "
                    + idPedido + " / " + idVehiculo);
        }
        entregasSinRegistroAdvertidas.remove(claveEntrega);
        return true;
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
        private final String idVehiculo;
        private final long idPedido;
        private double horasRestantes;

        private EntregaEnCliente(String idVehiculo, long idPedido, double horasRestantes) {
            this.idVehiculo = idVehiculo;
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
        private final int capacidadPaquetes;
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
        /** Nueva demanda: compara/reasigna carga al siguiente nodo seguro. */
        private boolean replanificacionPrioritariaEnSiguienteNodo;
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
                int capacidadPaquetes,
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
            this.capacidadPaquetes = Math.max(1, capacidadPaquetes);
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
            return new PlanUnidad(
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
                    ruta.getVehiculo().getCapacidadPaquetes(),
                    new Nodo(actual.getX(), actual.getY()));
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
                    cantidad, vehiculo.getCapacidadPaquetes(), vehiculo.getPosicionActual());
            plan.origenRescate = carga;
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
