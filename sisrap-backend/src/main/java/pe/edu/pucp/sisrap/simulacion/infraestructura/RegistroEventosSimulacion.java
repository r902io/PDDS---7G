package pe.edu.pucp.sisrap.simulacion.infraestructura;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import pe.edu.pucp.sisrap.simulacion.dominio.EventoSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.LoteMovimientosVehiculo;
import pe.edu.pucp.sisrap.simulacion.dominio.PaginaEventosSimulacion;
import pe.edu.pucp.sisrap.simulacion.dominio.SnapshotSimulacion;

/**
 * Registro central de eventos de la corrida.
 *
 * <p>La escritura de movimientos nunca espera a MySQL en el hilo del motor:
 * primero se agrega el evento a la secuencia compartida en memoria y después
 * un escritor independiente persiste lotes. Los navegadores leen desde la
 * secuencia en memoria mientras la corrida está activa y usan MySQL como
 * respaldo para corridas anteriores o después de reiniciar el backend.</p>
 *
 * <p>Esta implementación presupone una única instancia activa de SIS-RAP,
 * que es el despliegue actual del servicio. El id global se inicializa desde
 * MAX(id_evento) y se asigna localmente para no hacer una ida a MySQL por lote.</p>
 */
@Repository
public class RegistroEventosSimulacion {

    private static final Logger LOG = LoggerFactory.getLogger(RegistroEventosSimulacion.class);

    private static final String INSERTAR_LOTE = """
            INSERT IGNORE INTO simulacion_evento
                (id_evento, id_simulacion, tipo_evento, reloj_simulado, contenido_json)
            VALUES (?, ?, ?, ?, ?)
            """;

    private static final int TAMANIO_LOTE_PERSISTENCIA = 250;
    /** Ventana de eventos en memoria; los anteriores se recuperan desde MySQL. */
    private static final int MAX_EVENTOS_MEMORIA_POR_SIMULACION = 10_000;
    private static final long INTERVALO_PERSISTENCIA_MS = 250L;

    private final JdbcTemplate jdbc;
    private final JsonMapper mapper;

    /** Secuencia global compatible con el id_evento autoincremental de MySQL. */
    private final AtomicLong secuenciaGlobal = new AtomicLong();
    private final AtomicLong ultimoIdPersistido = new AtomicLong();

    /** Log consultable por cada navegador, ordenado por id_evento. */
    private final Map<Long, ConcurrentSkipListMap<Long, EventoEnMemoria>> eventosPorSimulacion =
            new ConcurrentHashMap<>();

    /** Cola de persistencia: el motor solo hace offer(); el escritor hace JDBC. */
    private final ConcurrentLinkedDeque<EventoEnMemoria> pendientes = new ConcurrentLinkedDeque<>();
    private final AtomicLong cantidadPendiente = new AtomicLong();
    private final AtomicBoolean persistenciaEnCurso = new AtomicBoolean();
    private final AtomicLong ultimoAvisoPersistenciaNs = new AtomicLong();

    private final ScheduledExecutorService persistidor =
            Executors.newSingleThreadScheduledExecutor(r -> {
                Thread hilo = new Thread(r, "sisrap-persistencia-eventos");
                hilo.setDaemon(true);
                return hilo;
            });

    public RegistroEventosSimulacion(DataSource dataSource, JsonMapper mapper) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.mapper = mapper;
    }

    @PostConstruct
    void iniciarPersistidor() {
        Long ultimo = jdbc.queryForObject(
                "SELECT COALESCE(MAX(id_evento), 0) FROM simulacion_evento",
                Long.class);
        long ultimaSecuencia = ultimo == null ? 0L : ultimo;
        secuenciaGlobal.set(ultimaSecuencia);
        ultimoIdPersistido.set(ultimaSecuencia);
        persistidor.scheduleWithFixedDelay(
                this::persistirSeguro,
                INTERVALO_PERSISTENCIA_MS,
                INTERVALO_PERSISTENCIA_MS,
                TimeUnit.MILLISECONDS);
        LOG.info("Registro de eventos inicializado. Última secuencia persistida: {}", secuenciaGlobal.get());
    }

    public long registrarMovimientos(LoteMovimientosVehiculo lote, LocalDateTime reloj) {
        if (lote == null || lote.idSimulacion() == null || lote.movimientos().isEmpty()) {
            return 0L;
        }
        return agregar(lote.idSimulacion(), "MOVIMIENTOS", reloj, lote);
    }

    public long registrarEstado(SnapshotSimulacion snapshot) {
        if (snapshot == null || snapshot.idSimulacion() == null) return 0L;
        return agregar(snapshot.idSimulacion(), "ESTADO", snapshot.relojSimulado(), snapshot);
    }

    private synchronized long agregar(
            long idSimulacion,
            String tipo,
            LocalDateTime reloj,
            Object contenido) {
        long idEvento = secuenciaGlobal.incrementAndGet();
        LocalDateTime instante = reloj == null ? LocalDateTime.now() : reloj;
        EventoEnMemoria evento = new EventoEnMemoria(
                idEvento, idSimulacion, tipo, instante, contenido);

        eventosPorSimulacion
                .computeIfAbsent(idSimulacion, id -> new ConcurrentSkipListMap<>())
                .put(idEvento, evento);
        pendientes.offer(evento);
        long pendientesActuales = cantidadPendiente.incrementAndGet();

        // La alerta no hace I/O ni consulta el tamaño completo de la cola.
        if (pendientesActuales >= 10_000) {
            long ahora = System.nanoTime();
            long ultimoAviso = ultimoAvisoPersistenciaNs.get();
            if (ahora - ultimoAviso >= TimeUnit.SECONDS.toNanos(30)
                    && ultimoAvisoPersistenciaNs.compareAndSet(ultimoAviso, ahora)) {
                LOG.warn("Registro de eventos: {} filas esperan persistencia; la reproducción continúa desde memoria",
                        pendientesActuales);
            }
        }
        return idEvento;
    }

    /** Último evento visible; incluye inmediatamente los eventos aún no escritos en MySQL. */
    public long ultimoId(long idSimulacion) {
        ConcurrentSkipListMap<Long, EventoEnMemoria> memoria = eventosPorSimulacion.get(idSimulacion);
        if (memoria != null && !memoria.isEmpty()) return memoria.lastKey();

        Long ultimo = jdbc.queryForObject(
                "SELECT COALESCE(MAX(id_evento), 0) FROM simulacion_evento WHERE id_simulacion = ?",
                Long.class, idSimulacion);
        return ultimo == null ? 0L : ultimo;
    }

    public PaginaEventosSimulacion consultar(
            long idSimulacion,
            long desdeCursor,
            long hastaCursor,
            int limite) {
        if (idSimulacion <= 0 || desdeCursor < 0 || hastaCursor < 0) {
            throw new IllegalArgumentException("Identificador o cursor de eventos inválido");
        }
        int tamanio = Math.max(1, Math.min(1_000, limite));
        long hasta = Math.max(desdeCursor, hastaCursor);

        ConcurrentSkipListMap<Long, EventoEnMemoria> memoria = eventosPorSimulacion.get(idSimulacion);
        if (memoria != null && !memoria.isEmpty()) {
            long primerEventoEnMemoria = memoria.firstKey();
            if (desdeCursor < primerEventoEnMemoria - 1L) {
                // Un navegador muy atrasado lee primero el histórico persistido.
                // La poda solo elimina eventos cuyo lote ya confirmó MySQL.
                long hastaPersistido = Math.min(hasta, primerEventoEnMemoria - 1L);
                return consultarPersistidos(idSimulacion, desdeCursor, hastaPersistido, tamanio);
            }

            List<EventoSimulacion> encontrados = new ArrayList<>(tamanio + 1);
            for (EventoEnMemoria evento : memoria.tailMap(desdeCursor, false).values()) {
                if (evento.idEvento() > hasta) break;
                encontrados.add(evento.aEvento(mapper));
                if (encontrados.size() > tamanio) break;
            }

            boolean hayMas = encontrados.size() > tamanio;
            if (hayMas) encontrados = new ArrayList<>(encontrados.subList(0, tamanio));
            long siguiente = hayMas
                    ? encontrados.get(encontrados.size() - 1).idEvento()
                    : hasta;
            return new PaginaEventosSimulacion(encontrados, siguiente, hayMas);
        }

        // Respaldo para corridas antiguas o eventos ya podados de la ventana.
        return consultarPersistidos(idSimulacion, desdeCursor, hasta, tamanio);
    }

    private PaginaEventosSimulacion consultarPersistidos(
            long idSimulacion, long desdeCursor, long hastaCursor, int tamanio) {
        if (hastaCursor <= desdeCursor) {
            return new PaginaEventosSimulacion(List.of(), hastaCursor, false);
        }
        List<EventoSimulacion> encontrados = jdbc.query(
                """
                SELECT id_evento, tipo_evento, reloj_simulado, contenido_json
                FROM simulacion_evento
                WHERE id_simulacion = ? AND id_evento > ? AND id_evento <= ?
                ORDER BY id_evento
                LIMIT ?
                """,
                (rs, rowNum) -> mapearEvento(rs),
                idSimulacion, desdeCursor, hastaCursor, tamanio + 1);

        boolean hayMas = encontrados.size() > tamanio;
        if (hayMas) encontrados = new ArrayList<>(encontrados.subList(0, tamanio));
        long siguiente = hayMas
                ? encontrados.get(encontrados.size() - 1).idEvento()
                : hastaCursor;
        return new PaginaEventosSimulacion(encontrados, siguiente, hayMas);
    }

    private void recortarMemoriaPersistida() {
        long limitePersistido = ultimoIdPersistido.get();
        for (ConcurrentSkipListMap<Long, EventoEnMemoria> memoria : eventosPorSimulacion.values()) {
            while (memoria.size() > MAX_EVENTOS_MEMORIA_POR_SIMULACION) {
                Map.Entry<Long, EventoEnMemoria> primero = memoria.firstEntry();
                if (primero == null || primero.getKey() > limitePersistido) break;
                memoria.pollFirstEntry();
            }
        }
    }

    private void persistirSeguro() {
        if (!persistenciaEnCurso.compareAndSet(false, true)) return;
        try {
            persistirLote();
        } catch (RuntimeException e) {
            long ahora = System.nanoTime();
            long ultimoAviso = ultimoAvisoPersistenciaNs.get();
            if (ahora - ultimoAviso >= TimeUnit.SECONDS.toNanos(30)
                    && ultimoAvisoPersistenciaNs.compareAndSet(ultimoAviso, ahora)) {
                LOG.warn("No se pudo persistir el lote de eventos; queda en memoria para reintento. Pendientes={}",
                        cantidadPendiente.get(), e);
            }
        } finally {
            persistenciaEnCurso.set(false);
        }
    }

    private void persistirLote() {
        List<EventoEnMemoria> lote = new ArrayList<>(TAMANIO_LOTE_PERSISTENCIA);
        for (int i = 0; i < TAMANIO_LOTE_PERSISTENCIA; i++) {
            EventoEnMemoria evento = pendientes.pollFirst();
            if (evento == null) break;
            lote.add(evento);
        }
        if (lote.isEmpty()) return;

        try {
            jdbc.batchUpdate(INSERTAR_LOTE, lote, lote.size(), (PreparedStatement ps, EventoEnMemoria evento) -> {
                ps.setLong(1, evento.idEvento());
                ps.setLong(2, evento.idSimulacion());
                ps.setString(3, evento.tipo());
                ps.setTimestamp(4, Timestamp.valueOf(evento.relojSimulado()));
                try {
                    String json = evento.contenidoJsonTexto();
                    if (json == null) {
                        json = mapper.writeValueAsString(evento.contenido());
                        evento.contenidoJson(json, null);
                    }
                    ps.setString(5, json);
                } catch (JacksonException e) {
                    throw new SQLException("No se pudo serializar el evento " + evento.idEvento(), e);
                }
            });
            long ultimoLote = lote.get(lote.size() - 1).idEvento();
            ultimoIdPersistido.accumulateAndGet(ultimoLote, Math::max);
            cantidadPendiente.addAndGet(-lote.size());
            recortarMemoriaPersistida();
        } catch (RuntimeException e) {
            // Reinsertar al frente conserva el orden global. INSERT IGNORE hace
            // idempotente el reintento si MySQL confirmó parcialmente el lote.
            for (int i = lote.size() - 1; i >= 0; i--) pendientes.offerFirst(lote.get(i));
            throw e;
        }
    }

    private EventoSimulacion mapearEvento(ResultSet rs) throws SQLException {
        try {
            JsonNode contenido = mapper.readTree(rs.getString("contenido_json"));
            Timestamp reloj = rs.getTimestamp("reloj_simulado");
            return new EventoSimulacion(
                    rs.getLong("id_evento"),
                    rs.getString("tipo_evento"),
                    reloj == null ? null : reloj.toLocalDateTime(),
                    contenido);
        } catch (JacksonException e) {
            throw new SQLException("El contenido de un evento de simulación no es JSON válido", e);
        }
    }

    @PreDestroy
    void cerrarPersistidor() {
        persistidor.shutdown();
        try {
            if (!persistidor.awaitTermination(3, TimeUnit.SECONDS)) {
                persistidor.shutdownNow();
                if (!persistidor.awaitTermination(2, TimeUnit.SECONDS)) {
                    LOG.error("El escritor de eventos no terminó; quedan {} eventos en memoria",
                            cantidadPendiente.get());
                    return;
                }
            }
        } catch (InterruptedException e) {
            persistidor.shutdownNow();
            Thread.currentThread().interrupt();
            return;
        }
        // El cierre puede esperar por los últimos lotes, pero nunca durante
        // una iteración normal del motor de simulación.
        for (int i = 0; i < 100 && !pendientes.isEmpty(); i++) {
            try {
                persistirLote();
            } catch (RuntimeException e) {
                LOG.error("Quedaron {} eventos sin persistir al cerrar el backend", cantidadPendiente.get(), e);
                break;
            }
        }
    }

    private static final class EventoEnMemoria {
        private final long idEvento;
        private final long idSimulacion;
        private final String tipo;
        private final LocalDateTime relojSimulado;
        private volatile Object contenido;
        private volatile String contenidoJsonTexto;
        private volatile JsonNode contenidoJsonNodo;

        private EventoEnMemoria(long idEvento, long idSimulacion, String tipo,
                                LocalDateTime relojSimulado, Object contenido) {
            this.idEvento = idEvento;
            this.idSimulacion = idSimulacion;
            this.tipo = tipo;
            this.relojSimulado = relojSimulado;
            this.contenido = contenido;
        }

        long idEvento() { return idEvento; }
        long idSimulacion() { return idSimulacion; }
        String tipo() { return tipo; }
        LocalDateTime relojSimulado() { return relojSimulado; }
        Object contenido() { return contenido; }
        String contenidoJsonTexto() { return contenidoJsonTexto; }

        void contenidoJson(String texto, JsonNode nodo) {
            this.contenidoJsonTexto = texto;
            this.contenidoJsonNodo = nodo;
            this.contenido = null;
        }

        EventoSimulacion aEvento(JsonMapper mapper) {
            JsonNode json = contenidoJsonNodo;
            if (json == null) {
                try {
                    String texto = contenidoJsonTexto;
                    if (texto == null) {
                        texto = mapper.writeValueAsString(contenido);
                        contenidoJsonTexto = texto;
                    }
                    json = mapper.readTree(texto);
                    contenidoJsonNodo = json;
                } catch (JacksonException e) {
                    throw new IllegalStateException("No se pudo serializar el evento " + idEvento, e);
                }
            }
            return new EventoSimulacion(idEvento, tipo, relojSimulado, json);
        }
    }
}
