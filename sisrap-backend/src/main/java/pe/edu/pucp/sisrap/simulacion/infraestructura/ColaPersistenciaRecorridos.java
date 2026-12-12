package pe.edu.pucp.sisrap.simulacion.infraestructura;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import pe.edu.pucp.sisrap.simulacion.dominio.RecorridoVehiculo;
import pe.edu.pucp.sisrap.simulacion.dominio.RepositorioSimulacion;

/**
 * Persistencia asíncrona del historial detallado de posiciones.
 *
 * <p>El motor entrega lotes inmutables sin esperar a MySQL. Un único escritor
 * conserva el orden por corrida y agrupa varios lotes en una transacción. Si
 * falla la base de datos, los lotes regresan al frente de la cola y se reintentan
 * sin descartar puntos.</p>
 */
@Component
public class ColaPersistenciaRecorridos {

    private static final Logger LOG = LoggerFactory.getLogger(ColaPersistenciaRecorridos.class);
    private static final int MAX_REGISTROS_POR_TRANSACCION = 2_000;
    private static final long UMBRAL_ADVERTENCIA_REGISTROS = 20_000L;
    private static final long INTERVALO_ADVERTENCIA_NS = TimeUnit.SECONDS.toNanos(30);

    private final RepositorioSimulacion repositorio;
    private final ConcurrentLinkedDeque<Lote> pendientes = new ConcurrentLinkedDeque<>();
    private final AtomicLong registrosPendientes = new AtomicLong();
    private final AtomicLong ultimoAvisoNs = new AtomicLong();
    private final AtomicBoolean trabajadorActivo = new AtomicBoolean();
    private final ExecutorService trabajador = Executors.newSingleThreadExecutor(r -> {
        Thread hilo = new Thread(r, "sisrap-persistencia-recorridos");
        hilo.setDaemon(true);
        return hilo;
    });

    private volatile boolean cerrando;

    public ColaPersistenciaRecorridos(RepositorioSimulacion repositorio) {
        this.repositorio = repositorio;
    }

    /** Operación en memoria; nunca abre una conexión ni ejecuta SQL. */
    public void encolar(long idSimulacion, List<RecorridoVehiculo.Registro> registros) {
        if (idSimulacion <= 0 || registros == null || registros.isEmpty()) return;
        if (cerrando) throw new IllegalStateException("La cola de recorridos se está cerrando");

        List<RecorridoVehiculo.Registro> copia = List.copyOf(registros);
        pendientes.offerLast(new Lote(idSimulacion, copia));
        long total = registrosPendientes.addAndGet(copia.size());
        if (total >= UMBRAL_ADVERTENCIA_REGISTROS) {
            long ahora = System.nanoTime();
            long ultimo = ultimoAvisoNs.get();
            if (ahora - ultimo >= INTERVALO_ADVERTENCIA_NS
                    && ultimoAvisoNs.compareAndSet(ultimo, ahora)) {
                LOG.warn("Historial de recorridos pendiente de persistencia: {} registros", total);
            }
        }
        programarTrabajador();
    }

    public long registrosPendientes() {
        return registrosPendientes.get();
    }

    /** Espera solo al finalizar la simulación; nunca se usa durante el avance normal. */
    public boolean esperarHastaVacio(long esperaMaximaMs) {
        long limite = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(Math.max(0L, esperaMaximaMs));
        while (registrosPendientes.get() > 0 && System.nanoTime() < limite) {
            try {
                Thread.sleep(20L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return registrosPendientes.get() == 0;
    }

    private void programarTrabajador() {
        if (cerrando || !trabajadorActivo.compareAndSet(false, true)) return;
        try {
            trabajador.execute(this::drenar);
        } catch (RejectedExecutionException e) {
            trabajadorActivo.set(false);
            if (!cerrando) throw e;
        }
    }

    private void drenar() {
        try {
            while (true) {
                LoteCompuesto lote = extraerLote();
                if (lote == null) return;
                try {
                    repositorio.guardarRecorridos(lote.idSimulacion(), lote.registros());
                    registrosPendientes.addAndGet(-lote.registros().size());
                } catch (RuntimeException e) {
                    reponerAlFrente(lote.lotesOriginales());
                    avisarError(e);
                    if (cerrando) return;
                    try {
                        Thread.sleep(750L);
                    } catch (InterruptedException interrupcion) {
                        Thread.currentThread().interrupt();
                        return;
                    }
                }
            }
        } finally {
            trabajadorActivo.set(false);
            if (!cerrando && !pendientes.isEmpty()) programarTrabajador();
        }
    }

    private LoteCompuesto extraerLote() {
        Lote primero = pendientes.pollFirst();
        if (primero == null) return null;

        List<Lote> originales = new ArrayList<>();
        List<RecorridoVehiculo.Registro> registros = new ArrayList<>(primero.registros());
        originales.add(primero);

        while (registros.size() < MAX_REGISTROS_POR_TRANSACCION) {
            Lote siguiente = pendientes.peekFirst();
            if (siguiente == null || siguiente.idSimulacion() != primero.idSimulacion()) break;
            siguiente = pendientes.pollFirst();
            if (siguiente == null) break;
            originales.add(siguiente);
            registros.addAll(siguiente.registros());
        }
        return new LoteCompuesto(primero.idSimulacion(), registros, originales);
    }

    private void reponerAlFrente(List<Lote> lotes) {
        for (int i = lotes.size() - 1; i >= 0; i--) pendientes.offerFirst(lotes.get(i));
    }

    private void avisarError(RuntimeException error) {
        long ahora = System.nanoTime();
        long ultimo = ultimoAvisoNs.get();
        if (ahora - ultimo >= INTERVALO_ADVERTENCIA_NS
                && ultimoAvisoNs.compareAndSet(ultimo, ahora)) {
            LOG.warn("No se pudo persistir el historial de recorridos; se conserva en cola. Pendientes={}",
                    registrosPendientes.get(), error);
        }
    }

    @PreDestroy
    void cerrar() {
        cerrando = true;
        trabajador.shutdown();
        try {
            if (!trabajador.awaitTermination(10, TimeUnit.SECONDS)) {
                trabajador.shutdownNow();
                trabajador.awaitTermination(2, TimeUnit.SECONDS);
            }
            if (registrosPendientes.get() > 0) {
                LOG.error("El servicio cerró con {} registros de recorrido todavía sin persistir",
                        registrosPendientes.get());
            }
        } catch (InterruptedException e) {
            trabajador.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private record Lote(long idSimulacion, List<RecorridoVehiculo.Registro> registros) { }

    private record LoteCompuesto(long idSimulacion,
                                 List<RecorridoVehiculo.Registro> registros,
                                 List<Lote> lotesOriginales) { }
}
