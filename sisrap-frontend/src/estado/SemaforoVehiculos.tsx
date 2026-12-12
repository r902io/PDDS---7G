import { createContext, useContext, type ReactNode } from 'react';
import type { EscenarioSimulacion, VehiculoSnapshot } from '../types/api';
import { useConsulta } from '../hooks/useConsulta';
import { apiFetch } from '../services/apiClient';
import { Cargando, ErrorCarga } from '../components/ui/Avisos';
import { PARAMETROS_AVERIAS_INICIALES, type ParametrosAverias } from '../utilitarios/averias';
import { clasificarCarga, rangosValidos, RANGOS_INICIALES, type RangosSemaforo } from '../utilitarios/semaforo';
import { filtrarUnidades, type FiltrosListaUT } from '../utilitarios/vehiculos';

export { clasificarCarga, COLOR_SEMAFORO, rangosValidos, RANGOS_INICIALES, type RangosSemaforo } from '../utilitarios/semaforo';

export function clasificarVehiculo(v: VehiculoSnapshot, r: RangosSemaforo) {
  return clasificarCarga(v.cargaActualPaquetes ?? 0, v.capacidadPaquetes, r);
}

export function filtrarPorRangos(v: VehiculoSnapshot[], filtros: FiltrosListaUT, r: RangosSemaforo) {
  return filtrarUnidades(v, { ...filtros, semaforos: ['VACIO', 'VERDE', 'AMARILLO', 'ROJO'] })
    .filter((unidad) => filtros.semaforos.includes(clasificarVehiculo(unidad, r)));
}

// ---------------------------------------------------------------------------
// Parámetros del escenario que usa la vista de Operación
// ---------------------------------------------------------------------------

interface ParametrosOperacion {
  vehiculos: RangosSemaforo;
  almacenes: RangosSemaforo;
  averias: ParametrosAverias;
}

const INICIALES: ParametrosOperacion = {
  vehiculos: RANGOS_INICIALES,
  almacenes: RANGOS_INICIALES,
  averias: PARAMETROS_AVERIAS_INICIALES,
};

const Contexto = createContext<ParametrosOperacion>(INICIALES);
/** Rangos de carga de las unidades. */
export const useRangosSemaforo = () => useContext(Contexto).vehiculos;
/** Rangos de ocupación de los almacenes intermedios. */
export const useRangosAlmacenes = () => useContext(Contexto).almacenes;
export const useParametrosAverias = () => useContext(Contexto).averias;

interface PlantillaLeida {
  semaforoVehiculos?: RangosSemaforo;
  semaforoAlmacenes?: RangosSemaforo;
  parametrosAverias?: Partial<ParametrosAverias>;
}

export function SemaforoProvider({ escenario, children }: { escenario: EscenarioSimulacion | null; children: ReactNode }) {
  const consulta = useConsulta(async (senal) => {
    if (!escenario) return INICIALES;
    const plantilla = await apiFetch<PlantillaLeida>(
      `/api/configuracion-operativa/escenarios/${escenario}`, { autenticar: false, senal });
    const parametros: ParametrosOperacion = {
      vehiculos: plantilla.semaforoVehiculos ?? RANGOS_INICIALES,
      almacenes: plantilla.semaforoAlmacenes ?? RANGOS_INICIALES,
      averias: { ...PARAMETROS_AVERIAS_INICIALES, ...plantilla.parametrosAverias },
    };
    if (!rangosValidos(parametros.vehiculos) || !rangosValidos(parametros.almacenes))
      throw new Error('Los rangos del semáforo del escenario no son válidos.');
    return parametros;
  }, `semaforo-${escenario}`);
  if (consulta.error)
    return (
      <div className="flex flex-1 items-center justify-center p-6">
        <ErrorCarga titulo="No se pudieron cargar los parámetros del escenario" error={consulta.error} reintentar={consulta.recargar} className="w-full max-w-lg" />
      </div>
    );
  if (!consulta.datos || consulta.cargando)
    return <div className="flex flex-1 items-center justify-center p-6"><Cargando texto="Cargando parámetros del escenario…" /></div>;
  return <Contexto.Provider value={consulta.datos}>{children}</Contexto.Provider>;
}
