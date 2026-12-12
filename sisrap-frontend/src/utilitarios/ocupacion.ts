import type { AlmacenOperativo, SemaforoFiltro, VehiculoSnapshot } from '../types/api';
import { esIlimitado } from './almacenes';
import { clasificarCarga, type RangosSemaforo } from './semaforo';
import { estaAveriado, estaEnMantenimiento } from './vehiculos';

export interface Ocupacion {
  paquetes: number;
  capacidad: number;
  /** null cuando no hay capacidad que medir. */
  porcentaje: number | null;
  nivel: SemaforoFiltro | null;
}

export interface OcupacionFlota extends Ocupacion {
  operativas: number;
  enRuta: number;
  total: number;
}

export interface OcupacionAlmacenes extends Ocupacion {
  intermedios: number;
}

function medir(paquetes: number, capacidad: number, r: RangosSemaforo): Ocupacion {
  return capacidad > 0
    ? { paquetes, capacidad, porcentaje: (paquetes / capacidad) * 100, nivel: clasificarCarga(paquetes, capacidad, r) }
    : { paquetes, capacidad, porcentaje: null, nivel: null };
}

/** Paquetes a bordo sobre la capacidad de las unidades operativas (ni averiadas ni en mantenimiento). */
export function ocupacionFlota(vehiculos: VehiculoSnapshot[], r: RangosSemaforo): OcupacionFlota {
  const operativas = vehiculos.filter((v) => !estaAveriado(v.estado) && !estaEnMantenimiento(v.estado));
  const suma = (campo: 'cargaActualPaquetes' | 'capacidadPaquetes') =>
    operativas.reduce((total, v) => total + Math.max(0, v[campo] ?? 0), 0);
  return {
    ...medir(suma('cargaActualPaquetes'), suma('capacidadPaquetes'), r),
    operativas: operativas.length,
    enRuta: operativas.filter((v) => v.estado === 'EN_RUTA' || v.estado === 'RETORNANDO_ALMACEN').length,
    total: vehiculos.length,
  };
}

/** Stock de los almacenes intermedios sobre su capacidad. El central no cuenta: es ilimitado. */
export function ocupacionAlmacenes(almacenes: AlmacenOperativo[], r: RangosSemaforo): OcupacionAlmacenes {
  const intermedios = almacenes.filter((a) => !esIlimitado(a));
  return {
    ...medir(
      intermedios.reduce((total, a) => total + Math.max(0, a.stockActual ?? 0), 0),
      intermedios.reduce((total, a) => total + (a.capacidadMaxima ?? 0), 0),
      r,
    ),
    intermedios: intermedios.length,
  };
}
