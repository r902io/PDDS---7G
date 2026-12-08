import type { IniciarSimulacionRequest, LoteMovimientosVehiculo, PaginaEnvios, ResultadoPersistido, SnapshotSimulacion, ResumenRecorridoVehiculo, DetalleRecorridoVehiculo, VentanaEnvios } from '../types/api';
import { apiFetch } from './apiClient';

/**
 * Operaciones de simulación que la interfaz puede usar.
 */
export const simulacionService = {
  resultado(idSimulacion: number, senal?: AbortSignal): Promise<ResultadoPersistido> {
    return apiFetch<ResultadoPersistido>(`/api/simulacion/${idSimulacion}/resultado`, { autenticar: false, senal });
  },

  recorridos(idSimulacion: number, senal?: AbortSignal): Promise<ResumenRecorridoVehiculo[]> {
    return apiFetch<ResumenRecorridoVehiculo[]>(`/api/simulacion/${idSimulacion}/recorridos`, { autenticar: false, senal });
  },

  recorridoVehiculo(idSimulacion: number, idVehiculo: string, senal?: AbortSignal): Promise<DetalleRecorridoVehiculo> {
    return apiFetch<DetalleRecorridoVehiculo>(
      `/api/simulacion/${idSimulacion}/recorridos/${encodeURIComponent(idVehiculo)}`,
      { autenticar: false, senal }
    );
  },

  envios(
    filtros: { ventana: VentanaEnvios; horas: number; buscar?: string; pagina: number; tamanio: number },
    senal?: AbortSignal
  ): Promise<PaginaEnvios> {
    const q = new URLSearchParams({
      ventana: filtros.ventana,
      horas: String(filtros.horas),
      pagina: String(filtros.pagina),
      tamanio: String(filtros.tamanio),
    });
    if (filtros.buscar) q.set('buscar', filtros.buscar);
    return apiFetch<PaginaEnvios>(`/api/simulacion/envios?${q.toString()}`, { autenticar: false, senal });
  },

  /** Un envío completo, con todas sus unidades, sin importar los filtros de la lista. */
  envio(idPedido: number, senal?: AbortSignal): Promise<PaginaEnvios> {
    return apiFetch<PaginaEnvios>(`/api/simulacion/envios?idPedido=${idPedido}`, { autenticar: false, senal });
  },

  estado(): Promise<SnapshotSimulacion> {
    return apiFetch<SnapshotSimulacion>('/api/simulacion/estado', { autenticar: false });
  },

  iniciar(solicitud: IniciarSimulacionRequest): Promise<SnapshotSimulacion> {
    return apiFetch<SnapshotSimulacion>('/api/simulacion/iniciar', {
      metodo: 'POST',
      cuerpo: solicitud,
    });
  },

  detener(): Promise<SnapshotSimulacion> {
    return apiFetch<SnapshotSimulacion>('/api/simulacion/detener', { metodo: 'POST' });
  },
};

export type EstadoConexion = 'CONECTANDO' | 'ABIERTA' | 'RECONECTANDO';

export interface ManejadoresEventos {
  alRecibir: (snapshot: SnapshotSimulacion) => void;
  alRecibirMovimientos: (lote: LoteMovimientosVehiculo) => void;
  alResincronizar: (snapshot: SnapshotSimulacion) => void;
  alCambiarConexion: (estado: EstadoConexion) => void;
  /** Hay una corrida activa: el backend publica un snapshot cada ~0,5 s. */
  esperaActividad: () => boolean;
}

const ESPERA_MIN_MS = 1_000;
const ESPERA_MAX_MS = 15_000;
/**
 * Vigilante de silencio. Un intermediario (nginx, proxy) puede dejar la
 * conexión abierta pero muerta, sin disparar `error`. Con una corrida
 * activa el backend emite varias veces por segundo; sin corrida no emite
 * nada, así que la conexión se renueva periódicamente para recibir el
 * snapshot vigente (el backend lo envía al conectar) y detectar una
 * corrida iniciada desde otro dispositivo.
 */
const SILENCIO_ACTIVO_MS = 6_000;
const SILENCIO_INACTIVO_MS = 20_000;

/**
 * Suscripción a GET /api/simulacion/eventos (SSE, evento "snapshot").
 *
 * El backend envía el snapshot vigente apenas se conecta un cliente, así
 * que un dispositivo que entra a mitad de corrida ve el estado actual de
 * inmediato. Si la conexión se cae, EventSource reintenta por su cuenta;
 * si el navegador la da por cerrada (p. ej. el backend respondió con
 * error), se vuelve a abrir con espera exponencial.
 *
 * Devuelve la función para cerrar la suscripción.
 */
export function suscribirEventos(manejadores: ManejadoresEventos): () => void {
  let fuente: EventSource | null = null;
  let temporizador: ReturnType<typeof setTimeout> | null = null;
  let espera = ESPERA_MIN_MS;
  let cerrado = false;
  let ultimoEvento = Date.now();

  const abrir = () => {
    if (cerrado) return;
    // Al renovar una conexión sana no se anuncia corte: si de verdad cae,
    // `onerror` o el vigilante de silencio lo informan.
    if (!fuente) manejadores.alCambiarConexion('CONECTANDO');
    fuente?.close();
    ultimoEvento = Date.now();
    fuente = new EventSource('/api/simulacion/eventos');

    fuente.onopen = () => {
      espera = ESPERA_MIN_MS;
      manejadores.alCambiarConexion('ABIERTA');
    };

    fuente.addEventListener('snapshot', (ev) => {
      ultimoEvento = Date.now();
      try {
        manejadores.alRecibir(JSON.parse((ev as MessageEvent<string>).data) as SnapshotSimulacion);
      } catch {
        // Un mensaje ilegible no reemplaza el último estado válido.
      }
    });

    fuente.addEventListener('movimientos', (ev) => {
      ultimoEvento = Date.now();
      try {
        manejadores.alRecibirMovimientos(
          JSON.parse((ev as MessageEvent<string>).data) as LoteMovimientosVehiculo
        );
      } catch {
        // Un lote ilegible se descarta; el siguiente snapshot permite resincronizar.
      }
    });

    fuente.addEventListener('resync', (ev) => {
      ultimoEvento = Date.now();
      try {
        manejadores.alResincronizar(
          JSON.parse((ev as MessageEvent<string>).data) as SnapshotSimulacion
        );
      } catch {
        // Se conserva el último estado correcto y el vigilante reintentará.
      }
    });

    fuente.onerror = () => {
      if (cerrado || !fuente) return;
      manejadores.alCambiarConexion('RECONECTANDO');
      if (fuente.readyState === EventSource.CLOSED) {
        fuente.close();
        temporizador = setTimeout(() => {
          temporizador = null;
          abrir();
        }, espera);
        espera = Math.min(espera * 2, ESPERA_MAX_MS);
      }
    };
  };

  abrir();

  const vigilante = setInterval(() => {
    if (cerrado || temporizador != null) return;
    const limite = manejadores.esperaActividad() ? SILENCIO_ACTIVO_MS : SILENCIO_INACTIVO_MS;
    if (Date.now() - ultimoEvento > limite) abrir();
  }, 2_000);

  return () => {
    cerrado = true;
    clearInterval(vigilante);
    if (temporizador) clearTimeout(temporizador);
    fuente?.close();
  };
}
