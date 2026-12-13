import { useSimulacion } from '../estado/SimulacionContext';
import { corridaActiva } from '../utilitarios/escenarios';
import { estaAveriado, estaEnMantenimiento } from '../utilitarios/vehiculos';

/**
 * Por qué no se puede registrar ahora una avería ni programar un mantenimiento
 * en esta unidad; null si se puede.
 */
export function useBloqueoIncidencia(estadoUnidad: string | null | undefined): string | null {
  const { snapshot, sesion } = useSimulacion();
  if (!corridaActiva(snapshot)) return 'Las incidencias se registran durante una corrida.';
  if (sesion.fase === 'CARGANDO') return 'Preparando la sesión.';
  if (sesion.fase === 'ERROR') return 'No hay una sesión disponible con el servidor.';
  if (estaAveriado(estadoUnidad)) return 'La unidad ya está averiada.';
  if (estaEnMantenimiento(estadoUnidad)) return 'La unidad está en mantenimiento.';
  return null;
}
