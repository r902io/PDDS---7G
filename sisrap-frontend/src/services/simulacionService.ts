import type {
  IniciarSimulacionRequest,
  LoteMovimientosVehiculo,
  NotificacionSimulacion,
  PaginaEventosSimulacion,
  PaginaEnvios,
  ResultadoPersistido,
  SnapshotSimulacion,
  ResumenRecorridoVehiculo,
  DetalleRecorridoVehiculo,
  VentanaEnvios,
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
  alRecibir: (snapshot: SnapshotSimulacion, instanteServidorEpochMs?: number) => void;
  /** Se aplica antes de recuperar el backlog para reflejar averías/bloqueos. */
  alRecibirOperativo: (snapshot: SnapshotSimulacion, instanteServidorEpochMs?: number) => void;
  alRecibirMovimientos: (lote: LoteMovimientosVehiculo) => void;
  alCambiarConexion: (estado: EstadoConexion) => void;
  esperaActividad: () => boolean;
}

const ESPERA_MIN_MS = 1_000;
const ESPERA_MAX_MS = 15_000;
const SILENCIO_ACTIVO_MS = 6_000;
const SILENCIO_INACTIVO_MS = 20_000;
const TAMANIO_PAGINA_EVENTOS = 500;

/**
 * SSE no transporta todos los movimientos: solo anuncia el cursor disponible.
 * El navegador recupera las páginas que le faltan desde MySQL. El cursor vive
 * dentro de esta suscripción, por lo que sobrevive a las reconexiones SSE.
 */
export function suscribirEventos(manejadores: ManejadoresEventos): () => void {
  let fuente: EventSource | null = null;
  let temporizador: ReturnType<typeof setTimeout> | null = null;
  let espera = ESPERA_MIN_MS;
  let cerrado = false;
  let ultimoEvento = Date.now();
  let idSimulacionCursor: number | null = null;
  let cursor = 0;
  let inicializado = false;
  let cadenaLectura: Promise<void> = Promise.resolve();

  const procesarNotificacion = async (notificacion: NotificacionSimulacion) => {
    const snapshot = notificacion?.snapshot;
    if (!snapshot) return;
    const idActual = snapshot.idSimulacion;
    const mismoSimulacion = inicializado && idActual != null && idActual === idSimulacionCursor;

    // Primer ingreso o una nueva corrida: la muestra actual es el punto de
    // partida. No hace falta reproducir el historial previo a la conexión.
    if (!mismoSimulacion) {
      idSimulacionCursor = idActual;
      cursor = Math.max(0, notificacion.ultimoIdEvento ?? 0);
      inicializado = true;
      manejadores.alRecibir(snapshot, notificacion.instanteServidorEpochMs);
      return;
    }

    const hasta = Math.max(cursor, notificacion.ultimoIdEvento ?? cursor);
    while (cursor < hasta && idActual != null) {
      const pagina = await simulacionService.eventosDesde(
        idActual,
        cursor,
        hasta,
        TAMANIO_PAGINA_EVENTOS,
      );

      for (const evento of pagina.eventos) {
        if (evento.idEvento <= cursor) continue;
        if (evento.tipo === 'MOVIMIENTOS') {
          manejadores.alRecibirMovimientos(evento.contenido as LoteMovimientosVehiculo);
        } else if (evento.tipo === 'ESTADO') {
          manejadores.alRecibirOperativo(evento.contenido as SnapshotSimulacion);
        }
        cursor = evento.idEvento;
      }

      // siguienteCursor avanza hasta el límite notificado cuando ya no quedan
      // filas de esta corrida; los huecos pueden pertenecer a otras corridas.
      if (pagina.siguienteCursor > cursor) cursor = pagina.siguienteCursor;
      if (!pagina.hayMas || pagina.eventos.length === 0) break;
    }

    // Solo se muestra la muestra nueva después de incorporar todos los
    // movimientos hasta su cursor. Así un snapshot no adelanta a los tramos.
    manejadores.alRecibir(snapshot, notificacion.instanteServidorEpochMs);
  };

  const encolarNotificacion = (notificacion: NotificacionSimulacion) => {
    cadenaLectura = cadenaLectura
      .then(() => procesarNotificacion(notificacion))
      .catch(() => {
        // No mover el cursor si la lectura falla. La próxima notificación
        // repetirá la recuperación desde el último evento confirmado.
        manejadores.alCambiarConexion('RECONECTANDO');
      });
  };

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
        encolarNotificacion(JSON.parse((ev as MessageEvent<string>).data) as NotificacionSimulacion);
      } catch {
        // Una notificación inválida no modifica el cursor confirmado.
      }
    });

    fuente.addEventListener('operativo', (ev) => {
      ultimoEvento = Date.now();
      try {
        const notificacion = JSON.parse((ev as MessageEvent<string>).data) as NotificacionSimulacion;
        // Averías, bloqueos y cambios de estado se reflejan sin esperar a que
        // el navegador termine de leer su cola histórica.
        if (notificacion.snapshot) {
          manejadores.alRecibirOperativo(notificacion.snapshot, notificacion.instanteServidorEpochMs);
        }
        encolarNotificacion(notificacion);
      } catch {
        // Se conserva el estado válido anterior.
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
