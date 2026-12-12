package pe.edu.pucp.sisrap.simulacion.infraestructura;

import java.io.IOException;
import java.time.Instant;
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
 * SSE funciona únicamente como canal de aviso. Los movimientos y estados
 * importantes quedan primero en RegistroEventosSimulacion; cada navegador
 * recupera lo pendiente mediante su propio cursor HTTP.
 */
@Component
public final class SseSimulacion {
    private final Set<Cliente> clientes = ConcurrentHashMap.newKeySet();
    private final RegistroEventosSimulacion registro;
    private volatile SnapshotSimulacion ultimo;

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

        cliente.ofrecer(notificacion(snapshotActual), false);
        return emitter;
    }

    public synchronized void publicar(SnapshotSimulacion snapshot) {
        publicar(snapshot, null, true);
    }

    /** Compatibilidad con publicaciones que registran movimientos. */
    public synchronized void publicar(SnapshotSimulacion snapshot,
                                      LoteMovimientosVehiculo movimientos) {
        publicar(snapshot, movimientos, false);
    }

    /**
     * Registra primero los tramos y, si corresponde, el cambio operativo en
     * la secuencia central en memoria. La escritura en MySQL la realiza un
     * hilo de persistencia independiente. Después avisa a los navegadores.
     * registrarEstado=true se utiliza para inicio, pausa, avería, bloqueo,
     * cambios manuales y cierre; no para snapshots periódicos.
     */
    public synchronized void publicar(SnapshotSimulacion snapshot,
                                      LoteMovimientosVehiculo movimientos,
                                      boolean registrarEstado) {
        ultimo = snapshot;
        if (snapshot != null && snapshot.idSimulacion() != null) {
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

    private Notificacion notificacion(SnapshotSimulacion snapshot) {
        long cursor = snapshot == null || snapshot.idSimulacion() == null
                ? 0L : registro.ultimoId(snapshot.idSimulacion());
        return new Notificacion(snapshot, cursor, Instant.now().toEpochMilli());
    }

    private Notificacion conHoraServidor(Notificacion notificacion) {
        // La marca temporal se crea una sola vez por publicación y se comparte
        // con todos los navegadores para conservar un reloj de reproducción común.
        return notificacion;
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

    private final class Cliente {
        private final SseEmitter emitter;
        // Las notificaciones normales se pueden coalescer: el cursor permite
        // que el cliente lea todos los eventos intermedios desde MySQL.
        private final AtomicReference<Notificacion> actualizacionPendiente = new AtomicReference<>();
        // Los incidentes se notifican por una vía prioritaria y no esperan a
        // que el navegador consuma el backlog de movimientos.
        private final AtomicReference<Notificacion> operativoPendiente = new AtomicReference<>();
        private final AtomicBoolean enviando = new AtomicBoolean();
        private final AtomicBoolean cerrado = new AtomicBoolean();

        Cliente(SseEmitter emitter) { this.emitter = emitter; }

        void ofrecer(Notificacion notificacion, boolean prioritario) {
            if (cerrado.get() || notificacion == null) return;
            actualizacionPendiente.set(notificacion);
            if (prioritario) operativoPendiente.set(notificacion);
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
                    emitter.send(SseEmitter.event().name("operativo").data(conHoraServidor(operativa)));
                } else {
                    Notificacion actualizacion = actualizacionPendiente.getAndSet(null);
                    if (actualizacion != null) {
                        emitter.send(SseEmitter.event().name("actualizacion").data(conHoraServidor(actualizacion)));
                    }
                }
            } catch (IOException | RuntimeException e) {
                cerrar();
            } finally {
                enviando.set(false);
                if (!cerrado.get() && (operativoPendiente.get() != null
                        || actualizacionPendiente.get() != null)) {
                    programar();
                }
            }
        }

        void retirar() {
            cerrado.set(true);
            actualizacionPendiente.set(null);
            operativoPendiente.set(null);
            clientes.remove(this);
        }

        void cerrar() {
            if (cerrado.getAndSet(true)) return;
            actualizacionPendiente.set(null);
            operativoPendiente.set(null);
            clientes.remove(this);
            try { emitter.complete(); } catch (RuntimeException ignored) { }
        }
    }
}
