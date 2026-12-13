import type { PuntoSimulacion } from '../types/api';

/** Al menos dos puntos, y cada par consecutivo distinto y sobre una misma calle. */
export function trazadoValido(vertices: PuntoSimulacion[]): boolean {
  return vertices.length >= 2 && vertices.every((actual, i) => {
    if (i === 0) return true;
    const anterior = vertices[i - 1];
    return (anterior.x === actual.x) !== (anterior.y === actual.y);
  });
}
