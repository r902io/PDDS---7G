/**
 * Reglas de avería del escenario, explicadas para el usuario.
 *
 * Los valores se guardan en la plantilla del escenario y los aplica el backend
 * (ParametrosAverias en JdbcConfiguracionEscenario); aquí solo se describen.
 */
import type { TipoAveria } from '../types/api';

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
