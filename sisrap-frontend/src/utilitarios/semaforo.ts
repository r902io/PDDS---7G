import type { SemaforoFiltro } from '../types/api';

/** Porcentajes de la capacidad desde los que cambia el nivel. Se editan por escenario. */
export interface RangosSemaforo {
  amarilloDesdePct: number;
  rojoDesdePct: number;
}

export const RANGOS_INICIALES: RangosSemaforo = { amarilloDesdePct: 50, rojoDesdePct: 80 };

export const COLOR_SEMAFORO: Record<SemaforoFiltro, string> = {
  VACIO: '#9ca3af', VERDE: '#22c55e', AMARILLO: '#f59e0b', ROJO: '#ef4444',
};

export const ORDEN_NIVELES: SemaforoFiltro[] = ['VACIO', 'VERDE', 'AMARILLO', 'ROJO'];

/** Qué se clasifica: cambia el nombre del nivel, no la regla. */
export type Medida = 'unidades' | 'almacenes';

export const NOMBRE_NIVEL: Record<Medida, Record<SemaforoFiltro, string>> = {
  unidades: { VACIO: 'Vacía', VERDE: 'Baja', AMARILLO: 'Media', ROJO: 'Alta' },
  almacenes: { VACIO: 'Vacío', VERDE: 'Bajo', AMARILLO: 'Medio', ROJO: 'Alto' },
};

export function rangosValidos(r: RangosSemaforo): boolean {
  return Number.isInteger(r.amarilloDesdePct) && Number.isInteger(r.rojoDesdePct)
    && r.amarilloDesdePct >= 1 && r.amarilloDesdePct < r.rojoDesdePct && r.rojoDesdePct <= 100;
}

export function clasificarCarga(carga: number, capacidad: number, r: RangosSemaforo): SemaforoFiltro {
  if (carga <= 0) return 'VACIO';
  if (capacidad <= 0) return 'VERDE';
  const porcentaje = (carga / capacidad) * 100;
  return porcentaje >= r.rojoDesdePct ? 'ROJO' : porcentaje >= r.amarilloDesdePct ? 'AMARILLO' : 'VERDE';
}

/** "50 % a 79 %" */
export function rangoNivel(nivel: SemaforoFiltro, r: RangosSemaforo): string {
  switch (nivel) {
    case 'VACIO': return 'sin paquetes';
    case 'VERDE': return `hasta ${r.amarilloDesdePct - 1} %`;
    case 'AMARILLO': return `${r.amarilloDesdePct} % a ${r.rojoDesdePct - 1} %`;
    case 'ROJO': return `${r.rojoDesdePct} % o más`;
  }
}

/** "Media: 50 % a 79 % de la capacidad" */
export function describirNivel(medida: Medida, nivel: SemaforoFiltro, r: RangosSemaforo): string {
  return `${NOMBRE_NIVEL[medida][nivel]}: ${rangoNivel(nivel, r)}${nivel === 'VACIO' ? '' : ' de la capacidad'}`;
}
