package pe.edu.pucp.sisrap.simulacion.infraestructura;

import java.io.IOException;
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
import pe.edu.pucp.sisrap.simulacion.dominio.SnapshotSimulacion;

/**
 * Publica snapshots reemplazables y lotes de movimientos ordenados.
 * El motor nunca espera por la red y cada cliente tiene una cola acotada.
 */
@Component
public final class SseSimulacion {
    private static final int MAX_LOTES_MOVIMIENTO_POR_CLIENTE = 128;

    private final Set<Cliente> clientes = ConcurrentHashMap.newKeySet();
    private volatile SnapshotSimulacion ultimo;
    private final ThreadPoolExecutor envios = new ThreadPoolExecutor(
            2, 2, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(64), r -> {
                Thread hilo = new Thread(r, "sisrap-eventos");
                hilo.setDaemon(true);
                return hilo;
            });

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
        }
        if (snapshotActual != null) cliente.ofrecer(snapshotActual);
        return emitter;
    }

    /** Compatibilidad para publicaciones que no contienen nuevos movimientos. */
    public synchronized void publicar(SnapshotSimulacion snapshot) {
        publicar(snapshot, null);
    }

    /**
     * Publica el lote antes del snapshot del mismo ciclo. El orden permite
     * que el navegador programe los tramos y luego sincronice su reloj/estado.
     */
    public synchronized void publicar(SnapshotSimulacion snapshot,
                                      LoteMovimientosVehiculo movimientos) {
        ultimo = snapshot;
        for (Cliente cliente : clientes) {
            if (movimientos != null && !movimientos.movimientos().isEmpty()) {
                cliente.ofrecer(movimientos);
            }
            cliente.ofrecer(snapshot);
        }
    }

    @PreDestroy
    void cerrar() {
        for (Cliente cliente : clientes) cliente.cerrar();
        envios.shutdownNow();
    }

    private final class Cliente {
        private final SseEmitter emitter;
        private final AtomicReference<SnapshotSimulacion> snapshotPendiente = new AtomicReference<>();
        private final ArrayBlockingQueue<LoteMovimientosVehiculo> movimientos =
                new ArrayBlockingQueue<>(MAX_LOTES_MOVIMIENTO_POR_CLIENTE);
        private final AtomicBoolean resincronizar = new AtomicBoolean();
        private final AtomicBoolean enviando = new AtomicBoolean();
        private final AtomicBoolean cerrado = new AtomicBoolean();

        Cliente(SseEmitter emitter) { this.emitter = emitter; }

        void ofrecer(SnapshotSimulacion snapshot) {
            if (cerrado.get() || snapshot == null) return;
            snapshotPendiente.set(snapshot);
            programar();
        }

        void ofrecer(LoteMovimientosVehiculo lote) {
            if (cerrado.get() || lote == null || lote.movimientos().isEmpty()) return;
            if (!movimientos.offer(lote)) {
                // No se conserva una cola ilimitada ni se pierde silenciosamente
                // la continuidad: se resincroniza con el snapshot más reciente.
                movimientos.clear();
                resincronizar.set(true);
            }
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

                if (resincronizar.getAndSet(false)) {
                    SnapshotSimulacion vigente = ultimo;
                    if (vigente != null && !cerrado.get()) {
                        snapshotPendiente.set(null);
                        emitter.send(SseEmitter.event().name("resync").data(vigente));
                    }
                } else {
                    LoteMovimientosVehiculo lote = movimientos.poll();
                    if (lote != null) {
                        emitter.send(SseEmitter.event().name("movimientos").data(lote));
                    } else {
                        SnapshotSimulacion snapshot = snapshotPendiente.getAndSet(null);
                        if (snapshot != null) {
                            emitter.send(SseEmitter.event().name("snapshot").data(snapshot));
                        }
                    }
                }
            } catch (IOException | RuntimeException e) {
                cerrar();
            } finally {
                enviando.set(false);
                if (!cerrado.get() && (resincronizar.get() || !movimientos.isEmpty()
                        || snapshotPendiente.get() != null)) {
                    programar();
                }
            }
        }

        void retirar() {
            cerrado.set(true);
            snapshotPendiente.set(null);
            movimientos.clear();
            clientes.remove(this);
        }

        void cerrar() {
            if (cerrado.getAndSet(true)) return;
            snapshotPendiente.set(null);
            movimientos.clear();
            clientes.remove(this);
            try { emitter.complete(); } catch (RuntimeException ignored) { }
        }
    }
}
