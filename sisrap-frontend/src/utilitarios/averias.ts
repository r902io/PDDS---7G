/**
 * Todo lo que la interfaz dice y dibuja sobre las averías.
 *
 * Las reglas se guardan en la plantilla del escenario y las aplica el backend
 * (ParametrosAverias en JdbcConfiguracionEscenario); aquí solo se describen.
 */
import type { AveriaUnidad, TipoAveria } from '../types/api';
import { horaEnContexto } from './formato';

export interface ParametrosAverias {
  horasTipo1: number;
  horasDespuesFinTurnoTipo2: number;
  diasTipo3: number;
  horaRetornoTipo3: string;
  /** Espera compartida de las plantillas antiguas. Hoy cada tipo tiene la suya. */
  horasAntesTrasladoCentral: number;
  duracionTrasvaseHoras: number;
  horasAntesTrasladoTipo2: number;
  horasAntesTrasladoTipo3: number;
}

export const PARAMETROS_AVERIAS_INICIALES: ParametrosAverias = {
  horasTipo1: 2,
  horasDespuesFinTurnoTipo2: 8,
  diasTipo3: 2,
  horaRetornoTipo3: '15:00',
  horasAntesTrasladoCentral: 4,
  duracionTrasvaseHoras: 0.5,
  horasAntesTrasladoTipo2: 4,
  horasAntesTrasladoTipo3: 4,
};

/** "2 h", "1 h 30 min" o "45 min". */
export function duracionEnHoras(horas: number): string {
  if (!Number.isFinite(horas) || horas < 0) return 'sin definir';
  const minutos = Math.round(horas * 60);
  const h = Math.floor(minutos / 60);
  const m = minutos % 60;
  if (h === 0) return `${m} min`;
  return m === 0 ? `${h} h` : `${h} h ${m} min`;
}

/** Qué le pasa a la unidad en cada tipo, con los valores del escenario. */
export function reglaAveria(tipo: TipoAveria, p: ParametrosAverias): string {
  switch (tipo) {
    case 'TIPO1_MENOR':
      return `Se queda en el lugar ${duracionEnHoras(p.horasTipo1)} y después sigue su ruta con la carga.`;
    case 'TIPO2_INTERMEDIA':
      return `Se queda en el lugar ${duracionEnHoras(p.horasAntesTrasladoTipo2)}, pasa al taller del almacén central `
        + `y vuelve ${duracionEnHoras(p.horasDespuesFinTurnoTipo2)} después de que termina el turno en que ocurrió.`;
    case 'TIPO3_MAYOR':
      return `Se queda en el lugar ${duracionEnHoras(p.horasAntesTrasladoTipo3)}, pasa al taller del almacén central `
        + `y vuelve ${p.diasTipo3 === 1 ? 'al día siguiente' : `a los ${p.diasTipo3} días`}, a las ${p.horaRetornoTipo3}.`;
  }
}

/** Versión breve para la leyenda: "4 h en el lugar, vuelve 8 h después del turno". */
export function reglaCortaAveria(tipo: TipoAveria, p: ParametrosAverias): string {
  switch (tipo) {
    case 'TIPO1_MENOR':
      return `${duracionEnHoras(p.horasTipo1)} en el lugar`;
    case 'TIPO2_INTERMEDIA':
      return `${duracionEnHoras(p.horasAntesTrasladoTipo2)} en el lugar, vuelve ${duracionEnHoras(p.horasDespuesFinTurnoTipo2)} después del turno`;
    case 'TIPO3_MAYOR':
      return `${duracionEnHoras(p.horasAntesTrasladoTipo3)} en el lugar, vuelve ${p.diasTipo3 === 1 ? 'al día siguiente' : `a los ${p.diasTipo3} días`}, ${p.horaRetornoTipo3}`;
  }
}

// ---------------------------------------------------------------------------
// Cómo se nombra y se dibuja cada tipo
// ---------------------------------------------------------------------------

interface AspectoAveria {
  numero: 1 | 2 | 3;
  nombre: string;
  gravedad: string;
  /** Magenta, cada vez más intenso: ningún otro elemento del mapa usa ese tono. */
  color: string;
  colorNumero: string;
  forma: 'averiaTipo1' | 'averiaTipo2' | 'averiaTipo3';
}

export const AVERIAS: Record<TipoAveria, AspectoAveria> = {
  TIPO1_MENOR: { numero: 1, nombre: 'Avería tipo 1', gravedad: 'leve', color: '#F0ABFC', colorNumero: '#3B0764', forma: 'averiaTipo1' },
  TIPO2_INTERMEDIA: { numero: 2, nombre: 'Avería tipo 2', gravedad: 'moderada', color: '#D946EF', colorNumero: '#FFFFFF', forma: 'averiaTipo2' },
  TIPO3_MAYOR: { numero: 3, nombre: 'Avería tipo 3', gravedad: 'grave', color: '#A21CAF', colorNumero: '#FFFFFF', forma: 'averiaTipo3' },
};

export const ORDEN_AVERIAS: TipoAveria[] = ['TIPO1_MENOR', 'TIPO2_INTERMEDIA', 'TIPO3_MAYOR'];

/** "inmovilizada hasta 14:12" o "en taller hasta 03/10 15:00": la fecha solo si es otro día. */
export function situacionAveria(a: AveriaUnidad, reloj: string | null): string {
  const hasta = a.enTaller ? a.horaRetornoEstimada : a.finInmovilizacion;
  return `${a.enTaller ? 'en taller' : 'inmovilizada'} hasta ${horaEnContexto(hasta, reloj?.slice(0, 10) ?? null)}`;
}

/** "Avería T2 · inmovilizada hasta 14:12" */
export function etiquetaAveria(a: AveriaUnidad, reloj: string | null): string {
  return `Avería T${AVERIAS[a.tipo].numero} · ${situacionAveria(a, reloj)}`;
}
