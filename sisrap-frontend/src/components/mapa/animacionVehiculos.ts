import type {
  MovimientoVehiculo,
  PuntoSimulacion,
  VehiculoSnapshot,
} from '../../types/api';
import { estaAveriado, estaEnMantenimiento } from '../../utilitarios/vehiculos';

type Punto = PuntoSimulacion;
interface Transicion {
  puntos: Punto[];
  origen: Punto;
  destino: Punto;
  inicio: number;
  fin: number;
  duracion: number;
  longitudes: number[];
  distancia: number;
}
interface Unidad {
  muestra: VehiculoSnapshot;
  transiciones: Transicion[];
  /** Último movimiento confirmado o reconstruido para esta unidad. */
  secuencia: number;
}
interface RelojMuestra {
  recibido: number;
  simulado: number;
}

const EPS = 1e-6;
const RETRASO_REPRODUCCION_MS = 1_000;
const MAX_MUESTRAS_RELOJ = 24;
const MAX_MOVIMIENTOS_PENDIENTES = 4_096;
const MAX_TRANSICIONES_POR_UNIDAD = 256;
const igual = (a: Punto, b: Punto) =>
  Math.abs(a.x - b.x) + Math.abs(a.y - b.y) < EPS;
const posicion = (v: VehiculoSnapshot): Punto => ({
  x: Number.isFinite(v.xVisual) ? v.xVisual! : v.x,
  y: Number.isFinite(v.yVisual) ? v.yVisual! : v.y,
});

function tiempoSimulado(valor: string): number {
  // LocalDateTime de Java no contiene zona. Se usa UTC solo como eje numérico.
  const ms = Date.parse(valor.replace(/Z$/, '') + 'Z');
  return Number.isFinite(ms) ? ms : NaN;
}

function crear(puntos: Punto[], inicio: number, fin: number): Transicion {
  const limpios = puntos.filter((p, i) => i === 0 || !igual(p, puntos[i - 1]));
  const longitudes = [0];
  for (let i = 1; i < limpios.length; i++) {
    const a = limpios[i - 1], b = limpios[i];
    longitudes.push(longitudes[i - 1] + Math.abs(b.x - a.x) + Math.abs(b.y - a.y));
  }
  const origen = limpios[0] ?? { x: 0, y: 0 };
  const destino = limpios[limpios.length - 1] ?? origen;
  return {
    puntos: limpios,
    origen,
    destino,
    inicio,
    fin: Math.max(inicio, fin),
    duracion: Math.max(0, fin - inicio),
    longitudes,
    distancia: longitudes[longitudes.length - 1],
  };
}

function recorrer(tr: Transicion, ahora: number): { punto: Punto; restantes: Punto[] } {
  const avance = tr.duracion > 0
    ? Math.max(0, Math.min(1, (ahora - tr.inicio) / tr.duracion))
    : 1;
  const distancia = avance * tr.distancia;
  for (let i = 1; i < tr.puntos.length; i++) {
    if (distancia >= tr.longitudes[i] - EPS) continue;
    const a = tr.puntos[i - 1], b = tr.puntos[i];
    const tramo = tr.longitudes[i] - tr.longitudes[i - 1];
    const t = tramo > 0 ? (distancia - tr.longitudes[i - 1]) / tramo : 1;
    const punto = { x: a.x + (b.x - a.x) * t, y: a.y + (b.y - a.y) * t };
    return { punto, restantes: [punto, ...tr.puntos.slice(i)] };
  }
  const ultimo = tr.puntos[tr.puntos.length - 1];
  return { punto: ultimo, restantes: [ultimo] };
}

/** Reconstrucción de respaldo para snapshots recibidos sin el lote de eventos. */
function trayecto(previo: VehiculoSnapshot, actual: VehiculoSnapshot): Punto[] | null {
  const origen = posicion(previo), destino = posicion(actual);
  const puntos = [origen];
  if (actual.secuenciaMovimiento != null && previo.secuenciaMovimiento != null) {
    if (actual.secuenciaMovimiento < previo.secuenciaMovimiento) return null;
    const pasos = (actual.movimientosRecientes ?? [])
      .filter((p) => p.secuencia > previo.secuenciaMovimiento!);
    let siguiente = previo.secuenciaMovimiento + 1;
    for (const paso of pasos) {
      if (paso.secuencia !== siguiente++) return null;
      puntos.push({ x: paso.x, y: paso.y });
    }
    if (siguiente - 1 !== actual.secuenciaMovimiento) return null;
    if (pasos.length === 0
        && Math.abs(origen.x - destino.x) + Math.abs(origen.y - destino.y) > 1 + EPS) return null;
  } else if (!igual(origen, destino)) {
    let encontrado = false;
    for (const nodo of previo.caminoActual.slice(0, 256)) {
      puntos.push(nodo);
      if (igual(nodo, destino)) { encontrado = true; break; }
    }
    if (!encontrado) {
      if (Math.abs(origen.x - destino.x) + Math.abs(origen.y - destino.y) > 1 + EPS) return null;
      puntos.length = 1;
    }
  }
  puntos.push(destino);
  for (let i = 1; i < puntos.length; i++) {
    const a = puntos[i - 1], b = puntos[i];
    if (Math.abs(a.x - b.x) > EPS && Math.abs(a.y - b.y) > EPS) return null;
    if (Math.abs(a.x - b.x) + Math.abs(a.y - b.y) > 1 + EPS) return null;
  }
  return puntos;
}

/**
 * Reproductor local. El servidor entrega tramos con tiempo simulado de inicio
 * y fin; este componente los convierte a tiempo de navegador e interpola cada
 * cuadro sin pedir posiciones nuevas al backend.
 */
export class AnimadorVehiculos {
  private unidades = new Map<string, Unidad>();
  private corrida: number | null = null;
  private recibido: number | null = null;
  private relojes: RelojMuestra[] = [];
  private pendientes: MovimientoVehiculo[] = [];
  private animando = false;

  actualizar(
    vehiculos: VehiculoSnapshot[],
    corrida: number | null,
    ahora: number,
    animar: boolean,
    reloj?: string | null,
    forzarResincronizacion = false,
  ) {
    const reiniciar = forzarResincronizacion
      || corrida !== this.corrida
      || this.recibido == null
      || ahora - this.recibido > 4_000
      || ahora < this.recibido
      || animar !== this.animando;

    if (reiniciar || !animar) {
      this.unidades.clear();
      this.relojes = [];
      this.pendientes = [];
    }

    const anterior = this.recibido ?? ahora;
    if (animar && reloj) this.agregarMuestraReloj(reloj, ahora);

    // Los eventos SSE se reciben antes del snapshot de su mismo ciclo. Al
    // actualizar primero el reloj se pueden calendarizar antes de sincronizar
    // las secuencias que vienen en el snapshot.
    if (animar) this.procesarPendientes(ahora);

    const actuales = new Set<string>();
    for (const actual of vehiculos) {
      actuales.add(actual.idVehiculo);
      const previo = this.unidades.get(actual.idVehiculo);
      const secuenciaSnapshot = actual.secuenciaMovimiento ?? 0;
      const fijo = !animar || reiniciar || !previo
        || estaAveriado(actual.estado) || estaEnMantenimiento(actual.estado);

      if (fijo) {
        this.unidades.set(actual.idVehiculo, {
          muestra: actual,
          transiciones: [crear([posicion(actual)], ahora, ahora)],
          secuencia: secuenciaSnapshot,
        });
        continue;
      }

      // Si el snapshot avanzó y aún no llegó el evento correspondiente, se
      // intenta reconstruir con movimientosRecientes. Si el evento está en
      // cola, se espera: así no se duplica el mismo tramo.
      if (secuenciaSnapshot > previo.secuencia) {
        const pendienteDeUnidad = this.pendientes.some((m) =>
          m.idVehiculo === actual.idVehiculo
          && m.secuencia > previo.secuencia
          && m.secuencia <= secuenciaSnapshot
        );
        if (!pendienteDeUnidad) {
          const camino = trayecto(previo.muestra, actual);
          if (camino) {
            const inicio = anterior + RETRASO_REPRODUCCION_MS;
            const fin = ahora + RETRASO_REPRODUCCION_MS;
            previo.transiciones.push(crear(camino, inicio, Math.max(inicio, fin)));
            previo.secuencia = secuenciaSnapshot;
            this.limitarTransiciones(previo);
          } else {
            previo.transiciones = [crear([posicion(actual)], ahora, ahora)];
            previo.secuencia = secuenciaSnapshot;
          }
        }
      }

      previo.muestra = actual;
    }

    for (const id of this.unidades.keys()) {
      if (!actuales.has(id)) this.unidades.delete(id);
    }

    if (animar) this.procesarPendientes(ahora);
    this.corrida = corrida;
    this.recibido = ahora;
    this.animando = animar;
  }

  agregarMovimientos(movimientos: MovimientoVehiculo[], ahora: number) {
    if (!this.animando || movimientos.length === 0) return;
    for (const movimiento of movimientos) {
      if (!movimiento?.idVehiculo || !Number.isFinite(movimiento.secuencia)) continue;
      this.pendientes.push(movimiento);
    }
    if (this.pendientes.length > MAX_MOVIMIENTOS_PENDIENTES) {
      // Se abandona el backlog visual y se espera al siguiente snapshot para
      // reconstruir la posición actual. La simulación no se afecta.
      this.pendientes = [];
      for (const unidad of this.unidades.values()) {
        const p = posicion(unidad.muestra);
        unidad.transiciones = [crear([p], ahora, ahora)];
        unidad.secuencia = unidad.muestra.secuenciaMovimiento ?? unidad.secuencia;
      }
      return;
    }
    this.procesarPendientes(ahora);
  }

  private agregarMuestraReloj(reloj: string, recibido: number) {
    const simulado = tiempoSimulado(reloj);
    if (!Number.isFinite(simulado)) return;
    const ultima = this.relojes[this.relojes.length - 1];
    if (ultima && simulado < ultima.simulado) return;
    if (ultima && simulado === ultima.simulado) return;
    this.relojes.push({ recibido, simulado });
    while (this.relojes.length > MAX_MUESTRAS_RELOJ) this.relojes.shift();
  }

  /** Convierte un instante del reloj simulado a la línea temporal del navegador. */
  private simuladoAReal(simulado: number): number | null {
    if (this.relojes.length < 2) return null;

    for (let i = 1; i < this.relojes.length; i++) {
      const a = this.relojes[i - 1], b = this.relojes[i];
      const deltaSimulado = b.simulado - a.simulado;
      if (deltaSimulado <= 0) continue;
      if (simulado >= a.simulado && simulado <= b.simulado) {
        const proporcion = (simulado - a.simulado) / deltaSimulado;
        return a.recibido + proporcion * (b.recibido - a.recibido);
      }
    }

    // Los tramos recién recibidos suelen terminar poco antes del último
    // snapshot. La extrapolación usa la velocidad observada entre muestras.
    const ultimo = this.relojes[this.relojes.length - 1];
    for (let i = this.relojes.length - 1; i > 0; i--) {
      const a = this.relojes[i - 1], b = this.relojes[i];
      const deltaSimulado = b.simulado - a.simulado;
      const deltaReal = b.recibido - a.recibido;
      if (deltaSimulado > 0 && deltaReal > 0) {
        const msPorMsSimulado = deltaReal / deltaSimulado;
        if (simulado > ultimo.simulado) {
          return ultimo.recibido + (simulado - ultimo.simulado) * msPorMsSimulado;
        }
        break;
      }
    }

    const primero = this.relojes[0];
    for (let i = 1; i < this.relojes.length; i++) {
      const b = this.relojes[i];
      const deltaSimulado = b.simulado - primero.simulado;
      const deltaReal = b.recibido - primero.recibido;
      if (deltaSimulado > 0 && deltaReal > 0 && simulado < primero.simulado) {
        return primero.recibido + (simulado - primero.simulado) * deltaReal / deltaSimulado;
      }
    }
    return null;
  }

  private procesarPendientes(ahora: number) {
    if (this.pendientes.length === 0) return;
    const restantes: MovimientoVehiculo[] = [];

    for (const movimiento of this.pendientes) {
      const unidad = this.unidades.get(movimiento.idVehiculo);
      if (!unidad) {
        restantes.push(movimiento);
        continue;
      }
      if (movimiento.secuencia <= unidad.secuencia) continue;
      if (movimiento.secuencia !== unidad.secuencia + 1) {
        restantes.push(movimiento);
        continue;
      }

      const inicioSimulado = tiempoSimulado(movimiento.inicioSimulado);
      const finSimulado = tiempoSimulado(movimiento.finSimulado);
      const inicioCalculado = this.simuladoAReal(inicioSimulado);
      const finCalculado = this.simuladoAReal(finSimulado);
      if (inicioCalculado == null || finCalculado == null) {
        restantes.push(movimiento);
        continue;
      }

      const origen = movimiento.origen;
      const destino = movimiento.destino;
      const distancia = Math.abs(destino.x - origen.x) + Math.abs(destino.y - origen.y);
      const ortogonal = Math.abs(destino.x - origen.x) < EPS
        || Math.abs(destino.y - origen.y) < EPS;
      if (!ortogonal || distancia > 1 + EPS || distancia < EPS) {
        // Un evento inválido no debe mover el vehículo por una diagonal ni
        // inventar una conexión vial.
        unidad.transiciones = [crear([posicion(unidad.muestra)], ahora, ahora)];
        unidad.secuencia = movimiento.secuencia;
        continue;
      }

      let inicio = inicioCalculado + RETRASO_REPRODUCCION_MS;
      let fin = Math.max(inicio + 20, finCalculado + RETRASO_REPRODUCCION_MS);
      const ultimaTransicion = unidad.transiciones[unidad.transiciones.length - 1];
      if (ultimaTransicion && inicio < ultimaTransicion.fin) {
        const ajuste = ultimaTransicion.fin - inicio;
        inicio += ajuste;
        fin += ajuste;
      }
      // Si una red lenta entrega un tramo tarde, se conserva su duración y se
      // inicia desde ahora; se evita saltar directamente a la coordenada final.
      if (inicio < ahora) {
        const ajuste = ahora - inicio;
        inicio += ajuste;
        fin += ajuste;
      }

      unidad.transiciones.push(crear([origen, destino], inicio, fin));
      unidad.secuencia = movimiento.secuencia;
      this.limitarTransiciones(unidad);
    }

    this.pendientes = restantes;
  }

  private limitarTransiciones(unidad: Unidad) {
    if (unidad.transiciones.length <= MAX_TRANSICIONES_POR_UNIDAD) return;
    // Solo se compactan segmentos ya programados de la misma unidad. La
    // polilínea conserva los nodos; no se descartan destinos intermedios.
    const compactadas = unidad.transiciones;
    const puntos: Punto[] = [];
    for (const transicion of compactadas) {
      for (const punto of transicion.puntos) {
        if (puntos.length === 0 || !igual(puntos[puntos.length - 1], punto)) puntos.push(punto);
      }
    }
    const primera = compactadas[0], ultima = compactadas[compactadas.length - 1];
    unidad.transiciones = [crear(puntos, primera.inicio, ultima.fin)];
  }

  private podar(unidad: Unidad, ahora: number) {
    while (unidad.transiciones.length > 1 && unidad.transiciones[1].inicio <= ahora) {
      unidad.transiciones.shift();
    }
  }

  posicion(id: string, ahora: number): Punto | null {
    const unidad = this.unidades.get(id);
    if (!unidad) return null;
    this.podar(unidad, ahora);
    const transicion = unidad.transiciones[0];
    if (!transicion) return posicion(unidad.muestra);
    if (ahora < transicion.inicio) return transicion.origen;
    return recorrer(transicion, ahora).punto;
  }

  /** Une el tramo que se reproduce con la ruta futura del snapshot. */
  camino(id: string, ahora: number): { recorrido: Punto[]; pendiente: Punto[] } {
    const unidad = this.unidades.get(id);
    if (!unidad) return { recorrido: [], pendiente: [] };
    this.podar(unidad, ahora);

    const recorrido: Punto[] = [];
    const pendiente: Punto[] = [];
    const agregar = (lista: Punto[], punto: Punto) => {
      if (!lista.length || !igual(lista[lista.length - 1], punto)) {
        lista.push({ x: punto.x, y: punto.y });
      }
    };

    unidad.transiciones.forEach((transicion, i) => {
      const datos = recorrer(transicion, ahora);
      if (i === 0) {
        agregar(recorrido, transicion.origen);
        agregar(recorrido, datos.punto);
        for (const punto of datos.restantes) agregar(pendiente, punto);
      } else {
        for (const punto of transicion.puntos) agregar(pendiente, punto);
      }
    });

    for (const punto of unidad.muestra.caminoActual ?? []) agregar(pendiente, punto);
    return { recorrido, pendiente };
  }

  reloj(ahora: number): string | null {
    if (!this.relojes.length) return null;
    const t = ahora - (this.animando ? RETRASO_REPRODUCCION_MS : 0);
    let a = this.relojes[0];
    for (const b of this.relojes.slice(1)) {
      if (t < b.recibido) {
        const f = Math.max(0, Math.min(1, (t - a.recibido) / (b.recibido - a.recibido)));
        return new Date(a.simulado + (b.simulado - a.simulado) * f).toISOString().slice(0, 19);
      }
      a = b;
    }
    return new Date(a.simulado).toISOString().slice(0, 19);
  }

  enMovimiento(ahora: number): boolean {
    if (!this.animando) return false;
    if (this.pendientes.length > 0) return true;
    for (const unidad of this.unidades.values()) {
      if (unidad.transiciones.some((transicion) => transicion.fin > ahora)) return true;
    }
    return false;
  }

  /** C27: color del semáforo de carga del vehículo. */
  obtenerColorSemaforo(id: string): 'VERDE' | 'AMBAR' | 'ROJO' | 'VACIO' | null {
    const unidad = this.unidades.get(id);
    if (!unidad) return null;

    const stock = unidad.muestra.cargaActualPaquetes ?? 0;
    if (stock === 0) return 'VACIO';

    let capacidadMax = 0;
    if (id.includes('TA')) capacidadMax = 24;
    else if (id.includes('TM')) capacidadMax = 8;
    else if (id.includes('TB')) capacidadMax = 4;
    else return 'VERDE';

    const porcentaje = stock / capacidadMax;
    if (porcentaje >= 0.8) return 'ROJO';
    if (porcentaje >= 0.5) return 'AMBAR';
    return 'VERDE';
  }
}
