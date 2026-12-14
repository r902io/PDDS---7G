import type { AlmacenOperativo, SemaforoFiltro } from '../types/api';
import { clasificarCarga, type RangosSemaforo } from './semaforo';

export function esIlimitado(a: AlmacenOperativo): boolean {
  return a.tipo === 'CENTRAL' || a.capacidadMaxima == null;
}

/**
 * Única clasificación de almacenes: la comparten el mapa, la lista, los
 * filtros y el indicador global. El central siempre es verde porque su stock
 * es ilimitado; un intermedio está vacío cuando no le queda ningún paquete.
 */
export function clasificarAlmacen(a: AlmacenOperativo, r: RangosSemaforo): SemaforoFiltro {
  return esIlimitado(a) ? 'VERDE' : clasificarCarga(a.stockActual ?? 0, a.capacidadMaxima ?? 0, r);
}

export function esAlmacenVisible(a: AlmacenOperativo, niveles: SemaforoFiltro[], r: RangosSemaforo): boolean {
  return niveles.includes(clasificarAlmacen(a, r));
}
