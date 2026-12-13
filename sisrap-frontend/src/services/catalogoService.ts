import type {
  AlmacenOperativo,
  AveriaVehiculo,
  BloqueoRespuesta,
  CrearBloqueoRequest,
  EstadoPedido,
  MantenimientoVehiculo,
  MapaCiudad,
  PaginaPedidos,
  PedidoOperativo,
  TipoAveria,
  TipoMantenimiento,
  VehiculoOperativo,
} from '../types/api';
import { apiFetch } from './apiClient';

/** Operaciones de catálogo y mantenimiento usadas por la interfaz. */
export const catalogoService = {
  mapa(senal?: AbortSignal): Promise<MapaCiudad> {
    return apiFetch<MapaCiudad>('/api/mapa', { autenticar: false, senal });
  },

  almacenes(senal?: AbortSignal): Promise<AlmacenOperativo[]> {
    return apiFetch<AlmacenOperativo[]>('/api/almacenes', { autenticar: false, senal });
  },

  vehiculos(senal?: AbortSignal): Promise<VehiculoOperativo[]> {
    return apiFetch<VehiculoOperativo[]>('/api/vehiculos', { autenticar: false, senal });
  },

  averias(idVehiculo: string, senal?: AbortSignal): Promise<AveriaVehiculo[]> {
    return apiFetch<AveriaVehiculo[]>(`/api/vehiculos/${encodeURIComponent(idVehiculo)}/averias`, {
      autenticar: false,
      senal,
    });
  },

  /** El servidor fija la ocurrencia en su reloj simulado y calcula el retorno con las reglas del escenario. */
  registrarAveria(idVehiculo: string, tipoAveria: TipoAveria, fechaOcurrencia: string): Promise<AveriaVehiculo> {
    return apiFetch<AveriaVehiculo>(`/api/vehiculos/${encodeURIComponent(idVehiculo)}/averias`, {
      metodo: 'POST',
      cuerpo: { tipoAveria, fechaOcurrencia, horaRetornoEstimada: null },
    });
  },

  mantenimientos(idVehiculo: string, senal?: AbortSignal): Promise<MantenimientoVehiculo[]> {
    return apiFetch<MantenimientoVehiculo[]>(
      `/api/vehiculos/${encodeURIComponent(idVehiculo)}/mantenimientos`,
      { autenticar: false, senal }
    );
  },

  registrarMantenimiento(
    idVehiculo: string,
    datos: { tipo: TipoMantenimiento; fechaInicio: string; fechaFin: string }
  ): Promise<MantenimientoVehiculo> {
    return apiFetch<MantenimientoVehiculo>(`/api/vehiculos/${encodeURIComponent(idVehiculo)}/mantenimientos`, {
      metodo: 'POST',
      cuerpo: datos,
    });
  },

  pedidos(
    filtros: { anio?: number; mes?: number; estado?: EstadoPedido; pagina: number; tamanio: number },
    senal?: AbortSignal
  ): Promise<PaginaPedidos> {
    const q = new URLSearchParams();
    if (filtros.anio != null) q.set('anio', String(filtros.anio));
    if (filtros.mes != null) q.set('mes', String(filtros.mes));
    if (filtros.estado) q.set('estado', filtros.estado);
    q.set('pagina', String(filtros.pagina));
    q.set('tamanio', String(filtros.tamanio));
    return apiFetch<PaginaPedidos>(`/api/pedidos?${q.toString()}`, { autenticar: false, senal });
  },

  /** Pedidos sin entregar y entregados en las últimas horas del reloj simulado. */
  pedidosVigentes(horasEntregados: number, senal?: AbortSignal): Promise<PedidoOperativo[]> {
    return apiFetch<PedidoOperativo[]>(`/api/pedidos/vigentes?entregadosUltimasHoras=${horasEntregados}`, {
      autenticar: false,
      senal,
    });
  },

  /**
   * Bloqueos con su estado evaluado en `instante` (LocalDateTime sin zona).
   * Sin instante, el backend usa la hora de su servidor.
   */
  bloqueos(instante?: string | null, senal?: AbortSignal): Promise<BloqueoRespuesta[]> {
    const q = instante ? `?instante=${encodeURIComponent(instante)}` : '';
    return apiFetch<BloqueoRespuesta[]>(`/api/bloqueos${q}`, { autenticar: false, senal });
  },

  crearBloqueo(datos: CrearBloqueoRequest): Promise<BloqueoRespuesta> {
    return apiFetch<BloqueoRespuesta>('/api/bloqueos', {
      metodo: 'POST',
      cuerpo: datos,
    });
  },

  cancelarBloqueo(idIncidencia: number): Promise<void> {
    return apiFetch<void>(`/api/bloqueos/${idIncidencia}`, {
      metodo: 'DELETE',
    });
  },
};
