import type {
  LoteRutasProgramadas,
  PuntoSimulacion,
  RutaProgramadaVehiculo,
  VehiculoSnapshot,
} from '../../types/api';

type Punto = PuntoSimulacion;

export type Direccion = 'E' | 'O' | 'N' | 'S';

export interface PosicionVisual extends PuntoSimulacion {
  direccion: Direccion;
}

interface RelojMuestra {
  recibido: number;
  servidor: number;
  simulado: number;
}

interface TramoLocal {
  secuencia: number;
  origen: Punto;
  destino: Punto;
  inicio: number;
  fin: number;
  velocidadKmh: number;
  distanciaKm: number;
}

interface RutaLocal {
  revision: number;
  activa: boolean;
  posicionActual: Punto;
  tramos: TramoLocal[];
}

const EPS = 1e-7;
const MAX_MUESTRAS_RELOJ = 24;
/** Una corrección mayor (en tiempo simulado) no es ajuste fino: se acepta el salto. */
const MAX_ESPERA_RELOJ_MS = 10 * 60_000;
/** Latencia visual intencional: un solo margen para todas las rutas. */
export const RETRASO_VISUAL_MS = 0;

function tiempoSimulado(valor: string): number {
  // LocalDateTime de Java no incluye zona; se trata como eje temporal local.
  const normalizado = valor.length === 16 ? `${valor}:00` : valor;
  const ms = Date.parse(`${normalizado.replace(/Z$/, '')}Z`);
  return Number.isFinite(ms) ? ms : NaN;
}

function mismoPunto(a: Punto, b: Punto): boolean {
  return Math.abs(a.x - b.x) < EPS && Math.abs(a.y - b.y) < EPS;
}

/** Los tramos son ortogonales: basta comparar el eje que cambia. */
function rumbo({ origen, destino }: TramoLocal): Direccion {
  const dx = destino.x - origen.x, dy = destino.y - origen.y;
  return Math.abs(dx) >= Math.abs(dy) ? (dx > 0 ? 'E' : 'O') : dy > 0 ? 'N' : 'S';
}

function interpolarTramo(tramo: TramoLocal, instante: number): Punto {
  const progreso = Math.max(0, Math.min(1, (instante - tramo.inicio) / (tramo.fin - tramo.inicio)));
  return {
    x: tramo.origen.x + (tramo.destino.x - tramo.origen.x) * progreso,
    y: tramo.origen.y + (tramo.destino.y - tramo.origen.y) * progreso,
  };
}

function normalizarRuta(ruta: RutaProgramadaVehiculo): RutaLocal | null {
  if (!ruta?.idVehiculo || !Number.isFinite(ruta.revisionRuta)
      || ruta.revisionRuta < 1 || !ruta.posicionActual
      || !Number.isFinite(ruta.posicionActual.x)
      || !Number.isFinite(ruta.posicionActual.y)) return null;

  const tramos: TramoLocal[] = [];
  for (const tramo of [...(ruta.tramos ?? [])].sort((a, b) => a.secuencia - b.secuencia)) {
    if (!Number.isFinite(tramo.secuencia)
        || !Number.isFinite(tramo.origen?.x) || !Number.isFinite(tramo.origen?.y)
        || !Number.isFinite(tramo.destino?.x) || !Number.isFinite(tramo.destino?.y)
        || !Number.isFinite(tramo.velocidadKmh) || tramo.velocidadKmh <= 0
        || !Number.isFinite(tramo.distanciaKm) || tramo.distanciaKm <= 0) continue;

    const inicio = tiempoSimulado(tramo.inicioSimulado);
    const fin = tiempoSimulado(tramo.finSimulado);
    if (!Number.isFinite(inicio) || !Number.isFinite(fin) || fin <= inicio) continue;

    const dx = Math.abs(tramo.destino.x - tramo.origen.x);
    const dy = Math.abs(tramo.destino.y - tramo.origen.y);
    // Los tramos de la retícula deben ser rectos; jamás se completa una diagonal.
    if ((dx < EPS && dy < EPS) || (dx >= EPS && dy >= EPS)) continue;

    tramos.push({
      secuencia: tramo.secuencia,
      origen: { x: tramo.origen.x, y: tramo.origen.y },
      destino: { x: tramo.destino.x, y: tramo.destino.y },
      inicio,
      fin,
      velocidadKmh: tramo.velocidadKmh,
      distanciaKm: tramo.distanciaKm,
    });
  }

  return {
    revision: ruta.revisionRuta,
    activa: Boolean(ruta.activa && tramos.length > 0),
    posicionActual: { x: ruta.posicionActual.x, y: ruta.posicionActual.y },
    tramos,
  };
}

/**
 * Reproductor determinista: Java envía rutas con horas de inicio/fin y el
 * navegador evalúa la posición en cada frame. No necesita recibir coordenadas
 * parciales durante el desplazamiento.
 */
export class AnimadorVehiculos {
  private unidades = new Map<string, VehiculoSnapshot>();
  private rutas = new Map<string, RutaLocal>();
  /** Último rumbo de cada unidad: lo conserva mientras está detenida. */
  private direcciones = new Map<string, Direccion>();
  private corrida: number | null = null;
  private recibido: number | null = null;
  private relojes: RelojMuestra[] = [];
  private desfaseServidorMs: number | null = null;
  private factorTemporalEstimado = 1.0;
  private animando = false;
  /** Último instante simulado que se mostró. */
  private ultimoVisual: number | null = null;

  actualizar(
    vehiculos: VehiculoSnapshot[],
    corrida: number | null,
    ahora: number,
    animar: boolean,
    reloj?: string | null,
    forzarResincronizacion = false,
    instanteServidorEpochMs?: number,
    instanteClienteRecepcionMs?: number,
  ): number {
    const nuevaCorrida = this.corrida != null && corrida !== this.corrida;
    if (nuevaCorrida) {
      this.unidades.clear();
      this.rutas.clear();
      this.direcciones.clear();
      this.relojes = [];
      this.ultimoVisual = null;
      this.desfaseServidorMs = null;
      this.factorTemporalEstimado = 1.0;
      this.recibido = null;
    }
    this.corrida = corrida;

    if (Number.isFinite(instanteServidorEpochMs)) {
      const recibidoCliente = Number.isFinite(instanteClienteRecepcionMs)
        ? instanteClienteRecepcionMs!
        : ahora;
      const desfase = recibidoCliente - instanteServidorEpochMs!;
      this.desfaseServidorMs = this.desfaseServidorMs == null
        ? desfase
        : this.desfaseServidorMs * 0.85 + desfase * 0.15;
    }

    const instanteCalculado = Number.isFinite(instanteServidorEpochMs)
      ? instanteServidorEpochMs! + (this.desfaseServidorMs ?? (ahora - instanteServidorEpochMs!))
      : ahora;
    const instanteMuestra = this.recibido == null
      ? instanteCalculado
      : Math.max(this.recibido, instanteCalculado);

    if (reloj) this.agregarMuestraReloj(reloj, instanteMuestra, instanteServidorEpochMs);

    const actuales = new Set<string>();
    for (const vehiculo of vehiculos) {
      actuales.add(vehiculo.idVehiculo);
      this.unidades.set(vehiculo.idVehiculo, vehiculo);
      // Sin ruta activa la unidad está detenida y vale donde la ubica el servidor:
      // por ejemplo, en el almacén central después del traslado de una avería.
      const ruta = this.rutas.get(vehiculo.idVehiculo);
      if (ruta && !ruta.activa) {
        ruta.posicionActual = {
          x: vehiculo.xVisual ?? vehiculo.x,
          y: vehiculo.yVisual ?? vehiculo.y,
        };
      }
    }
    for (const id of this.unidades.keys()) {
      if (!actuales.has(id)) {
        this.unidades.delete(id);
        this.rutas.delete(id);
      }
    }

    // Una resincronización de red no elimina rutas: el SSE vuelve a entregar
    // la revisión vigente desde su caché. Solo un cambio de corrida las borra.
    if (forzarResincronizacion) this.recibido = null;
    this.recibido = instanteMuestra;
    this.animando = animar;
    return instanteMuestra;
  }

  actualizarRutasProgramadas(lote: LoteRutasProgramadas, recibido: number): void {
    if (!lote || !Number.isFinite(lote.idSimulacion) || !Array.isArray(lote.rutas)) return;
    if (this.corrida == null) this.corrida = lote.idSimulacion;
    if (lote.idSimulacion !== this.corrida) return;

    if (Number.isFinite(lote.factorTemporal) && lote.factorTemporal > 0) {
      this.factorTemporalEstimado = lote.factorTemporal;
    }
    if (Number.isFinite(lote.instanteServidorEpochMs) && lote.relojSimulado) {
      const desfaseNuevo = recibido - lote.instanteServidorEpochMs;
      this.desfaseServidorMs = this.desfaseServidorMs == null
        ? desfaseNuevo
        : this.desfaseServidorMs * 0.85 + desfaseNuevo * 0.15;
      this.agregarMuestraReloj(
        lote.relojSimulado,
        recibido,
        lote.instanteServidorEpochMs,
      );
    }

    for (const rutaRecibida of lote.rutas) {
      const ruta = normalizarRuta(rutaRecibida);
      if (!ruta) continue;
      const anterior = this.rutas.get(rutaRecibida.idVehiculo);
      if (anterior && ruta.revision <= anterior.revision) continue;
      this.rutas.set(rutaRecibida.idVehiculo, ruta);
    }
  }

  private agregarMuestraReloj(reloj: string, recibido: number, servidor?: number): void {
    const simulado = tiempoSimulado(reloj);
    if (!Number.isFinite(simulado)) return;
    const servidorMs = Number.isFinite(servidor) ? servidor! : Date.now();
    const ultima = this.relojes[this.relojes.length - 1];

    if (ultima && simulado < ultima.simulado) return;
    if (ultima && simulado === ultima.simulado) {
      // Actualiza la referencia de pared sin alterar un reloj simulado pausado.
      ultima.recibido = recibido;
      ultima.servidor = servidorMs;
      return;
    }

    this.relojes.push({ recibido, servidor: servidorMs, simulado });
    while (this.relojes.length > MAX_MUESTRAS_RELOJ) this.relojes.shift();
  }

  /**
   * Instante simulado de este frame. La estimación se adelanta un poco entre dos
   * muestras; al corregirla, el reloj y las unidades esperan en vez de retroceder.
   */
  private tiempoSimuladoActual(ahora: number): number | null {
    const estimado = this.estimarTiempoSimulado(ahora);
    const previo = this.ultimoVisual;
    if (this.animando && estimado != null && previo != null
        && estimado < previo && previo - estimado < MAX_ESPERA_RELOJ_MS) return previo;
    this.ultimoVisual = estimado;
    return estimado;
  }

  /** Tiempo simulado estimado en este frame, calibrado con las marcas SSE. */
  private estimarTiempoSimulado(ahora: number): number | null {
    if (this.relojes.length === 0) return null;
    const ultimo = this.relojes[this.relojes.length - 1];
    if (!this.animando) return ultimo.simulado;

    const desfase = this.desfaseServidorMs ?? (ultimo.recibido - ultimo.servidor);
    const servidorAhora = ahora - desfase - RETRASO_VISUAL_MS;
    if (this.relojes.length < 2) {
      return ultimo.simulado + (servidorAhora - ultimo.servidor) * this.factorTemporalEstimado;
    }

    const primero = this.relojes[0];
    if (servidorAhora <= primero.servidor) {
      const segundo = this.relojes[1];
      const deltaServidor = segundo.servidor - primero.servidor;
      const deltaSimulado = segundo.simulado - primero.simulado;
      if (deltaServidor <= 0 || deltaSimulado < 0) return primero.simulado;
      return primero.simulado + (servidorAhora - primero.servidor) * deltaSimulado / deltaServidor;
    }

    for (let i = 1; i < this.relojes.length; i++) {
      const a = this.relojes[i - 1];
      const b = this.relojes[i];
      if (servidorAhora <= b.servidor) {
        const deltaServidor = b.servidor - a.servidor;
        if (deltaServidor <= 0) return b.simulado;
        const progreso = Math.max(0, Math.min(1, (servidorAhora - a.servidor) / deltaServidor));
        return a.simulado + (b.simulado - a.simulado) * progreso;
      }
    }

    const anterior = this.relojes[this.relojes.length - 2];
    const deltaServidor = ultimo.servidor - anterior.servidor;
    const deltaSimulado = ultimo.simulado - anterior.simulado;
    if (deltaServidor <= 0 || deltaSimulado < 0) return ultimo.simulado;
    return ultimo.simulado + (servidorAhora - ultimo.servidor) * deltaSimulado / deltaServidor;
  }

  private evaluarRuta(ruta: RutaLocal, ahora: number): {
    punto: Punto;
    indiceTramo: number;
  } {
    if (!ruta.activa || ruta.tramos.length === 0) {
      return { punto: ruta.posicionActual, indiceTramo: -1 };
    }
    const tiempo = this.tiempoSimuladoActual(ahora);
    if (tiempo == null) return { punto: ruta.posicionActual, indiceTramo: 0 };

    let ultimoDestino = ruta.posicionActual;
    for (let i = 0; i < ruta.tramos.length; i++) {
      const tramo = ruta.tramos[i];
      if (tiempo < tramo.inicio) {
        return { punto: ultimoDestino, indiceTramo: i };
      }
      if (tiempo <= tramo.fin) {
        return { punto: interpolarTramo(tramo, tiempo), indiceTramo: i };
      }
      ultimoDestino = tramo.destino;
    }
    return { punto: ultimoDestino, indiceTramo: ruta.tramos.length };
  }

  /**
   * Posición de la orden programada y hacia dónde mira la unidad: el tramo que
   * recorre, el que está por empezar o, si ya llegó, el último. Null indica que
   * debe usarse el snapshot.
   */
  posicion(id: string, ahora: number): PosicionVisual | null {
    const ruta = this.rutas.get(id);
    if (!ruta) return null;
    const { punto, indiceTramo } = this.evaluarRuta(ruta, ahora);
    const tramo = ruta.tramos[Math.min(indiceTramo, ruta.tramos.length - 1)];
    if (tramo) this.direcciones.set(id, rumbo(tramo));
    return { x: punto.x, y: punto.y, direccion: this.direcciones.get(id) ?? 'E' };
  }

  /** Ruta restante para dibujarla delante del vehículo, incluyendo los giros. */
  camino(id: string, ahora: number): { recorrido: Punto[]; pendiente: Punto[] } {
    const ruta = this.rutas.get(id);
    if (!ruta) {
      const unidad = this.unidades.get(id);
      if (!unidad || !Array.isArray(unidad.caminoActual)) return { recorrido: [], pendiente: [] };
      const pendiente: Punto[] = [
        { x: Number.isFinite(unidad.xVisual) ? unidad.xVisual! : unidad.x, y: Number.isFinite(unidad.yVisual) ? unidad.yVisual! : unidad.y },
      ];
      for (const punto of unidad.caminoActual.slice(0, 512)) {
        if (!mismoPunto(pendiente[pendiente.length - 1], punto)) pendiente.push({ ...punto });
      }
      return { recorrido: [], pendiente };
    }
    if (!ruta.activa || ruta.tramos.length === 0) return { recorrido: [], pendiente: [] };

    const evaluacion = this.evaluarRuta(ruta, ahora);
    const pendiente: Punto[] = [evaluacion.punto];
    for (let i = Math.max(0, evaluacion.indiceTramo); i < ruta.tramos.length; i++) {
      const destino = ruta.tramos[i].destino;
      if (!mismoPunto(pendiente[pendiente.length - 1], destino)) pendiente.push(destino);
    }
    return { recorrido: [], pendiente };
  }

  reloj(ahora: number): string | null {
    const tiempo = this.tiempoSimuladoActual(ahora);
    if (tiempo == null) return null;
    return new Date(tiempo).toISOString().slice(0, 19);
  }

  enMovimiento(ahora: number): boolean {
    if (!this.animando) return false;
    const tiempo = this.tiempoSimuladoActual(ahora);
    if (tiempo == null) return false;
    for (const ruta of this.rutas.values()) {
      if (!ruta.activa) continue;
      if (ruta.tramos.some((tramo) => tiempo >= tramo.inicio && tiempo < tramo.fin)) return true;
    }
    return false;
  }

  /** C27: color del semáforo de carga del vehículo. */
  obtenerColorSemaforo(id: string): 'VERDE' | 'AMBAR' | 'ROJO' | 'VACIO' | null {
    const unidad = this.unidades.get(id);
    if (!unidad) return null;

    const stock = unidad.cargaActualPaquetes ?? 0;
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

  /** Útil para verificar si el mapa dispone de un plan autoritativo para el vehículo. */
  tieneRutaProgramada(id: string): boolean {
    return this.rutas.has(id);
  }

  /** El navegador se oculta o se pausa: el siguiente snapshot recalibra el reloj. */
  reiniciarRelojVisual(): void {
    // La ruta se conserva. El tiempo simulado decidirá el punto al volver a dibujar.
  }
}
