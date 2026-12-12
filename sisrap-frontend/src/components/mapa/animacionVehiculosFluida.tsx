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
  servidor: number;
  simulado: number;
}

const EPS = 1e-6;
const RETRASO_REPRODUCCION_MS = 1_000;
const MAX_MUESTRAS_RELOJ = 24;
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

/**
 * Reconstruye un recorrido ortogonal desde dos snapshots. Primero usa los
 * pasos visuales secuenciados; si el DTO no los incluye, recorre la ruta que
 * ya estaba asignada al vehículo para recuperar los nodos intermedios.
 */
function trayecto(previo: VehiculoSnapshot, actual: VehiculoSnapshot): Punto[] | null {
  const origen = posicion(previo);
  const destino = posicion(actual);
  const nodoFinal: Punto = { x: actual.x, y: actual.y };
  const puntos: Punto[] = [origen];
  const agregar = (p: Punto) => {
    if (!igual(puntos[puntos.length - 1], p)) puntos.push({ x: p.x, y: p.y });
  };

  let rutaReconstruida = false;
  if (actual.secuenciaMovimiento != null && previo.secuenciaMovimiento != null) {
    if (actual.secuenciaMovimiento < previo.secuenciaMovimiento) return null;

    const pasos = (actual.movimientosRecientes ?? [])
      .filter((p) => p.secuencia > previo.secuenciaMovimiento!)
      .sort((a, b) => a.secuencia - b.secuencia);

    let siguiente = previo.secuenciaMovimiento + 1;
    let pasosContiguos = pasos.length > 0;
    for (const paso of pasos) {
      if (paso.secuencia !== siguiente++) {
        pasosContiguos = false;
        break;
      }
    }

    if (pasosContiguos && siguiente - 1 === actual.secuenciaMovimiento) {
      for (const paso of pasos) agregar({ x: paso.x, y: paso.y });
      rutaReconstruida = true;
    }
  }

  // El backend conserva la ruta pendiente en caminoActual. Es un respaldo
  // importante para los snapshots cuando el lote de eventos llega después
  // de la posición operativa o el DTO no incluye movimientosRecientes.
  if (!rutaReconstruida) {
    const rutaAnterior = (previo.caminoActual ?? []).slice(0, 512);
    const indiceDestino = rutaAnterior.findIndex((p) => igual(p, nodoFinal));
    if (indiceDestino >= 0) {
      for (const nodo of rutaAnterior.slice(0, indiceDestino + 1)) agregar(nodo);
      rutaReconstruida = true;
    }
  }

  // Para el avance parcial dentro de un único segmento, no hace falta una
  // ruta de nodos intermedios; basta interpolar entre las dos posiciones.
  if (!rutaReconstruida) {
    const dx = Math.abs(destino.x - origen.x);
    const dy = Math.abs(destino.y - origen.y);
    if ((dx < EPS || dy < EPS) && dx + dy <= 1 + EPS) {
      agregar(destino);
      rutaReconstruida = true;
    }
  }

  if (!rutaReconstruida) return null;
  agregar(nodoFinal);
  agregar(destino);

  // No permitir que una ruta inválida introduzca diagonales ni atraviese más
  // de una celda de 1 km por segmento.
  for (let i = 1; i < puntos.length; i++) {
    const a = puntos[i - 1], b = puntos[i];
    const dx = Math.abs(a.x - b.x);
    const dy = Math.abs(a.y - b.y);
    if (dx > EPS && dy > EPS) return null;
    if (dx + dy > 1 + EPS) return null;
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
  /** Cola indexada por vehículo y secuencia; nunca se descartan tramos pendientes. */
  private pendientes = new Map<string, Map<number, MovimientoVehiculo>>();
  private desfaseServidorMs: number | null = null;
  private animando = false;

  actualizar(
    vehiculos: VehiculoSnapshot[],
    corrida: number | null,
    ahora: number,
    animar: boolean,
    reloj?: string | null,
    forzarResincronizacion = false,
    instanteServidorEpochMs?: number,
  ) {
    if (Number.isFinite(instanteServidorEpochMs)) {
      const desfaseNuevo = ahora - instanteServidorEpochMs!;
      this.desfaseServidorMs = this.desfaseServidorMs == null
        ? desfaseNuevo
        : this.desfaseServidorMs * 0.85 + desfaseNuevo * 0.15;
    }
    const reiniciar = forzarResincronizacion
      || corrida !== this.corrida
      || this.recibido == null
      || ahora < this.recibido
      || animar !== this.animando;

    if (reiniciar || !animar) {
      this.unidades.clear();
      this.relojes = [];
      this.pendientes.clear();
    }

    const anterior = this.recibido ?? ahora;
    if (animar && reloj) this.agregarMuestraReloj(reloj, ahora, instanteServidorEpochMs);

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

      // La muestra operativa marca que se han alcanzado nuevos nodos. Para
      // que el vehículo no espere a que el cursor SSE termine de recuperar los
      // eventos, se reconstruye el recorrido con caminoActual. Los eventos
      // tardíos de esas mismas secuencias se descartan después para no duplicar.
      if (secuenciaSnapshot > previo.secuencia) {
        const camino = trayecto(previo.muestra, actual);
        if (camino && camino.length >= 2) {
          const inicio = anterior + RETRASO_REPRODUCCION_MS;
          let fin = ahora + RETRASO_REPRODUCCION_MS;
          const ultima = previo.transiciones[previo.transiciones.length - 1];
          let inicioAjustado = inicio;
          if (ultima && inicioAjustado < ultima.fin) {
            const ajuste = ultima.fin - inicioAjustado;
            inicioAjustado += ajuste;
            fin += ajuste;
          }
          previo.transiciones.push(crear(camino, inicioAjustado, Math.max(inicioAjustado + 20, fin)));
          previo.secuencia = secuenciaSnapshot;
          this.limitarTransiciones(previo);

          // El snapshot ya sustituyó visualmente estos pasos. Eliminar
          // eventos pendientes hasta la secuencia evita acumular duplicados.
          const cola = this.pendientes.get(actual.idVehiculo);
          if (cola) {
            for (const secuencia of cola.keys()) {
              if (secuencia <= secuenciaSnapshot) cola.delete(secuencia);
            }
            if (cola.size === 0) this.pendientes.delete(actual.idVehiculo);
          }
        }
        // Si no se pudo reconstruir con seguridad, se conserva la trayectoria
        // anterior: nunca se reemplaza por la coordenada nueva de forma instantánea.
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
      const unidad = this.unidades.get(movimiento.idVehiculo);
      if (unidad && movimiento.secuencia <= unidad.secuencia) continue;
      let porSecuencia = this.pendientes.get(movimiento.idVehiculo);
      if (!porSecuencia) {
        porSecuencia = new Map<number, MovimientoVehiculo>();
        this.pendientes.set(movimiento.idVehiculo, porSecuencia);
      }
      if (!porSecuencia.has(movimiento.secuencia)) porSecuencia.set(movimiento.secuencia, movimiento);
    }
    this.procesarPendientes(ahora);
  }

  private agregarMuestraReloj(reloj: string, recibido: number, servidor?: number) {
    const simulado = tiempoSimulado(reloj);
    if (!Number.isFinite(simulado)) return;
    const ultima = this.relojes[this.relojes.length - 1];
    if (ultima && simulado < ultima.simulado) return;
    if (ultima && simulado === ultima.simulado) return;
    this.relojes.push({ recibido, servidor: Number.isFinite(servidor) ? servidor! : Date.now(), simulado });
    while (this.relojes.length > MAX_MUESTRAS_RELOJ) this.relojes.shift();
  }

  /** Convierte el tiempo simulado a la línea temporal común del servidor. */
  private simuladoAReal(simulado: number): number | null {
    if (this.relojes.length < 2) return null;

    let servidorObjetivo: number | null = null;
    for (let i = 1; i < this.relojes.length; i++) {
      const a = this.relojes[i - 1], b = this.relojes[i];
      const deltaSimulado = b.simulado - a.simulado;
      if (deltaSimulado <= 0) continue;
      if (simulado >= a.simulado && simulado <= b.simulado) {
        const proporcion = (simulado - a.simulado) / deltaSimulado;
        servidorObjetivo = a.servidor + proporcion * (b.servidor - a.servidor);
        break;
      }
    }

    if (servidorObjetivo == null) {
      const ultimo = this.relojes[this.relojes.length - 1];
      for (let i = this.relojes.length - 1; i > 0; i--) {
        const a = this.relojes[i - 1], b = this.relojes[i];
        const deltaSimulado = b.simulado - a.simulado;
        const deltaServidor = b.servidor - a.servidor;
        if (deltaSimulado > 0 && deltaServidor > 0 && simulado > ultimo.simulado) {
          servidorObjetivo = ultimo.servidor
            + (simulado - ultimo.simulado) * deltaServidor / deltaSimulado;
          break;
        }
      }
    }

    if (servidorObjetivo == null) {
      const primero = this.relojes[0];
      for (let i = 1; i < this.relojes.length; i++) {
        const b = this.relojes[i];
        const deltaSimulado = b.simulado - primero.simulado;
        const deltaServidor = b.servidor - primero.servidor;
        if (deltaSimulado > 0 && deltaServidor > 0 && simulado < primero.simulado) {
          servidorObjetivo = primero.servidor
            + (simulado - primero.simulado) * deltaServidor / deltaSimulado;
          break;
        }
      }
    }

    if (servidorObjetivo == null) return null;
    if (this.desfaseServidorMs != null) return servidorObjetivo + this.desfaseServidorMs;

    // Respaldo cuando todavía no se ha recibido la referencia del servidor.
    const primero = this.relojes[0];
    const ultimo = this.relojes[this.relojes.length - 1];
    const escala = (ultimo.recibido - primero.recibido) / (ultimo.servidor - primero.servidor);
    return primero.recibido + (servidorObjetivo - primero.servidor) * (Number.isFinite(escala) ? escala : 1);
  }

  private procesarPendientes(ahora: number) {
    if (this.pendientes.size === 0) return;

    for (const [idVehiculo, porSecuencia] of this.pendientes) {
      const unidad = this.unidades.get(idVehiculo);
      if (!unidad) continue;

      while (true) {
        const siguiente = unidad.secuencia + 1;
        const movimiento = porSecuencia.get(siguiente);
        if (!movimiento) break;

        const inicioSimulado = tiempoSimulado(movimiento.inicioSimulado);
        const finSimulado = tiempoSimulado(movimiento.finSimulado);
        const inicioCalculado = this.simuladoAReal(inicioSimulado);
        const finCalculado = this.simuladoAReal(finSimulado);
        if (inicioCalculado == null || finCalculado == null) break;

        const origen = movimiento.origen;
        const destino = movimiento.destino;
        const distancia = Math.abs(destino.x - origen.x) + Math.abs(destino.y - origen.y);
        const ortogonal = Math.abs(destino.x - origen.x) < EPS
          || Math.abs(destino.y - origen.y) < EPS;
        if (!ortogonal || distancia > 1 + EPS || distancia < EPS) {
          // No se inventa una conexión si el evento recibido no representa
          // un paso ortogonal válido de la retícula.
          unidad.secuencia = movimiento.secuencia;
          porSecuencia.delete(movimiento.secuencia);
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
        // Si el navegador recibió el evento tarde, lo reproduce desde el
        // siguiente instante disponible, conservando el paso intermedio.
        if (inicio < ahora) {
          const ajuste = ahora - inicio;
          inicio += ajuste;
          fin += ajuste;
        }

        unidad.transiciones.push(crear([origen, destino], inicio, fin));
        unidad.secuencia = movimiento.secuencia;
        porSecuencia.delete(movimiento.secuencia);
        this.limitarTransiciones(unidad);
      }

      // Los eventos con secuencia futura permanecen en la cola hasta que
      // llegue el tramo intermedio. No se descartan por tamaño ni antigüedad.
      if (porSecuencia.size === 0) this.pendientes.delete(idVehiculo);
    }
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
    if (this.desfaseServidorMs != null && this.relojes.length >= 2) {
      const servidorAhora = ahora - this.desfaseServidorMs
        - (this.animando ? RETRASO_REPRODUCCION_MS : 0);
      let a = this.relojes[0];
      for (let i = 1; i < this.relojes.length; i++) {
        const b = this.relojes[i];
        if (servidorAhora <= b.servidor) {
          const f = b.servidor > a.servidor
            ? Math.max(0, Math.min(1, (servidorAhora - a.servidor) / (b.servidor - a.servidor)))
            : 1;
          return new Date(a.simulado + (b.simulado - a.simulado) * f).toISOString().slice(0, 19);
        }
        a = b;
      }
      const ultimo = this.relojes[this.relojes.length - 1];
      if (this.relojes.length >= 2) {
        const anterior = this.relojes[this.relojes.length - 2];
        const deltaServidor = ultimo.servidor - anterior.servidor;
        const deltaSimulado = ultimo.simulado - anterior.simulado;
        if (deltaServidor > 0) {
          const f = (servidorAhora - ultimo.servidor) / deltaServidor;
          return new Date(ultimo.simulado + f * deltaSimulado).toISOString().slice(0, 19);
        }
      }
      return new Date(ultimo.simulado).toISOString().slice(0, 19);
    }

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

  /**
   * Indica si esta unidad tiene un tramo confirmado en reproducción o en cola.
   * Cuando existe, su trayectoria A→A'→B es la fuente visual prioritaria;
   * los snapshots solo rellenan el tramo parcial que todavía no ha terminado.
   */
  enTransicion(id: string, ahora: number): boolean {
    const unidad = this.unidades.get(id);
    if (!unidad || !this.animando) return false;
    this.podar(unidad, ahora);
    return unidad.transiciones.some((transicion) =>
      transicion.distancia > EPS
      && transicion.duracion > 0
      && transicion.fin > ahora
    );
  }

  enMovimiento(ahora: number): boolean {
    if (!this.animando) return false;
    // Los eventos pendientes pueden estar esperando el siguiente snapshot
    // (reloj) o un número de secuencia anterior. En ese estado no hay nada que
    // interpolar: el siguiente evento/snapshot vuelve a despertar el canvas.
    // Mantener requestAnimationFrame activo aquí consumía CPU incluso con la
    // flota detenida y se agravaba cuando crecía la cola.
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
