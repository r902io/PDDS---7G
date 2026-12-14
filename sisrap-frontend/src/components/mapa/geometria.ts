/**
 * Geometría de las rutas en la retícula.
 *
 * - Todo trazado es ortogonal: si dos puntos consecutivos difieren en x e
 *   y a la vez, se inserta una esquina (primero x, luego y). Nunca hay
 *   diagonales ni curvas.
 */

export interface Nodo {
  x: number;
  y: number;
}

/** Expande una secuencia de puntos en pasos unitarios ortogonales. */
export function pasosUnitarios(puntos: ReadonlyArray<Nodo>): Nodo[] {
  if (puntos.length === 0 || puntos.some(p => !Number.isFinite(p.x) || !Number.isFinite(p.y))) return [];
  const salida: Nodo[] = [{ x: puntos[0].x, y: puntos[0].y }];
  for (let i = 1; i < puntos.length; i++) {
    let { x, y } = salida[salida.length - 1];
    const destino = puntos[i];
    while (x !== destino.x) {
      // El primer punto puede estar entre dos nodos durante la animación.
      x = destino.x > x ? Math.min(destino.x, Math.floor(x) + 1)
        : Math.max(destino.x, Math.ceil(x) - 1);
      salida.push({ x, y });
    }
    while (y !== destino.y) {
      y = destino.y > y ? Math.min(destino.y, Math.floor(y) + 1)
        : Math.max(destino.y, Math.ceil(y) - 1);
      salida.push({ x, y });
    }
  }
  return salida;
}

export interface Proyeccion {
  px: (x: number) => number;
  py: (y: number) => number;
  escala: number;
}

/** Distancia de un punto a un segmento, en píxeles. */
export function distanciaSegmento(
  p: [number, number],
  a: [number, number],
  b: [number, number]
): number {
  const vx = b[0] - a[0];
  const vy = b[1] - a[1];
  const largo2 = vx * vx + vy * vy;
  let t = largo2 === 0 ? 0 : ((p[0] - a[0]) * vx + (p[1] - a[1]) * vy) / largo2;
  t = Math.max(0, Math.min(1, t));
  const cx = a[0] + t * vx;
  const cy = a[1] + t * vy;
  return Math.hypot(p[0] - cx, p[1] - cy);
}
