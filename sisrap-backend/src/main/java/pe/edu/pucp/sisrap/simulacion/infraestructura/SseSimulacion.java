package pe.edu.pucp.sisrap.simulacion.infraestructura;

import java.io.IOException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import jakarta.annotation.PreDestroy;
import org.springframework.http.server.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

import pe.edu.pucp.sisrap.simulacion.dominio.LoteMovimientosVehiculo;
import pe.edu.pucp.sisrap.simulacion.dominio.LoteRutasProgramadas;
import pe.edu.pucp.sisrap.simulacion.dominio.LoteRutasProgramadas.RutaProgramada;
import pe.edu.pucp.sisrap.simulacion.dominio.SnapshotSimulacion;

/**
 * Canal SSE para snapshots operativos y órdenes de movimiento.
 * Las órdenes de movimiento se coalescen por vehículo y revisión: una conexión
 * lenta recibe la revisión más reciente de cada vehículo, nunca una cola de
 * instrucciones obsoletas.
 */
@Component
public final class SseSimulacion {
    private final Set<Cliente> clientes = ConcurrentHashMap.newKeySet();
    private final RegistroEventosSimulacion registro;
    private volatile SnapshotSimulacion ultimo;

    /** Última ruta conocida por vehículo, para inicializar también clientes nuevos. */
    private final Map<String, RutaProgramada> rutasVigentes = new LinkedHashMap<>();
    private Long idSimulacionRutas;
    private LocalDateTime relojSimuladoRutas;
    private long instanteServidorRutasEpochMs;
    private double factorTemporalRutas = 1.0;
    private long ultimoInstanteServidorSnapshotEpochMs;

    private final ThreadPoolExecutor envios = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(64), r -> {
                Thread hilo = new Thread(r, "sisrap-eventos");
                hilo.setDaemon(true);
                return hilo;
            });

    public SseSimulacion(RegistroEventosSimulacion registro) {
        this.registro = registro;
    }

    public synchronized SseEmitter conectar(SnapshotSimulacion snapshotActual) {
        SseEmitter emitter = new SseEmitter(0L) {
            @Override
            protected void extendResponse(ServerHttpResponse respuesta) {
                super.extendResponse(respuesta);
                respuesta.getHeaders().set("Cache-Control", "no-cache, no-transform");
                respuesta.getHeaders().set("X-Accel-Buffering", "no");
            }
        };
        Cliente cliente = new Cliente(emitter);
        clientes.add(cliente);
        emitter.onCompletion(cliente::retirar);
        emitter.onTimeout(cliente::cerrar);
        emitter.onError(error -> cliente.retirar());

        SnapshotSimulacion vigente = ultimo;
        if (vigente != null && snapshotActual != null
                && java.util.Objects.equals(vigente.idSimulacion(), snapshotActual.idSimulacion())
                && vigente.relojSimulado() != null && snapshotActual.relojSimulado() != null
                && vigente.relojSimulado().isAfter(snapshotActual.relojSimulado())) {
            snapshotActual = vigente;
        } else if (vigente != null && snapshotActual == null) {
            snapshotActual = vigente;
        }

        long instanteSnapshot = ultimoInstanteServidorSnapshotEpochMs > 0
                ? ultimoInstanteServidorSnapshotEpochMs : Instant.now().toEpochMilli();
        cliente.ofrecer(new Notificacion(
                snapshotActual,
                snapshotActual == null || snapshotActual.idSimulacion() == null
                        ? 0L : registro.ultimoId(snapshotActual.idSimulacion()),
                instanteSnapshot), false);
        if (snapshotActual != null && snapshotActual.idSimulacion() != null
                && java.util.Objects.equals(idSimulacionRutas, snapshotActual.idSimulacion())
                && !rutasVigentes.isEmpty() && relojSimuladoRutas != null
                && instanteServidorRutasEpochMs > 0) {
            cliente.ofrecerRutas(new LoteRutasProgramadas(
                    snapshotActual.idSimulacion(),
                    relojSimuladoRutas,
                    instanteServidorRutasEpochMs,
                    factorTemporalRutas,
                    List.copyOf(rutasVigentes.values())));
        }
        return emitter;
    }

    public synchronized void publicar(SnapshotSimulacion snapshot) {
        publicar(snapshot, null, true);
    }

    /** Compatibilidad con el registro histórico de tramos ya ejecutados. */
    public synchronized void publicar(SnapshotSimulacion snapshot,
                                      LoteMovimientosVehiculo movimientos) {
        publicar(snapshot, movimientos, false);
    }

    /**
     * Registra el historial de movimientos y el cambio operativo, cuando aplica.
     * La animación en vivo no espera este historial: utiliza rutas programadas
     * enviadas directamente por publicarRutasProgramadas().
     */
    public synchronized void publicar(SnapshotSimulacion snapshot,
                                      LoteMovimientosVehiculo movimientos,
                                      boolean registrarEstado) {
        if (snapshot != null) {
            Long nuevoId = snapshot.idSimulacion();
            if (!java.util.Objects.equals(idSimulacionRutas, nuevoId)) {
                rutasVigentes.clear();
                idSimulacionRutas = nuevoId;
                relojSimuladoRutas = null;
                instanteServidorRutasEpochMs = 0L;
                factorTemporalRutas = 1.0;
            }
        }
        ultimo = snapshot;
        if (snapshot != null && snapshot.idSimulacion() != null) {
            ultimoInstanteServidorSnapshotEpochMs = Instant.now().toEpochMilli();
            if (movimientos != null && !movimientos.movimientos().isEmpty()) {
                registro.registrarMovimientos(movimientos, snapshot.relojSimulado());
            }
            if (registrarEstado) registro.registrarEstado(snapshot);
        }

        Notificacion notificacion = notificacion(snapshot);
        for (Cliente cliente : clientes) {
            cliente.ofrecer(notificacion, registrarEstado);
        }
    }

    /**
     * Publica una nueva instrucción de movimiento o una cancelación por vehículo.
     * El mensaje no se persiste: describe el plan visual vigente, no un hecho
     * histórico. El registro de recorridos ejecutados continúa en su canal aparte.
     */
    public synchronized void publicarRutasProgramadas(LoteRutasProgramadas lote) {
        if (lote == null || lote.idSimulacion() == null || lote.rutas().isEmpty()) return;
        if (!java.util.Objects.equals(idSimulacionRutas, lote.idSimulacion())) {
            rutasVigentes.clear();
            idSimulacionRutas = lote.idSimulacion();
        }
        factorTemporalRutas = lote.factorTemporal();
        relojSimuladoRutas = lote.relojSimulado();
        instanteServidorRutasEpochMs = lote.instanteServidorEpochMs();
        for (RutaProgramada ruta : lote.rutas()) {
            RutaProgramada anterior = rutasVigentes.get(ruta.idVehiculo());
            if (anterior == null || ruta.revisionRuta() > anterior.revisionRuta()) {
                rutasVigentes.put(ruta.idVehiculo(), ruta);
            }
        }
        for (Cliente cliente : clientes) cliente.ofrecerRutas(lote);
    }

    private Notificacion notificacion(SnapshotSimulacion snapshot) {
        long cursor = snapshot == null || snapshot.idSimulacion() == null
                ? 0L : registro.ultimoId(snapshot.idSimulacion());
        return new Notificacion(snapshot, cursor, Instant.now().toEpochMilli());
    }

    @PreDestroy
    void cerrar() {
        for (Cliente cliente : clientes) cliente.cerrar();
        envios.shutdownNow();
    }

    public record Notificacion(
            SnapshotSimulacion snapshot,
            long ultimoIdEvento,
            long instanteServidorEpochMs
    ) { }

    private record RutasPendientes(Long idSimulacion, LocalDateTime relojSimulado,
            long instanteServidorEpochMs, double factorTemporal,
            Map<String, RutaProgramada> rutas) {
        static RutasPendientes vacio() {
            return new RutasPendientes(null, null, 0L, 1.0, Map.of());
        }
    }

    private final class Cliente {
        private final SseEmitter emitter;
        // Las notificaciones normales se pueden coalescer: el cursor permite
        // que el cliente lea todos los eventos históricos intermedios.
        private final AtomicReference<Notificacion> actualizacionPendiente = new AtomicReference<>();
        private final AtomicReference<Notificacion> operativoPendiente = new AtomicReference<>();
        // Coalescencia por vehículo, no por lote: cambios de distintos vehículos
        // nunca se pierden cuando el navegador o el hilo SSE están ocupados.
        private final AtomicReference<RutasPendientes> rutasPendientes =
                new AtomicReference<>(RutasPendientes.vacio());
        private final AtomicBoolean enviando = new AtomicBoolean();
        private final AtomicBoolean cerrado = new AtomicBoolean();

        Cliente(SseEmitter emitter) { this.emitter = emitter; }

        void ofrecer(Notificacion notificacion, boolean prioritario) {
            if (cerrado.get() || notificacion == null) return;
            actualizacionPendiente.set(notificacion);
            if (prioritario) operativoPendiente.set(notificacion);
            programar();
        }

        void ofrecerRutas(LoteRutasProgramadas lote) {
            if (cerrado.get() || lote == null || lote.rutas().isEmpty()) return;
            rutasPendientes.updateAndGet(anterior -> {
                Map<String, RutaProgramada> combinadas =
                        java.util.Objects.equals(anterior.idSimulacion(), lote.idSimulacion())
                                ? new LinkedHashMap<>(anterior.rutas()) : new LinkedHashMap<>();
                for (RutaProgramada ruta : lote.rutas()) {
                    RutaProgramada vigente = combinadas.get(ruta.idVehiculo());
                    if (vigente == null || ruta.revisionRuta() > vigente.revisionRuta()) {
                        combinadas.put(ruta.idVehiculo(), ruta);
                    }
                }
                return new RutasPendientes(lote.idSimulacion(), lote.relojSimulado(),
                        lote.instanteServidorEpochMs(), lote.factorTemporal(), Map.copyOf(combinadas));
            });
            programar();
        }

        void programar() {
            if (cerrado.get() || !enviando.compareAndSet(false, true)) return;
            try {
                envios.execute(this::enviar);
            } catch (RejectedExecutionException e) {
                enviando.set(false);
                cerrar();
            }
        }

        void enviar() {
            try {
                if (cerrado.get()) return;
                Notificacion operativa = operativoPendiente.getAndSet(null);
                if (operativa != null) {
                    emitter.send(SseEmitter.event().name("operativo").data(operativa));
                } else {
                    RutasPendientes rutas = rutasPendientes.getAndSet(RutasPendientes.vacio());
                    if (!rutas.rutas().isEmpty()) {
                        emitter.send(SseEmitter.event().name("rutas-programadas")
                                .data(new LoteRutasProgramadas(
                                        rutas.idSimulacion(), rutas.relojSimulado(),
                                        rutas.instanteServidorEpochMs(), rutas.factorTemporal(),
                                        List.copyOf(rutas.rutas().values()))));
                    } else {
                        Notificacion actualizacion = actualizacionPendiente.getAndSet(null);
                        if (actualizacion != null) {
                            emitter.send(SseEmitter.event().name("actualizacion").data(actualizacion));
                        }
                    }
                }
            } catch (IOException | RuntimeException e) {
                cerrar();
            } finally {
                enviando.set(false);
                RutasPendientes pendientes = rutasPendientes.get();
                if (!cerrado.get() && (operativoPendiente.get() != null
                        || !pendientes.rutas().isEmpty()
                        || actualizacionPendiente.get() != null)) {
                    programar();
                }
            }
        }

        void retirar() {
            cerrado.set(true);
            actualizacionPendiente.set(null);
            operativoPendiente.set(null);
            rutasPendientes.set(RutasPendientes.vacio());
            clientes.remove(this);
        }

        void cerrar() {
            if (cerrado.getAndSet(true)) return;
            actualizacionPendiente.set(null);
            operativoPendiente.set(null);
            rutasPendientes.set(RutasPendientes.vacio());
            clientes.remove(this);
            try { emitter.complete(); } catch (RuntimeException ignored) { }
        }
    }
}
