import type { MovimientoVehiculo, PuntoSimulacion, VehiculoSnapshot } from '../../types/api';
import { estaAveriado, estaEnMantenimiento } from '../../utilitarios/vehiculos';

/** El retraso es solo de presentación; alcanza para tener siempre una muestra por delante. */
const RETRASO_MS = 2_800;
/** Con un silencio más largo no se inventa movimiento: la unidad espera en su último punto. */
const MAX_INTERVALO_MS = 10_000;
const MAX_MUESTRAS = 12;
const MAX_NODOS_RUTA = 512;
const EPS = 1e-5;

export type Direccion = 'E' | 'O' | 'N' | 'S';

export interface PosicionVisual extends PuntoSimulacion {
  direccion: Direccion;
}

interface Tramo {
  puntos: PuntoSimulacion[];
  /** Distancia acumulada en cada punto. */
  acumulado: number[];
}

interface Muestra extends PuntoSimulacion {
  instante: number;
  nodo: PuntoSimulacion;
  /** Último nodo recorrido, según la numeración del motor. */
  secuencia: number;
  camino: PuntoSimulacion[];
  /** Lleva un pedido o vuelve a un almacén: su ruta se dibuja. */
  conDestino: boolean;
  /** Recorrido desde la muestra anterior; null si no se puede saber por dónde fue. */
  desdeAnterior: Tramo | null;
}

interface MuestraReloj {
  instante: number;
  /** Hora simulada como eje numérico, sin zona. */
  simulado: number;
}

const coincide = (a: PuntoSimulacion, b: PuntoSimulacion) => Math.abs(a.x - b.x) + Math.abs(a.y - b.y) < EPS;
const enDiagonal = (a: PuntoSimulacion, b: PuntoSimulacion) => Math.abs(a.x - b.x) > EPS && Math.abs(a.y - b.y) > EPS;

/** null si algún paso es diagonal o salta más de una cuadra. */
function crearTramo(puntos: PuntoSimulacion[]): Tramo | null {
  const limpios = puntos.filter((p, i) => i === 0 || !coincide(p, puntos[i - 1]));
  const acumulado = [0];
  for (let i = 1; i < limpios.length; i++) {
    const a = limpios[i - 1], b = limpios[i];
    const paso = Math.abs(b.x - a.x) + Math.abs(b.y - a.y);
    if (enDiagonal(a, b) || paso > 1 + EPS) return null;
    acumulado.push(acumulado[i - 1] + paso);
  }
  return { puntos: limpios, acumulado };
}

/** Punto a cierta distancia del inicio y el índice del punto que sigue. */
function ubicarEn(tramo: Tramo, distancia: number): { punto: PuntoSimulacion; siguiente: number } {
  const { puntos, acumulado } = tramo;
  for (let i = 1; i < puntos.length; i++) {
    if (distancia > acumulado[i]) continue;
    const a = puntos[i - 1], b = puntos[i];
    const f = (distancia - acumulado[i - 1]) / (acumulado[i] - acumulado[i - 1]);
    return { punto: { x: a.x + (b.x - a.x) * f, y: a.y + (b.y - a.y) * f }, siguiente: i };
  }
  return { punto: puntos[puntos.length - 1], siguiente: puntos.length };
}

function rumbo(a: PuntoSimulacion, b: PuntoSimulacion | undefined): Direccion | null {
  if (!b || coincide(a, b)) return null;
  const dx = b.x - a.x, dy = b.y - a.y;
  return Math.abs(dx) >= Math.abs(dy) ? (dx > 0 ? 'E' : 'O') : dy > 0 ? 'N' : 'S';
}

/** Quita puntos repetidos y pone la esquina si una ruta nueva no empieza justo donde está la unidad. */
function ortogonal(puntos: PuntoSimulacion[]): PuntoSimulacion[] {
  const salida: PuntoSimulacion[] = [];
  for (const p of puntos) {
    const previo = salida[salida.length - 1];
    if (previo && coincide(previo, p)) continue;
    if (previo && enDiagonal(previo, p)) salida.push({ x: p.x, y: previo.y });
    salida.push({ x: p.x, y: p.y });
  }
  return salida;
}

/**
 * Lo que se ve moverse en el mapa.
 *
 * El servidor publica la posición de cada unidad cerca de una vez por segundo y
 * el flujo puede llegar en ráfagas. Se guarda un búfer corto y se reproduce con
 * un retraso fijo. La posición, la dirección, la ruta pendiente y la hora en
 * pantalla salen siempre de aquí: el reloj, el icono y su línea corresponden al
 * mismo instante.
 */
export class AnimadorVehiculos {
  private historial = new Map<string, Muestra[]>();
  private direcciones = new Map<string, Direccion>();
  private relojes: MuestraReloj[] = [];
  /** Nodos recorridos que informó el motor, por unidad y secuencia, hasta que una muestra los usa. */
  private recorridos = new Map<string, Map<number, PuntoSimulacion>>();

  /** Olvida el movimiento previo: al pausar, al reanudar o al volver a la pestaña. */
  descartarMovimiento() {
    this.historial.clear();
    this.relojes = [];
  }

  /** Nueva corrida: tampoco vale la última dirección de cada unidad. */
  reiniciar() {
    this.descartarMovimiento();
    this.direcciones.clear();
    this.recorridos.clear();
  }

  agregarMovimientos(movimientos: MovimientoVehiculo[]) {
    for (const m of movimientos) {
      let nodos = this.recorridos.get(m.idVehiculo);
      if (!nodos) this.recorridos.set(m.idVehiculo, (nodos = new Map()));
      nodos.set(m.secuencia, m.destino);
    }
  }

  actualizar(vehiculos: VehiculoSnapshot[], instante: number, reloj: string | null | undefined, animar: boolean) {
    const simulado = reloj ? Date.parse(`${reloj.slice(0, 19)}Z`) : NaN;
    if (Number.isFinite(simulado) && instante > (this.relojes[this.relojes.length - 1]?.instante ?? -Infinity)) {
      this.relojes.push({ instante, simulado });
      if (this.relojes.length > MAX_MUESTRAS) this.relojes.shift();
    }

    const presentes = new Set<string>();
    for (const v of vehiculos) {
      presentes.add(v.idVehiculo);
      const muestra: Muestra = {
        instante,
        x: Number.isFinite(v.xVisual) ? v.xVisual! : v.x,
        y: Number.isFinite(v.yVisual) ? v.yVisual! : v.y,
        nodo: { x: v.x, y: v.y },
        secuencia: v.secuenciaMovimiento ?? 0,
        camino: (v.caminoActual ?? []).slice(0, MAX_NODOS_RUTA),
        conDestino: v.pedidoObjetivo != null || v.estado === 'RETORNANDO_ALMACEN',
        desdeAnterior: null,
      };
      const muestras = this.historial.get(v.idVehiculo) ?? [];
      // Una unidad averiada o en mantenimiento no avanza: se muestra donde quedó.
      if (!animar || estaAveriado(v.estado) || estaEnMantenimiento(v.estado)) muestras.length = 0;
      if (muestras.length > 0 && instante <= muestras[muestras.length - 1].instante) muestras.pop();
      const anterior = muestras[muestras.length - 1];
      if (anterior) muestra.desdeAnterior = this.tramoEntre(v.idVehiculo, anterior, muestra);
      muestras.push(muestra);
      if (muestras.length > MAX_MUESTRAS) muestras.shift();
      this.historial.set(v.idVehiculo, muestras);
      this.olvidarRecorrido(v.idVehiculo, (anterior ?? muestra).secuencia);
    }
    for (const id of this.historial.keys()) if (!presentes.has(id)) this.historial.delete(id);
  }

  /** "AAAA-MM-DDTHH:MM:SS" que corresponde a las posiciones en pantalla. */
  hora(ahora: number): string | null {
    const { relojes } = this;
    if (relojes.length === 0) return null;
    const objetivo = ahora - RETRASO_MS;
    let simulado = relojes[relojes.length - 1].simulado;
    if (objetivo <= relojes[0].instante) simulado = relojes[0].simulado;
    else {
      for (let i = 1; i < relojes.length; i++) {
        const a = relojes[i - 1], b = relojes[i];
        if (objetivo > b.instante) continue;
        simulado = a.simulado + ((b.simulado - a.simulado) * (objetivo - a.instante)) / (b.instante - a.instante);
        break;
      }
    }
    return new Date(simulado).toISOString().slice(0, 19);
  }

  /** Dónde se ve la unidad y hacia dónde mira: el tramo que recorre o, si está quieta, el último. */
  posicion(id: string, ahora: number): PosicionVisual | null {
    const vista = this.ver(id, ahora);
    if (!vista) return null;
    const actual = rumbo(vista.punto, vista.resto[0] ?? vista.camino[0]);
    if (actual) this.direcciones.set(id, actual);
    return { x: vista.punto.x, y: vista.punto.y, direccion: actual ?? this.direcciones.get(id) ?? 'E' };
  }

  /** Ruta que le falta a la unidad desde el punto en que se la ve; vacía si no lleva destino. */
  pendiente(id: string, ahora: number): PuntoSimulacion[] {
    const vista = this.ver(id, ahora);
    if (!vista?.conDestino) return [];
    const muestras = this.historial.get(id)!;
    const puntos = [vista.punto, ...vista.resto];
    for (let i = vista.indice + 1; i < muestras.length; i++) {
      const tramo = muestras[i].desdeAnterior;
      // No se sabe cómo sigue: se muestra la ruta que tenía asignada hasta ahí.
      if (!tramo) return ortogonal([...puntos, ...muestras[i - 1].camino]);
      puntos.push(...tramo.puntos.slice(1));
    }
    return ortogonal([...puntos, ...muestras[muestras.length - 1].camino]);
  }

  /**
   * Une dos muestras por los nodos que el motor informó haber recorrido. Si
   * faltan, por la ruta que la unidad ya tenía asignada.
   */
  private tramoEntre(id: string, anterior: Muestra, siguiente: Muestra): Tramo | null {
    const nodos: PuntoSimulacion[] = [];
    const recorridos = this.recorridos.get(id);
    let completo = siguiente.secuencia >= anterior.secuencia;
    for (let s = anterior.secuencia + 1; completo && s <= siguiente.secuencia; s++) {
      const nodo = recorridos?.get(s);
      if (nodo) nodos.push(nodo);
      else completo = false;
    }
    if (!completo) {
      const indice = anterior.camino.findIndex((p) => coincide(p, siguiente.nodo));
      if (indice >= 0) return crearTramo([anterior, ...anterior.camino.slice(0, indice + 1), siguiente]);
      return coincide(anterior.nodo, siguiente.nodo) ? crearTramo([anterior, siguiente]) : null;
    }
    // Si cambió de ruta a media cuadra, vuelve al nodo del que salió.
    const primero = nodos[0] ?? siguiente;
    const puntos = enDiagonal(anterior, primero) ? [anterior, anterior.nodo] : [anterior];
    return crearTramo([...puntos, ...nodos, siguiente]);
  }

  private olvidarRecorrido(id: string, hasta: number) {
    const nodos = this.recorridos.get(id);
    if (!nodos) return;
    for (const secuencia of nodos.keys()) if (secuencia <= hasta) nodos.delete(secuencia);
    if (nodos.size === 0) this.recorridos.delete(id);
  }

  /** Punto en pantalla, lo que le falta del tramo y la muestra hacia la que avanza. */
  private ver(id: string, ahora: number): {
    punto: PuntoSimulacion;
    resto: PuntoSimulacion[];
    camino: PuntoSimulacion[];
    indice: number;
    conDestino: boolean;
  } | null {
    const muestras = this.historial.get(id);
    if (!muestras?.length) return null;
    const objetivo = ahora - RETRASO_MS;
    const quieta = (indice: number) => ({
      punto: muestras[indice], resto: [], camino: muestras[indice].camino, indice, conDestino: muestras[indice].conDestino,
    });
    if (muestras.length === 1 || objetivo <= muestras[0].instante) return quieta(0);

    for (let i = 1; i < muestras.length; i++) {
      const a = muestras[i - 1], b = muestras[i];
      if (objetivo > b.instante) continue;
      const tramo = b.desdeAnterior;
      const duracion = b.instante - a.instante;
      if (!tramo || duracion > MAX_INTERVALO_MS) return quieta(i - 1);
      const total = tramo.acumulado[tramo.acumulado.length - 1];
      const { punto, siguiente } = ubicarEn(tramo, (total * (objetivo - a.instante)) / duracion);
      return { punto, resto: tramo.puntos.slice(siguiente), camino: b.camino, indice: i, conDestino: a.conDestino || b.conDestino };
    }
    return quieta(muestras.length - 1);
  }
}
