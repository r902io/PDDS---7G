import type {
  IniciarSimulacionRequest,
  LoteRutasProgramadas,
  NotificacionSimulacion,
  PaginaEventosSimulacion,
  PaginaEnvios,
  ResultadoPersistido,
  SnapshotSimulacion,
  ResumenRecorridoVehiculo,
  DetalleRecorridoVehiculo,
  VentanaEnvios,
  VistaListado,
} from '../types/api';
import { apiFetch } from './apiClient';

/** Operaciones HTTP y suscripción al registro central de eventos. */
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
    filtros: { vista?: VistaListado; ventana: VentanaEnvios; horas: number; buscar?: string; pagina: number; tamanio: number },
    senal?: AbortSignal
  ): Promise<PaginaEnvios> {
    const q = new URLSearchParams({
      vista: filtros.vista ?? 'PEDIDOS',
      ventana: filtros.ventana,
      horas: String(filtros.horas),
      pagina: String(filtros.pagina),
      tamanio: String(filtros.tamanio),
    });
    if (filtros.buscar) q.set('buscar', filtros.buscar);
    return apiFetch<PaginaEnvios>(`/api/simulacion/envios?${q.toString()}`, { autenticar: false, senal });
  },

  envio(idPedido: number, senal?: AbortSignal): Promise<PaginaEnvios> {
    return apiFetch<PaginaEnvios>(`/api/simulacion/envios?idPedido=${idPedido}`, { autenticar: false, senal });
  },

  estado(): Promise<SnapshotSimulacion> {
    return apiFetch<SnapshotSimulacion>('/api/simulacion/estado', { autenticar: false });
  },

  eventosDesde(
    idSimulacion: number,
    desde: number,
    hasta: number,
    limite = 500,
    senal?: AbortSignal,
  ): Promise<PaginaEventosSimulacion> {
    const q = new URLSearchParams({
      desde: String(desde),
      hasta: String(hasta),
      limite: String(limite),
    });
    return apiFetch<PaginaEventosSimulacion>(
      `/api/simulacion/${idSimulacion}/eventos?${q.toString()}`,
      { autenticar: false, senal }
    );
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
  alRecibir: (
    snapshot: SnapshotSimulacion,
    instanteServidorEpochMs?: number,
    instanteClienteRecepcionMs?: number,
  ) => void;
  /** Cambios operativos se reflejan inmediatamente, sin recuperar eventos históricos. */
  alRecibirOperativo: (
    snapshot: SnapshotSimulacion,
    instanteServidorEpochMs?: number,
    instanteClienteRecepcionMs?: number,
  ) => void;
  /** Ruta completa con sus tramos y tiempos, enviada al crear o replanificar. */
  alRecibirRutasProgramadas: (lote: LoteRutasProgramadas, instanteClienteRecepcionMs: number) => void;
  alCambiarConexion: (estado: EstadoConexion) => void;
  esperaActividad: () => boolean;
}

const ESPERA_MIN_MS = 1_000;
const ESPERA_MAX_MS = 15_000;
const SILENCIO_ACTIVO_MS = 6_000;
const SILENCIO_INACTIVO_MS = 20_000;

/**
 * El canal en vivo transmite snapshots ligeros y órdenes de ruta completas.
 * No se consulta el historial de movimientos para animar: ese historial se
 * conserva en backend para auditoría, mientras que la posición se calcula
 * localmente a partir de los tramos programados.
 */
export function suscribirEventos(manejadores: ManejadoresEventos): () => void {
  let fuente: EventSource | null = null;
  let temporizador: ReturnType<typeof setTimeout> | null = null;
  let espera = ESPERA_MIN_MS;
  let cerrado = false;
  let ultimoEvento = Date.now();

  const abrir = () => {
    if (cerrado) return;
    if (!fuente) manejadores.alCambiarConexion('CONECTANDO');
    fuente?.close();
    ultimoEvento = Date.now();
    fuente = new EventSource('/api/simulacion/eventos');

    fuente.onopen = () => {
      espera = ESPERA_MIN_MS;
      manejadores.alCambiarConexion('ABIERTA');
    };

    fuente.addEventListener('actualizacion', (ev) => {
      ultimoEvento = Date.now();
      try {
        const notificacion = JSON.parse((ev as MessageEvent<string>).data) as NotificacionSimulacion;
        if (notificacion.snapshot) {
          manejadores.alRecibir(
            notificacion.snapshot,
            notificacion.instanteServidorEpochMs,
            performance.now(),
          );
        }
      } catch {
        // Una notificación inválida no altera la última muestra válida.
      }
    });

    fuente.addEventListener('operativo', (ev) => {
      ultimoEvento = Date.now();
      try {
        const notificacion = JSON.parse((ev as MessageEvent<string>).data) as NotificacionSimulacion;
        if (notificacion.snapshot) {
          manejadores.alRecibirOperativo(
            notificacion.snapshot,
            notificacion.instanteServidorEpochMs,
            performance.now(),
          );
        }
      } catch {
        // Se conserva el estado válido anterior.
      }
    });

    fuente.addEventListener('rutas-programadas', (ev) => {
      ultimoEvento = Date.now();
      try {
        const lote = JSON.parse((ev as MessageEvent<string>).data) as LoteRutasProgramadas;
        if (lote && Number.isFinite(lote.idSimulacion) && Array.isArray(lote.rutas)) {
          manejadores.alRecibirRutasProgramadas(lote, performance.now());
        }
      } catch {
        // Una instrucción de ruta inválida no afecta el cursor operativo.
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
