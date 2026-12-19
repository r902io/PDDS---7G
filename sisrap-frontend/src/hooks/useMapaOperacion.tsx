import { useRangosSemaforo, clasificarVehiculo, COLOR_SEMAFORO, type RangosSemaforo } from '../estado/SemaforoVehiculos';
import { useCallback, useEffect, useMemo, useRef, useState, type PointerEvent as EventoPuntero } from 'react';
import type { AlmacenOperativo, BloqueoRespuesta, LoteRutasProgramadas, PedidoOperativo, PuntoSimulacion, VehiculoSnapshot } from '../types/api';
import { dibujarForma, BORDE } from '../components/iconos/formas';
import { distanciaSegmento, type Proyeccion } from '../components/mapa/geometria';
import { useFlujoVisual } from '../estado/SimulacionContext';
import { AnimadorVehiculos, RETRASO_VISUAL_MS } from '../components/mapa/animacionVehiculosFluida';
import {
  colorDeVehiculo,
  estaAveriado,
  estaEnMantenimiento,
  obtenerFormaAveria,
  tipoDesdeCodigo,
} from '../utilitarios/vehiculos';
import { obtenerColorSemaforoAlmacen, obtenerColorHexAlmacen } from '../utilitarios/almacenes';
import type { RutaDestacada } from '../utilitarios/envios';

export interface Dimensiones {
  anchoKm: number;
  altoKm: number;
}

export type Objetivo =
    | { tipo: 'vehiculo'; id: string }
    | { tipo: 'nodo'; x: number; y: number; ids: string[]; idAlmacen: string | null }
    | { tipo: 'almacen'; id: string }
    | { tipo: 'pedido'; id: number };

export type Seleccion =
    | { tipo: 'vehiculo'; id: string }
    | { tipo: 'nodo'; x: number; y: number; ids?: string[] }
    | { tipo: 'almacen'; id: string }
    | { tipo: 'pedido'; id: number }
    | null;

export interface EstadoHover {
  objetivo: Objetivo;
  px: number;
  py: number;
}

interface Opciones {
  dimensiones: Dimensiones;
  almacenes: AlmacenOperativo[];
  vehiculos: VehiculoSnapshot[];
  corridaId: number | null;
  pedidos: PedidoOperativo[];
  bloqueos: BloqueoRespuesta[];
  seleccion: Seleccion;
  alSeleccionar: (s: Seleccion) => void;
  atenuado: boolean;
  animar: boolean;
  rutasDestacadas: RutaDestacada[];
  modoCapturaCoordenada?: boolean;
  alCapturarCoordenada?: (punto: PuntoSimulacion) => void;
}

const MARGEN = 34;
const GROSOR_RUTA = 2.4;
const RADIO_MARCA = 8.0;
const RADIO_INTERACCION = 15;
const ZOOM_MINIMO = 1;
export const ZOOM_MAXIMO = 8;
const PASO_ZOOM_RUEDA = 1.15;
const PASO_ZOOM_BOTON = 1.3;

interface Grupo {
  x: number;
  y: number;
  ids: string[];
  idAlmacen: string | null;
}

interface RutaPersistida {
  puntos: PuntoSimulacion[];
  esperando: boolean;
  puntosAnteriores?: PuntoSimulacion[];
  transicionInicio?: number;
}

const DURACION_CAMBIO_RUTA_MS = 320;
// Dibujar a 60 Hz; el trabajo por cuadro se mantiene acotado para que la
// cantidad de vehículos no bloquee el hilo principal.
const INTERVALO_DIBUJO_MS = 1_000 / 60;
// El flujo puede llegar en ráfagas (por carga del servidor o recuperación SSE).
// Usa exactamente el mismo búfer que el reproductor de movimientos confirmados.
const RETRASO_INTERPOLACION_SNAPSHOT_MS = RETRASO_VISUAL_MS;
const EPSILON_POSICION_VISUAL = 1e-5;
// Se toleran intervalos variables entre snapshots sin convertirlos en saltos.
const MAX_INTERVALO_INTERPOLACION_MS = 10_000;
const MAX_MUESTRAS_VISUALES = 12;

interface MuestraVisualVehiculo {
  instante: number;
  x: number;
  y: number;
  nodoX: number;
  nodoY: number;
  caminoActual: PuntoSimulacion[];
  estado: string;
}

function rutaEntreMuestras(
    anterior: MuestraVisualVehiculo,
    siguiente: MuestraVisualVehiculo,
): PuntoSimulacion[] | null {
  const origen = { x: anterior.x, y: anterior.y };
  const destino = { x: siguiente.x, y: siguiente.y };
  const dx = Math.abs(destino.x - origen.x);
  const dy = Math.abs(destino.y - origen.y);

  if (dx <= EPSILON_POSICION_VISUAL && dy <= EPSILON_POSICION_VISUAL) {
    return [origen, destino];
  }
  if (dx <= EPSILON_POSICION_VISUAL || dy <= EPSILON_POSICION_VISUAL) {
    return [origen, destino];
  }

  // Si el vehículo cruzó una esquina entre dos snapshots, reconstruimos el
  // recorrido con los nodos de la ruta que ya tenía asignada. Así evitamos
  // descartar el movimiento o dibujar una diagonal imposible.
  const destinoLogico = { x: siguiente.nodoX, y: siguiente.nodoY };
  const indice = anterior.caminoActual.findIndex((p) =>
    Math.abs(p.x - destinoLogico.x) < EPSILON_POSICION_VISUAL
    && Math.abs(p.y - destinoLogico.y) < EPSILON_POSICION_VISUAL
  );
  if (indice < 0) return null;

  const ruta = [origen, ...anterior.caminoActual.slice(0, indice + 1), destino]
    .filter((p, i, todos) => i === 0
      || Math.abs(p.x - todos[i - 1].x) + Math.abs(p.y - todos[i - 1].y) > EPSILON_POSICION_VISUAL);

  for (let i = 1; i < ruta.length; i++) {
    const sx = Math.abs(ruta[i].x - ruta[i - 1].x);
    const sy = Math.abs(ruta[i].y - ruta[i - 1].y);
    if (sx > EPSILON_POSICION_VISUAL && sy > EPSILON_POSICION_VISUAL) return null;
    if (sx + sy > 1 + EPSILON_POSICION_VISUAL) return null;
  }
  return ruta;
}

function puntoEnRuta(ruta: PuntoSimulacion[], progreso: number): PuntoSimulacion {
  if (ruta.length < 2) return ruta[0] ?? { x: 0, y: 0 };
  const longitudes = [0];
  for (let i = 1; i < ruta.length; i++) {
    const a = ruta[i - 1], b = ruta[i];
    longitudes.push(longitudes[i - 1] + Math.abs(b.x - a.x) + Math.abs(b.y - a.y));
  }

  const distanciaTotal = longitudes[longitudes.length - 1];
  if (distanciaTotal <= EPSILON_POSICION_VISUAL) return ruta[ruta.length - 1];
  const objetivo = Math.max(0, Math.min(1, progreso)) * distanciaTotal;

  for (let i = 1; i < ruta.length; i++) {
    if (objetivo > longitudes[i] + EPSILON_POSICION_VISUAL) continue;
    const a = ruta[i - 1], b = ruta[i];
    const tramo = longitudes[i] - longitudes[i - 1];
    const fraccion = tramo > 0 ? (objetivo - longitudes[i - 1]) / tramo : 1;
    return {
      x: a.x + (b.x - a.x) * fraccion,
      y: a.y + (b.y - a.y) * fraccion,
    };
  }
  return ruta[ruta.length - 1];
}

function interpolarMuestrasVisuales(
    muestras: MuestraVisualVehiculo[] | undefined,
    ahora: number,
): PuntoSimulacion | null {
  if (!muestras || muestras.length === 0) return null;
  const primera = muestras[0];
  const ultima = muestras[muestras.length - 1];
  if (muestras.length === 1) return { x: primera.x, y: primera.y };

  // El cursor visual nunca se adelanta a los datos recibidos. Al iniciar la
  // corrida se mantiene el primer punto hasta que el búfer tenga muestras
  // suficientes; así se evita el salto inicial al llegar la segunda muestra.
  const instanteObjetivo = ahora - RETRASO_INTERPOLACION_SNAPSHOT_MS;
  if (instanteObjetivo <= primera.instante) {
    return { x: primera.x, y: primera.y };
  }
  if (instanteObjetivo >= ultima.instante) {
    return { x: ultima.x, y: ultima.y };
  }

  for (let i = 1; i < muestras.length; i++) {
    const anterior = muestras[i - 1];
    const siguiente = muestras[i];
    if (instanteObjetivo < anterior.instante || instanteObjetivo > siguiente.instante) continue;

    const duracion = siguiente.instante - anterior.instante;
    if (duracion <= 0) return { x: anterior.x, y: anterior.y };
    if (duracion > MAX_INTERVALO_INTERPOLACION_MS) {
      // Durante un silencio prolongado se conserva la última posición segura;
      // no se teletransporta el vehículo a la nueva coordenada del snapshot.
      return { x: anterior.x, y: anterior.y };
    }
    const ruta = rutaEntreMuestras(anterior, siguiente);
    if (!ruta) return { x: anterior.x, y: anterior.y };

    const progreso = (instanteObjetivo - anterior.instante) / duracion;
    return puntoEnRuta(ruta, progreso);
  }

  return { x: primera.x, y: primera.y };
}


export function useMapCanvas(op: Opciones) {
  const rangos = useRangosSemaforo();
  const canvasRef = useRef<HTMLCanvasElement | null>(null);
  const rutasCanvasRef = useRef<HTMLCanvasElement | null>(null);
  const vehiculosCanvasRef = useRef<HTMLCanvasElement | null>(null);
  const almacenesCanvasRef = useRef<HTMLCanvasElement | null>(null);
  const animador = useRef(new AnimadorVehiculos());
  const flujo = useFlujoVisual();
  const despertar = useRef<(() => void) | null>(null);
  const redibujarRutas = useRef<(() => void) | null>(null);
  const relojVisualRef = useRef<HTMLSpanElement | null>(null);
  const ultimaMuestra = useRef<unknown>(null);
  const ultimaResincronizacion = useRef(0);
  const animacionHabilitada = useRef(false);
  const gruposAnimados = useRef<Grupo[]>([]);
  const historialVisual = useRef<Map<string, MuestraVisualVehiculo[]>>(new Map());
  const [tamano, setTamano] = useState({ w: 0, h: 0 });
  const [vista, setVista] = useState({ zoom: 1, x: 0, y: 0 });
  const [hover, setHover] = useState<EstadoHover | null>(null);
  const [cursorKm, setCursorKm] = useState<{ x: number; y: number } | null>(null);
  const arrastre = useRef<{ x0: number; y0: number; dx0: number; dy0: number; movido: boolean } | null>(null);
  const vehiculosVisuales = useRef(op.vehiculos);
  const corridaVisual = useRef(op.corridaId);
  const polilineas = useRef<Map<string, Array<[number, number]>>>(new Map());
  const rutasPersistidas = useRef<Map<string, RutaPersistida>>(new Map());
  // Se lee en cada cuadro: resaltar un envío no reinicia el dibujo del mapa.
  const rutasDestacadas = useRef(op.rutasDestacadas);
  rutasDestacadas.current = op.rutasDestacadas;

  const { anchoKm, altoKm } = op.dimensiones;

  useEffect(() => {
    const canvas = canvasRef.current;
    const padre = canvas?.parentElement;
    if (!padre) return;
    const medir = () => setTamano({ w: padre.clientWidth, h: padre.clientHeight });
    medir();
    const ro = new ResizeObserver(medir);
    ro.observe(padre);
    return () => ro.disconnect();
  }, []);

  const proy: Proyeccion & { ox: number; oy: number } = useMemo(() => {
    const base = Math.max(
        0.1,
        Math.min((tamano.w - 2 * MARGEN) / anchoKm, (tamano.h - 2 * MARGEN) / altoKm)
    );
    const escala = base * vista.zoom;
    const ox = (tamano.w - escala * anchoKm) / 2 + vista.x;
    const oy = (tamano.h - escala * altoKm) / 2 + vista.y;
    return {
      escala,
      ox,
      oy,
      px: (x: number) => ox + x * escala,
      py: (y: number) => oy + (altoKm - y) * escala,
    };
  }, [tamano, vista, anchoKm, altoKm]);

  const grupos: Grupo[] = useMemo(() => {
    const porNodo = new Map<string, Grupo>();
    for (const v of op.vehiculos) {
      const k = `${v.x},${v.y}`;
      let g = porNodo.get(k);
      if (!g) {
        const alm = op.almacenes.find((a) => a.ubicacionX === v.x && a.ubicacionY === v.y);
        g = { x: v.x, y: v.y, ids: [], idAlmacen: alm?.idAlmacen ?? null };
        porNodo.set(k, g);
      }
      g.ids.push(v.idVehiculo);
    }
    for (const g of porNodo.values()) g.ids.sort();
    return [...porNodo.values()];
  }, [op.vehiculos, op.almacenes]);

  const enfocado: string | null =
      hover?.objetivo.tipo === 'vehiculo'
          ? hover.objetivo.id
          : op.seleccion?.tipo === 'vehiculo'
              ? op.seleccion.id
              : null;

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas || tamano.w === 0 || tamano.h === 0) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    const dpr = Math.min(1.5, window.devicePixelRatio || 1);
    const ancho = Math.round(tamano.w * dpr);
    const alto = Math.round(tamano.h * dpr);
    if (canvas.width !== ancho) canvas.width = ancho;
    if (canvas.height !== alto) canvas.height = alto;
    canvas.style.width = `${tamano.w}px`;
    canvas.style.height = `${tamano.h}px`;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

    const { px, py, escala } = proy;
    ctx.clearRect(0, 0, tamano.w, tamano.h);
    ctx.fillStyle = '#0a111e';
    ctx.fillRect(0, 0, tamano.w, tamano.h);

    ctx.lineWidth = 1;
    for (let x = 0; x <= anchoKm; x++) {
      ctx.strokeStyle = x % 10 === 0 ? '#2a3d5e' : '#1a2940';
      ctx.beginPath();
      ctx.moveTo(Math.round(px(x)) + 0.5, py(0));
      ctx.lineTo(Math.round(px(x)) + 0.5, py(altoKm));
      ctx.stroke();
    }
    for (let y = 0; y <= altoKm; y++) {
      ctx.strokeStyle = y % 10 === 0 ? '#2a3d5e' : '#1a2940';
      ctx.beginPath();
      ctx.moveTo(px(0), Math.round(py(y)) + 0.5);
      ctx.lineTo(px(anchoKm), Math.round(py(y)) + 0.5);
      ctx.stroke();
    }
    ctx.strokeStyle = '#3b527a';
    ctx.lineWidth = 1.5;
    ctx.strokeRect(px(0), py(altoKm), anchoKm * escala, altoKm * escala);

    ctx.font = '11px ui-monospace, Consolas, monospace';
    ctx.fillStyle = '#a7b6c9';
    ctx.textAlign = 'center';
    ctx.textBaseline = 'top';
    for (let x = 0; x <= anchoKm; x += 10) ctx.fillText(String(x), px(x), py(0) + 6);
    ctx.textAlign = 'right';
    ctx.textBaseline = 'middle';
    for (let y = 0; y <= altoKm; y += 10) ctx.fillText(String(y), px(0) - 6, py(y));

    const alfaBase = 1;

    for (const p of op.pedidos) {
      if (p.estado === 'ENTREGADO') continue;
      const x = px(p.ubicacionX), y = py(p.ubicacionY);
      const color = p.estado === 'RETRASADO' ? '#f87171' : p.estado === 'EN_RUTA' ? '#60a5fa' : '#fbbf24';
      ctx.save();
      ctx.globalAlpha = alfaBase * 0.85;
      ctx.fillStyle = color;
      ctx.strokeStyle = '#101827';
      ctx.lineWidth = 1.2;
      ctx.beginPath();
      ctx.arc(x, y, 4.5, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();
      if (op.seleccion?.tipo === 'pedido' && op.seleccion.id === p.idPedido) {
        ctx.strokeStyle = '#ffffff';
        ctx.lineWidth = 2;
        ctx.beginPath();
        ctx.arc(x, y, 8, 0, Math.PI * 2);
        ctx.stroke();
      }
      ctx.restore();
    }
  }, [tamano, proy, op.pedidos, op.seleccion, anchoKm, altoKm]);

  useEffect(() => {
    const recibir = () => {
      const s = flujo?.actual;
      const reducir = window.matchMedia('(prefers-reduced-motion: reduce)').matches;
      const animar = (s ? s.estado === 'EJECUTANDO' : op.animar)
          && !document.hidden && !reducir;
      const muestra = s ?? op.vehiculos;
      const versionResincronizacion = flujo?.resincronizacion ?? 0;
      const forzarResincronizacion = versionResincronizacion !== ultimaResincronizacion.current;
      if (ultimaMuestra.current === muestra && animar && animacionHabilitada.current
          && !forzarResincronizacion) return;
      const corrida = s?.idSimulacion ?? op.corridaId;
      const instanteRecepcion = performance.now();
      const vehiculosMuestra = s?.vehiculos ?? op.vehiculos;
      // El reproductor calibra la marca del servidor contra performance.now()
      // y devuelve el instante de publicación expresado en el reloj monotónico
      // del navegador. Ese instante se comparte con el historial de snapshots.
      const instanteVisual = animador.current.actualizar(
          vehiculosMuestra, corrida, instanteRecepcion, animar,
          s?.relojSimulado, forzarResincronizacion,
          flujo?.instanteServidorEpochMs ?? undefined,
          flujo?.instanteClienteRecepcionMs ?? undefined);
      if (corridaVisual.current !== corrida) {
        polilineas.current.clear();
        rutasPersistidas.current.clear();
        gruposAnimados.current = [];
        historialVisual.current.clear();
        corridaVisual.current = corrida;
      }

      // Se conserva un historial corto de snapshots solo como respaldo para
      // unidades que todavía no tienen una ruta programada. La flota en ruta
      // utiliza los segmentos temporizados que envía Java.
      if (!animar || !animacionHabilitada.current || forzarResincronizacion) {
        historialVisual.current.clear();
      }
      const idsPresentes = new Set<string>();
      for (const vehiculo of vehiculosMuestra) {
        idsPresentes.add(vehiculo.idVehiculo);
        const x = Number.isFinite(vehiculo.xVisual) ? vehiculo.xVisual! : vehiculo.x;
        const y = Number.isFinite(vehiculo.yVisual) ? vehiculo.yVisual! : vehiculo.y;
        const muestraVisual: MuestraVisualVehiculo = {
          instante: instanteVisual,
          x,
          y,
          nodoX: vehiculo.x,
          nodoY: vehiculo.y,
          caminoActual: (vehiculo.caminoActual ?? []).slice(0, 512),
          estado: vehiculo.estado,
        };
        const historial = historialVisual.current.get(vehiculo.idVehiculo) ?? [];
        const ultima = historial[historial.length - 1];
        if (!ultima || instanteVisual > ultima.instante) historial.push(muestraVisual);
        else historial[historial.length - 1] = muestraVisual;

        // Averías y mantenimiento son estados estacionarios: no se interpolan
        // desde una posición anterior para evitar que la unidad siga avanzando.
        if (estaAveriado(vehiculo.estado) || estaEnMantenimiento(vehiculo.estado) || !animar) {
          historial.splice(0, historial.length, muestraVisual);
        } else if (historial.length > MAX_MUESTRAS_VISUALES) {
          historial.splice(0, historial.length - MAX_MUESTRAS_VISUALES);
        }
        historialVisual.current.set(vehiculo.idVehiculo, historial);
      }
      for (const id of historialVisual.current.keys()) {
        if (!idsPresentes.has(id)) historialVisual.current.delete(id);
      }

      vehiculosVisuales.current = vehiculosMuestra;
      animacionHabilitada.current = animar;
      ultimaMuestra.current = muestra;
      ultimaResincronizacion.current = versionResincronizacion;
      redibujarRutas.current?.();
      despertar.current?.();
    };
    recibir();
    flujo?.oyentes.add(recibir);
    return () => { flujo?.oyentes.delete(recibir); };
  }, [flujo, op.vehiculos, op.corridaId, op.animar]);

  // Las instrucciones completas llegan solo cuando nace o cambia una ruta.
  // El navegador calcula la posición de cada frame con el reloj simulado.
  useEffect(() => {
    if (!flujo) return;
    const recibirRutasProgramadas = (lote: LoteRutasProgramadas, recibido: number) => {
      if (lote.idSimulacion !== corridaVisual.current) return;
      animador.current.actualizarRutasProgramadas(lote, recibido);
      redibujarRutas.current?.();
      despertar.current?.();
    };
    flujo.oyentesRutasProgramadas.add(recibirRutasProgramadas);
    if (flujo.rutasProgramadas?.idSimulacion === corridaVisual.current) {
      animador.current.actualizarRutasProgramadas(
        flujo.rutasProgramadas,
        flujo.instanteClienteRecepcionMs ?? performance.now(),
      );
      redibujarRutas.current?.();
    }
    return () => { flujo.oyentesRutasProgramadas.delete(recibirRutasProgramadas); };
  }, [flujo]);

  // Capa intermedia: rutas y bloqueos. Solo se redibuja cuando
  // cambia una muestra, la vista o los elementos que forman esta capa.
  useEffect(() => {
    const canvas = rutasCanvasRef.current;
    if (!canvas || tamano.w === 0 || tamano.h === 0) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    const dpr = Math.min(1.5, window.devicePixelRatio || 1);
    const ancho = Math.round(tamano.w * dpr);
    const alto = Math.round(tamano.h * dpr);
    if (canvas.width !== ancho) canvas.width = ancho;
    if (canvas.height !== alto) canvas.height = alto;
    canvas.style.width = `${tamano.w}px`;
    canvas.style.height = `${tamano.h}px`;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

    // Capa independiente para las rutas no seleccionadas. Al componerla una
    // sola vez evitamos que los tramos compartidos recuperen brillo al sumarse.
    const capaRutasFondo = document.createElement('canvas');
    capaRutasFondo.width = ancho;
    capaRutasFondo.height = alto;
    const ctxFondo = capaRutasFondo.getContext('2d');
    if (!ctxFondo) return;
    ctxFondo.setTransform(dpr, 0, 0, dpr, 0, 0);

    const dibujarRutasActuales = () => {
      const ahora = performance.now();
      ctx.setTransform(1, 0, 0, 1, 0, 0);
      ctx.clearRect(0, 0, canvas.width, canvas.height);
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
      ctxFondo.setTransform(1, 0, 0, 1, 0, 0);
      ctxFondo.clearRect(0, 0, capaRutasFondo.width, capaRutasFondo.height);
      ctxFondo.setTransform(dpr, 0, 0, dpr, 0, 0);

      const { px, py } = proy;
      const vehiculos = vehiculosVisuales.current;
      const idsPresentes = new Set(vehiculos.map((v) => v.idVehiculo));
      for (const id of rutasPersistidas.current.keys()) {
        if (!idsPresentes.has(id)) rutasPersistidas.current.delete(id);
      }

      const alfaBase = 1;
      const tramosCerrados: Array<[[number, number], [number, number]]> = [];
      for (const bloqueo of op.bloqueos) {
        for (let i = 1; i < bloqueo.vertices.length; i++) {
          const a = bloqueo.vertices[i - 1];
          const b = bloqueo.vertices[i];
          tramosCerrados.push([[px(a.x), py(a.y)], [px(b.x), py(b.y)]]);
        }
      }

      const destacadas = rutasDestacadas.current;
      const idsDestacados = new Set(destacadas.map((ruta) => ruta.idVehiculo));
      const hayResalte = enfocado != null || destacadas.length > 0;
      const nuevasPolilineas = new Map<string, Array<[number, number]>>();
      // Si el usuario apunta/selecciona un vehículo, ese foco prevalece sobre
      // el resaltado previo de un pedido que podría incluir muchas unidades.
      const esRutaResaltada = (id: string) => enfocado != null
          ? id === enfocado
          : idsDestacados.has(id);
      const vehiculosOrdenados = [...vehiculos].sort((a, b) =>
          Number(esRutaResaltada(a.idVehiculo)) - Number(esRutaResaltada(b.idVehiculo))
      );
      let fondoCompuesto = !hayResalte;
      const componerFondoAtenuado = () => {
        if (fondoCompuesto) return;
        ctx.save();
        // Se compone en píxeles físicos para conservar el tamaño exacto de la capa.
        ctx.setTransform(1, 0, 0, 1, 0, 0);
        ctx.globalAlpha = 0.10;
        ctx.drawImage(capaRutasFondo, 0, 0);
        ctx.restore();
        fondoCompuesto = true;
      };

      for (const v of vehiculosOrdenados) {
        const id = v.idVehiculo;
        if (estaAveriado(v.estado) || estaEnMantenimiento(v.estado)) {
          rutasPersistidas.current.delete(id);
          continue;
        }

        const { pendiente } = animador.current.camino(id, ahora);
        // Mostrar únicamente el trayecto que el vehículo aún tiene por recorrer.
        // El tramo ya recorrido no se dibuja detrás del vehículo como una estela.
        const candidato = limpiarPuntosRuta(pendiente ?? []);
        const snapshotTieneRuta = Array.isArray(v.caminoActual);
        const tieneRutaConfirmada = (v.caminoActual?.length ?? 0) > 0;
        const tieneDestinoActivo = v.pedidoObjetivo != null
            || v.estado === 'RETORNANDO_ALMACEN';
        let ruta = rutasPersistidas.current.get(id);

        // Al finalizar una entrega, el backend puede conservar caminoActual
        // durante un snapshot adicional. No volver a pintar ese recorrido viejo.
        if (!tieneDestinoActivo) {
          rutasPersistidas.current.delete(id);
          continue;
        }

        // Si el último snapshot confirma que todavía no hay un camino válido,
        // retirar la geometría anterior: conservarla ocultaría un bloqueo o
        // un desvío que el servidor ya comunicó.
        if (snapshotTieneRuta && (!tieneRutaConfirmada || candidato.length < 2)) {
          rutasPersistidas.current.delete(id);
          continue;
        }

        // La geometría del último snapshot prevalece sobre cualquier tramo
        // visual pendiente que pertenecía a la ruta anterior.
        if (tieneRutaConfirmada && candidato.length > 1) {
          const transicionEnCurso = ruta?.puntosAnteriores != null
              && ruta.transicionInicio != null
              && ahora - ruta.transicionInicio < DURACION_CAMBIO_RUTA_MS;
          if (ruta?.esperando && animacionHabilitada.current && !mismaGeometriaRuta(ruta.puntos, candidato)) {
            ruta.puntosAnteriores = ruta.puntos;
            ruta.transicionInicio = ahora;
          } else if (ruta && !transicionEnCurso) {
            ruta.puntosAnteriores = undefined;
            ruta.transicionInicio = undefined;
          }
          if (!ruta) {
            ruta = { puntos: candidato, esperando: false };
          } else {
            ruta.puntos = candidato;
            ruta.esperando = false;
          }
          rutasPersistidas.current.set(id, ruta);
        } else if (!ruta && candidato.length > 1) {
          ruta = { puntos: candidato, esperando: false };
          rutasPersistidas.current.set(id, ruta);
        } else if (ruta) {
          ruta.esperando = true;
        }

        if (!ruta || ruta.puntos.length < 2) continue;

        // Recortar cualquier pequeño tramo histórico que pueda quedar delante
        // de la posición animada por diferencias entre snapshots y replanificaciones.
        const posicionActual = animador.current.posicion(id, ahora) ?? {
          x: v.xVisual ?? v.x,
          y: v.yVisual ?? v.y,
        };
        const puntosRutaVisibles = recortarRutaEnPosicionActual(ruta.puntos, posicionActual);
        if (puntosRutaVisibles.length < 2) continue;
        const ptsRuta = puntosRutaVisibles.map((p): [number, number] => [px(p.x), py(p.y)]);
        nuevasPolilineas.set(id, ptsRuta);

        const esEnfocado = id === enfocado;
        const esResaltada = esRutaResaltada(id);
        // Dibujar las rutas normales debajo y las resaltadas encima.
        if (hayResalte && esResaltada) componerFondoAtenuado();
        const ctxRuta = hayResalte && !esResaltada ? ctxFondo : ctx;
        const alfaRuta = hayResalte ? 1 : 0.85;
        ctxRuta.save();
        ctxRuta.globalAlpha = alfaBase * alfaRuta;
        ctxRuta.lineJoin = 'round';
        ctxRuta.lineCap = 'round';

        // Mientras el servidor calcula una replanificación, conservar la
        // apariencia habitual de la última ruta válida.
        let progresoCambio = 1;
        if (ruta.puntosAnteriores && ruta.transicionInicio != null) {
          progresoCambio = Math.max(0, Math.min(1,
              (ahora - ruta.transicionInicio) / DURACION_CAMBIO_RUTA_MS));
          const puntosAnterioresVisibles = recortarRutaEnPosicionActual(
              ruta.puntosAnteriores, posicionActual);
          const anteriorPixeles = puntosAnterioresVisibles.map(
              (p): [number, number] => [px(p.x), py(p.y)]);
          if (anteriorPixeles.length > 1 && progresoCambio < 1) {
            ctxRuta.save();
            ctxRuta.globalAlpha *= (1 - progresoCambio) * 0.65;
            ctxRuta.strokeStyle = colorDeVehiculo(id);
            ctxRuta.lineWidth = GROSOR_RUTA;
            trazarPrevision(ctxRuta, anteriorPixeles, tramosCerrados);
            ctxRuta.restore();
          } else {
            ruta.puntosAnteriores = undefined;
            ruta.transicionInicio = undefined;
          }
        }

        ctxRuta.globalAlpha *= progresoCambio;
        if (esEnfocado) {
          ctxRuta.save();
          ctxRuta.shadowColor = colorDeVehiculo(id);
          ctxRuta.shadowBlur = 10;
          ctxRuta.strokeStyle = '#ffffff';
          ctxRuta.lineWidth = GROSOR_RUTA + 5.5;
          trazarPrevision(ctxRuta, ptsRuta, tramosCerrados);
          ctxRuta.restore();
        }
        ctxRuta.strokeStyle = colorDeVehiculo(id);
        ctxRuta.lineWidth = esEnfocado ? GROSOR_RUTA + 2.6 : GROSOR_RUTA;
        trazarPrevision(ctxRuta, ptsRuta, tramosCerrados);

        const ultimoPunto = ruta.puntos[ruta.puntos.length - 1];
        if (ultimoPunto && v.pedidoObjetivo != null) {
          dibujarForma(ctxRuta, 'destinoCliente', px(ultimoPunto.x), py(ultimoPunto.y), colorDeVehiculo(id));
        }
        ctxRuta.restore();
      }

      // Si no hubo rutas resaltadas con geometría activa, componer igualmente
      // la capa común antes de pintar las rutas específicas de los envíos.
      componerFondoAtenuado();
      polilineas.current = nuevasPolilineas;

      for (const ruta of destacadas) {
        // Con un vehículo enfocado no volver a iluminar otros vehículos del
        // pedido que estuviera resaltado previamente.
        if (enfocado != null && ruta.idVehiculo !== enfocado) continue;
        const unidad = vehiculos.find((v) => v.idVehiculo === ruta.idVehiculo);
        if (!unidad) {
          dibujarRutaDestacada(ctx, ruta, proy, alfaBase);
          continue;
        }
        const posicionActual = animador.current.posicion(ruta.idVehiculo, ahora) ?? {
          x: unidad.xVisual ?? unidad.x,
          y: unidad.yVisual ?? unidad.y,
        };
        const rutaSinTramoRecorrido: RutaDestacada = {
          ...ruta,
          real: recortarRutaEnPosicionActual(ruta.real, posicionActual),
          estimada: recortarRutaEnPosicionActual(ruta.estimada, posicionActual),
        };
        dibujarRutaDestacada(ctx, rutaSinTramoRecorrido, proy, alfaBase);
      }

      for (const bloqueo of op.bloqueos) {
        if (bloqueo.vertices.length < 2) continue;
        ctx.save();
        ctx.globalAlpha = alfaBase;
        ctx.strokeStyle = '#ef4444';
        ctx.lineWidth = 4;
        ctx.lineCap = 'round';
        ctx.lineJoin = 'miter';
        ctx.beginPath();
        let previo = bloqueo.vertices[0];
        ctx.moveTo(px(previo.x), py(previo.y));
        for (let i = 1; i < bloqueo.vertices.length; i++) {
          const punto = bloqueo.vertices[i];
          if (punto.x !== previo.x && punto.y !== previo.y) ctx.lineTo(px(punto.x), py(previo.y));
          ctx.lineTo(px(punto.x), py(punto.y));
          previo = punto;
        }
        ctx.stroke();
        const a = bloqueo.vertices[0];
        const z = bloqueo.vertices[1];
        dibujarForma(ctx, 'bloqueo', (px(a.x) + px(z.x)) / 2, (py(a.y) + py(z.y)) / 2);
        ctx.restore();
      }

    };

    redibujarRutas.current = dibujarRutasActuales;
    dibujarRutasActuales();
    return () => {
      if (redibujarRutas.current === dibujarRutasActuales) redibujarRutas.current = null;
    };
  }, [op.bloqueos, tamano, proy, enfocado, op.rutasDestacadas]);

  // Capa superior absoluta: los almacenes siempre quedan por encima de
  // rutas, pedidos, bloqueos y vehículos, incluso cuando comparten coordenadas.
  useEffect(() => {
    const canvas = almacenesCanvasRef.current;
    if (!canvas || tamano.w === 0 || tamano.h === 0) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;

    const dpr = Math.min(1.5, window.devicePixelRatio || 1);
    const ancho = Math.round(tamano.w * dpr);
    const alto = Math.round(tamano.h * dpr);
    if (canvas.width !== ancho) canvas.width = ancho;
    if (canvas.height !== alto) canvas.height = alto;
    canvas.style.width = `${tamano.w}px`;
    canvas.style.height = `${tamano.h}px`;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
    ctx.clearRect(0, 0, tamano.w, tamano.h);

    const { px, py } = proy;
    for (const almacen of op.almacenes) {
      const x = px(almacen.ubicacionX);
      const y = py(almacen.ubicacionY);
      const central = almacen.tipo === 'CENTRAL';
      const semaforo = obtenerColorSemaforoAlmacen(almacen);
      const colorSem = obtenerColorHexAlmacen(semaforo);

      ctx.save();
      // Fondo opaco: evita que la silueta de un vehículo o un marcador
      // situado debajo se vea atravesando el icono del almacén.
      ctx.fillStyle = '#0a111e';
      ctx.strokeStyle = '#40516b';
      ctx.lineWidth = 1.1;
      ctx.beginPath();
      ctx.arc(x, y, 11, 0, Math.PI * 2);
      ctx.fill();
      ctx.stroke();
      dibujarForma(ctx, central ? 'almacenCentral' : 'almacenIntermedio', x, y, colorSem, 0.86);
      etiqueta(ctx, `${almacen.nombre} (${almacen.ubicacionX},${almacen.ubicacionY})`, x, y + 16, colorSem);
      ctx.restore();
    }
  }, [op.almacenes, tamano, proy]);

  // Capa superior de movimiento: vehículos y agrupaciones. Los iconos usan
  // la posición interpolada del animador, no el último punto discreto del servidor.
  useEffect(() => {
    const canvas = vehiculosCanvasRef.current;
    if (!canvas || tamano.w === 0 || tamano.h === 0) return;
    const ctx = canvas.getContext('2d');
    if (!ctx) return;
    // Con flotas grandes, una resolución de 1.25x reduce el coste de limpiar
    // y repintar el canvas móvil sin afectar las capas del mapa ni de las rutas.
    const limiteDpr = op.vehiculos.length >= 100 ? 1.25 : 1.5;
    const dpr = Math.min(limiteDpr, window.devicePixelRatio || 1);
    const ancho = Math.round(tamano.w * dpr);
    const alto = Math.round(tamano.h * dpr);
    if (canvas.width !== ancho) canvas.width = ancho;
    if (canvas.height !== alto) canvas.height = alto;
    canvas.style.width = `${tamano.w}px`;
    canvas.style.height = `${tamano.h}px`;
    ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

    const almacenesPorNodo = new Map(
      op.almacenes.map((a) => [`${a.ubicacionX},${a.ubicacionY}`, a.idAlmacen] as const)
    );
    let frame = 0;
    let ultimoDibujo = -Infinity;

    const dibujar = (ahora: number) => {
      frame = 0;
      if (ahora - ultimoDibujo < INTERVALO_DIBUJO_MS) {
        // Mientras la simulación está ejecutándose, el canvas debe seguir
        // renderizando aunque todavía no haya llegado el siguiente snapshot.
        // De lo contrario, el navegador dibuja una muestra y se duerme; cuando
        // llega la siguiente parece que el vehículo salta de una posición a otra.
        if (animacionHabilitada.current && !document.hidden) {
          frame = requestAnimationFrame(dibujar);
        }
        return;
      }
      ultimoDibujo = ahora;
      const reloj = animador.current.reloj(ahora);
      if (relojVisualRef.current && reloj) {
        const texto = 'Hora del mapa: ' + reloj.slice(11, 19);
        if (relojVisualRef.current.textContent !== texto) relojVisualRef.current.textContent = texto;
      }

      ctx.setTransform(1, 0, 0, 1, 0, 0);
      ctx.clearRect(0, 0, canvas.width, canvas.height);
      ctx.setTransform(dpr, 0, 0, dpr, 0, 0);

      const { px, py } = proy;
      const vehiculos = vehiculosVisuales.current;
      const vehiculoPorId = new Map<string, VehiculoSnapshot>();
      const agrupados = new Map<string, Grupo>();
      const destacadas = rutasDestacadas.current;
      const idsDestacados = new Set(destacadas.map((r) => r.idVehiculo));
      const hayResalte = enfocado != null || destacadas.length > 0;

      // Cada unidad se posiciona y agrupa en una sola pasada. Antes se pintaba
      // primero cada icono y luego se volvía a pintar al resolver las
      // agrupaciones, duplicando el trabajo de dibujo de toda la flota.
      for (const v of vehiculos) {
        vehiculoPorId.set(v.idVehiculo, v);
        // Una ruta programada completa es la única autoridad visual mientras
        // exista. Los snapshots solo sirven de respaldo para vehículos sin plan.
        // Así las coordenadas de estado no sobrescriben la interpolación local.
        const posicionProgramada = animador.current.posicion(v.idVehiculo, ahora);
        const interpoladaSnapshot = posicionProgramada == null
          ? interpolarMuestrasVisuales(historialVisual.current.get(v.idVehiculo), ahora)
          : null;
        const interpolada = posicionProgramada ?? interpoladaSnapshot;
        const x = interpolada?.x ?? v.xVisual ?? v.x;
        const y = interpolada?.y ?? v.yVisual ?? v.y;
        const clave = `${Math.round(x * 10_000)},${Math.round(y * 10_000)}`;
        let grupo = agrupados.get(clave);
        if (!grupo) {
          grupo = {
            x,
            y,
            ids: [],
            idAlmacen: almacenesPorNodo.get(`${x},${y}`) ?? null,
          };
          agrupados.set(clave, grupo);
        }
        grupo.ids.push(v.idVehiculo);
      }
      gruposAnimados.current = [...agrupados.values()];

      for (const grupo of gruposAnimados.current) {
        const x = px(grupo.x);
        const y = py(grupo.y);
        const contieneEnfocado = enfocado != null && grupo.ids.includes(enfocado);
        const contieneDestacada = grupo.ids.some((id) => idsDestacados.has(id));
        ctx.save();
        ctx.globalAlpha = !hayResalte || contieneEnfocado || contieneDestacada ? 1 : 0.35;
        if (grupo.idAlmacen) {
          insignia(ctx, x + 13, y - 1, String(grupo.ids.length), contieneEnfocado);
          ctx.restore();
          continue;
        }

        const seleccionado =
            (op.seleccion?.tipo === 'nodo' && op.seleccion.x === grupo.x && op.seleccion.y === grupo.y) ||
            (op.seleccion?.tipo === 'vehiculo' && grupo.ids.includes(op.seleccion.id));
        if (seleccionado || contieneEnfocado) {
          ctx.strokeStyle = '#ffffff';
          ctx.lineWidth = 2;
          ctx.beginPath();
          ctx.arc(x, y, RADIO_MARCA + 3, 0, Math.PI * 2);
          ctx.stroke();
        }

        if (grupo.ids.length === 1) {
          const unidad = vehiculoPorId.get(grupo.ids[0]);
          if (unidad) dibujarUnidad(ctx, unidad, x, y, rangos);
        } else {
          ctx.fillStyle = '#16233a';
          ctx.strokeStyle = '#e8eef7';
          ctx.lineWidth = 1.5;
          ctx.beginPath();
          ctx.arc(x, y, RADIO_MARCA, 0, Math.PI * 2);
          ctx.fill();
          ctx.stroke();
          ctx.fillStyle = '#e8eef7';
          ctx.font = 'bold 9px ui-monospace, Consolas, monospace';
          ctx.textAlign = 'center';
          ctx.textBaseline = 'middle';
          ctx.fillText(String(grupo.ids.length), x, y + 0.5);
          const estados = grupo.ids.map((id) => vehiculoPorId.get(id)?.estado);
          if (estados.some((estado) => (estado ? estaAveriado(estado) : false))) {
            const tipoAveria = grupo.ids
                .map((id) => vehiculoPorId.get(id)?.tipoAveria)
                .find(Boolean);
            dibujarForma(ctx, obtenerFormaAveria(tipoAveria), x + 9, y - 9, undefined, 0.88);
          } else if (estados.some((estado) => (estado ? estaEnMantenimiento(estado) : false))) {
            dibujarForma(ctx, 'mantenimiento', x + 8, y - 8, undefined, 0.73);
          }
        }
        ctx.restore();
      }

      // El mapa mantiene el ciclo de dibujo mientras la simulación esté
      // ejecutándose. Las capas pesadas (rutas, bloqueos y almacenes) siguen
      // redibujándose solo cuando cambian; aquí solo se actualiza la capa móvil.
      if (animacionHabilitada.current && !document.hidden) {
        frame = requestAnimationFrame(dibujar);
      }
    };

    const alCambiarVisibilidad = () => {
      cancelAnimationFrame(frame);
      frame = 0;
      if (!document.hidden) {
        ultimoDibujo = -Infinity;
        historialVisual.current.clear();
        const s = flujo?.actual;
        animador.current.actualizar(s?.vehiculos ?? op.vehiculos, s?.idSimulacion ?? op.corridaId,
            performance.now(), false, s?.relojSimulado);
        animacionHabilitada.current = false;
        redibujarRutas.current?.();
        frame = requestAnimationFrame(dibujar);
      }
    };

    despertar.current = () => {
      if (!frame && !document.hidden) frame = requestAnimationFrame(dibujar);
    };
    document.addEventListener('visibilitychange', alCambiarVisibilidad);
    frame = requestAnimationFrame(dibujar);

    return () => {
      cancelAnimationFrame(frame);
      despertar.current = null;
      document.removeEventListener('visibilitychange', alCambiarVisibilidad);
    };
  }, [op.vehiculos, op.corridaId, op.animar, op.almacenes, op.seleccion,
    tamano, proy, enfocado, rangos]);

  const aKm = useCallback(
      (mx: number, my: number) => {
        const x = Math.round((mx - proy.ox) / proy.escala);
        const y = Math.round(altoKm - (my - proy.oy) / proy.escala);
        if (x < 0 || x > anchoKm || y < 0 || y > altoKm) return null;
        return { x, y };
      },
      [proy, anchoKm, altoKm]
  );

  const buscarObjetivo = useCallback(
      (mx: number, my: number): Objetivo | null => {
        let mejor: { o: Objetivo; d: number } | null = null;
        for (const g of gruposAnimados.current.length > 0 ? gruposAnimados.current : grupos) {
          const d = Math.hypot(mx - proy.px(g.x), my - proy.py(g.y));
          if (d > RADIO_INTERACCION || (mejor && mejor.d <= d)) continue;
          const o: Objetivo =
              g.ids.length === 1 && !g.idAlmacen
                  ? { tipo: 'vehiculo', id: g.ids[0] }
                  : { tipo: 'nodo', x: g.x, y: g.y, ids: g.ids, idAlmacen: g.idAlmacen };
          mejor = { o, d };
        }
        for (const a of op.almacenes) {
          if (grupos.some((g) => g.idAlmacen === a.idAlmacen)) continue;
          const d = Math.hypot(mx - proy.px(a.ubicacionX), my - proy.py(a.ubicacionY));
          if (d <= RADIO_INTERACCION && (!mejor || d < mejor.d)) mejor = { o: { tipo: 'almacen', id: a.idAlmacen }, d };
        }
        if (mejor) return mejor.o;

        for (const p of op.pedidos) {
          if (p.estado === 'ENTREGADO') continue;
          const d = Math.hypot(mx - proy.px(p.ubicacionX), my - proy.py(p.ubicacionY));
          if (d <= 8) return { tipo: 'pedido', id: p.idPedido };
        }

        let mejorRuta: { id: string; d: number } | null = null;
        for (const [id, pts] of polilineas.current) {
          for (let i = 1; i < pts.length; i++) {
            const d = distanciaSegmento([mx, my], pts[i - 1], pts[i]);
            if (d <= 5 && (!mejorRuta || d < mejorRuta.d)) mejorRuta = { id, d };
          }
        }
        return mejorRuta ? { tipo: 'vehiculo', id: mejorRuta.id } : null;
      },
      [grupos, proy, op.almacenes, op.pedidos]
  );

  const posicion = (e: EventoPuntero) => {
    const r = canvasRef.current!.getBoundingClientRect();
    return { mx: e.clientX - r.left, my: e.clientY - r.top };
  };

  const onPointerDown = (e: EventoPuntero<HTMLCanvasElement>) => {
    if (op.modoCapturaCoordenada) {
      arrastre.current = null;
      return;
    }
    arrastre.current = { x0: e.clientX, y0: e.clientY, dx0: vista.x, dy0: vista.y, movido: false };
  };

  const onPointerMove = (e: EventoPuntero<HTMLCanvasElement>) => {
    const { mx, my } = posicion(e);
    if (op.modoCapturaCoordenada) {
      setCursorKm(aKm(mx, my));
      setHover(null);
      return;
    }
    const a = arrastre.current;
    if (a && e.buttons === 1) {
      const dx = e.clientX - a.x0;
      const dy = e.clientY - a.y0;
      if (a.movido || Math.abs(dx) + Math.abs(dy) > 4) {
        a.movido = true;
        setVista((v) => ({ ...v, x: a.dx0 + dx, y: a.dy0 + dy }));
        setHover(null);
        return;
      }
    }
    setCursorKm(aKm(mx, my));
    const o = buscarObjetivo(mx, my);
    setHover((prev) => {
      if (!o) return null;
      if (prev && mismoObjetivo(prev.objetivo, o)) return { ...prev, px: mx, py: my };
      return { objetivo: o, px: mx, py: my };
    });
  };

  const onPointerUp = (e: EventoPuntero<HTMLCanvasElement>) => {
    const a = arrastre.current;
    arrastre.current = null;
    if (a?.movido) return;
    const { mx, my } = posicion(e);
    if (op.modoCapturaCoordenada) {
      const punto = aKm(mx, my);
      if (punto) op.alCapturarCoordenada?.(punto);
      return;
    }
    const o = buscarObjetivo(mx, my);
    if (!o) op.alSeleccionar(null);
    else if (o.tipo === 'vehiculo') op.alSeleccionar({ tipo: 'vehiculo', id: o.id });
    else if (o.tipo === 'nodo') op.alSeleccionar({ tipo: 'nodo', x: o.x, y: o.y, ids: [...o.ids] });
    else if (o.tipo === 'pedido') op.alSeleccionar({ tipo: 'pedido', id: o.id });
    else op.alSeleccionar(null);
  };

  const onPointerLeave = (e: EventoPuntero<HTMLCanvasElement>) => {
    // El canvas cede el puntero a la tarjeta emergente del vehículo. Se conserva
    // el objetivo para que esa misma tarjeta pueda recibir clics y acciones.
    if (e.relatedTarget instanceof Element && e.relatedTarget.closest('[data-ficha-vehiculo="true"]')) return;
    arrastre.current = null;
    setHover(null);
    setCursorKm(null);
  };

  const limpiarHover = () => {
    arrastre.current = null;
    setHover(null);
    setCursorKm(null);
  };

  /** Cambia el zoom dejando fijo el punto (mx, my) del lienzo. */
  const aplicarZoom = useCallback(
      (factor: number, mx: number, my: number) => {
        setVista((v) => {
          const zoom = Math.max(ZOOM_MINIMO, Math.min(ZOOM_MAXIMO, v.zoom * factor));
          if (zoom === ZOOM_MINIMO) return { zoom: ZOOM_MINIMO, x: 0, y: 0 };
          const k = zoom / v.zoom;
          const cx = tamano.w / 2 + v.x;
          const cy = tamano.h / 2 + v.y;
          return { zoom, x: v.x + (mx - cx) * (1 - k), y: v.y + (my - cy) * (1 - k) };
        });
      },
      [tamano]
  );

  useEffect(() => {
    const canvas = canvasRef.current;
    if (!canvas) return;
    const alGirar = (e: WheelEvent) => {
      e.preventDefault();
      const r = canvas.getBoundingClientRect();
      aplicarZoom(e.deltaY < 0 ? PASO_ZOOM_RUEDA : 1 / PASO_ZOOM_RUEDA, e.clientX - r.left, e.clientY - r.top);
    };
    canvas.addEventListener('wheel', alGirar, { passive: false });
    return () => canvas.removeEventListener('wheel', alGirar);
  }, [aplicarZoom]);

  const encuadrar = useCallback(() => {
    setVista({ zoom: ZOOM_MINIMO, x: 0, y: 0 });
  }, []);

  const acercar = () => aplicarZoom(PASO_ZOOM_BOTON, tamano.w / 2, tamano.h / 2);
  const alejar = () => aplicarZoom(1 / PASO_ZOOM_BOTON, tamano.w / 2, tamano.h / 2);

  return {
    proyectarPunto: (x: number, y: number) => ({ x: proy.px(x), y: proy.py(y) }),
    canvasRef,
    relojVisualRef,
    rutasCanvasRef,
    vehiculosCanvasRef,
    almacenesCanvasRef,
    hover,
    limpiarHover,
    cursorKm,
    escalaPx: proy.escala,
    anchoPx: tamano.w,
    altoPx: tamano.h,
    zoom: vista.zoom,
    encuadrar,
    acercar,
    alejar,
    manejadores: { onPointerDown, onPointerMove, onPointerUp, onPointerLeave },
  };
}


function limpiarPuntosRuta(puntos: PuntoSimulacion[]): PuntoSimulacion[] {
  const resultado: PuntoSimulacion[] = [];
  for (const punto of puntos) {
    const anterior = resultado[resultado.length - 1];
    if (!anterior || Math.abs(anterior.x - punto.x) + Math.abs(anterior.y - punto.y) > 1e-6) {
      resultado.push({ x: punto.x, y: punto.y });
    }
  }
  return resultado;
}

/**
 * Retira la parte ya recorrida de una polilínea usando la posición visual real
 * del vehículo. Si la ruta no pasa cerca de la unidad, se conserva intacta
 * (por ejemplo, una ruta estimada hacia una parada futura).
 */
function recortarRutaEnPosicionActual(
  puntos: PuntoSimulacion[],
  posicion: PuntoSimulacion,
  toleranciaKm = 0.3
): PuntoSimulacion[] {
  const ruta = limpiarPuntosRuta(puntos);
  if (ruta.length < 2) return ruta;

  let mejorDistancia = Number.POSITIVE_INFINITY;
  let mejorIndice = -1;
  let mejorProyeccion: PuntoSimulacion | null = null;

  for (let i = 0; i < ruta.length - 1; i++) {
    const a = ruta[i];
    const b = ruta[i + 1];
    const dx = b.x - a.x;
    const dy = b.y - a.y;
    const largo2 = dx * dx + dy * dy;
    if (largo2 <= 1e-12) continue;

    const t = Math.max(0, Math.min(1,
      ((posicion.x - a.x) * dx + (posicion.y - a.y) * dy) / largo2));
    const proyeccion = { x: a.x + t * dx, y: a.y + t * dy };
    const distancia = Math.hypot(posicion.x - proyeccion.x, posicion.y - proyeccion.y);

    // En empalmes o cruces equivalentes preferir el tramo más avanzado:
    // evita volver a conservar una sección que el vehículo ya dejó atrás.
    if (distancia < mejorDistancia - 1e-6
      || (Math.abs(distancia - mejorDistancia) <= 1e-6 && i > mejorIndice)) {
      mejorDistancia = distancia;
      mejorIndice = i;
      mejorProyeccion = proyeccion;
    }
  }

  if (mejorIndice < 0 || !mejorProyeccion || mejorDistancia > toleranciaKm) return ruta;
  return limpiarPuntosRuta([mejorProyeccion, ...ruta.slice(mejorIndice + 1)]);
}

function mismaGeometriaRuta(a: PuntoSimulacion[], b: PuntoSimulacion[]): boolean {
  if (a.length !== b.length) return false;
  return a.every((punto, i) =>
    Math.abs(punto.x - b[i].x) + Math.abs(punto.y - b[i].y) <= 1e-6);
}

function mismoObjetivo(a: Objetivo, b: Objetivo): boolean {
  if (a.tipo !== b.tipo) return false;
  if (a.tipo === 'vehiculo' && b.tipo === 'vehiculo') return a.id === b.id;
  if (a.tipo === 'almacen' && b.tipo === 'almacen') return a.id === b.id;
  if (a.tipo === 'pedido' && b.tipo === 'pedido') return a.id === b.id;
  if (a.tipo === 'nodo' && b.tipo === 'nodo') return a.x === b.x && a.y === b.y && a.ids.length === b.ids.length;
  return false;
}

/** Lo real va en línea continua y lo estimado, discontinuo: nunca se confunden. */
function dibujarRutaDestacada(
    ctx: CanvasRenderingContext2D,
    ruta: RutaDestacada,
    proy: Proyeccion,
    alfa: number
) {
  const color = colorDeVehiculo(ruta.idVehiculo);
  const aPixeles = (p: { x: number; y: number }): [number, number] => [proy.px(p.x), proy.py(p.y)];
  ctx.save();
  ctx.globalAlpha = alfa;
  ctx.lineJoin = 'round';
  ctx.lineCap = 'round';
  if (ruta.real.length > 1) {
    const pts = ruta.real.map(aPixeles);
    ctx.strokeStyle = '#ffffff';
    ctx.lineWidth = GROSOR_RUTA + 3;
    trazar(ctx, pts);
    ctx.strokeStyle = color;
    ctx.lineWidth = GROSOR_RUTA + 1;
    trazar(ctx, pts);
  }
  if (ruta.estimada.length > 1) {
    ctx.strokeStyle = color;
    ctx.lineWidth = GROSOR_RUTA + 0.5;
    ctx.lineCap = 'butt';
    ctx.setLineDash([7, 6]);
    trazar(ctx, ruta.estimada.map(aPixeles));
    ctx.setLineDash([]);
  }
  dibujarForma(ctx, 'destinoCliente', proy.px(ruta.destino.x), proy.py(ruta.destino.y), color);
  ctx.restore();
}

type PuntoPantalla = [number, number];
export function segmentosSeCruzan(a: PuntoPantalla, b: PuntoPantalla, c: PuntoPantalla, d: PuntoPantalla): boolean {
  if (Math.max(a[0], b[0]) < Math.min(c[0], d[0]) || Math.max(c[0], d[0]) < Math.min(a[0], b[0])
    || Math.max(a[1], b[1]) < Math.min(c[1], d[1]) || Math.max(c[1], d[1]) < Math.min(a[1], b[1])) return false;
  const cruz = (p: PuntoPantalla, q: PuntoPantalla, r: PuntoPantalla) => (q[0] - p[0]) * (r[1] - p[1]) - (q[1] - p[1]) * (r[0] - p[0]);
  return cruz(a, b, c) * cruz(a, b, d) <= 0 && cruz(c, d, a) * cruz(c, d, b) <= 0;
}
function trazarPrevision(ctx: CanvasRenderingContext2D, puntos: PuntoPantalla[], bloqueos: Array<[PuntoPantalla, PuntoPantalla]>) {
  ctx.save();
  for (let i = 1; i < puntos.length; i++) {
    const a = puntos[i - 1], b = puntos[i];
    const cerrado = bloqueos.some(([c, d]) => segmentosSeCruzan(a, b, c, d));
    ctx.setLineDash(cerrado ? [3, 5] : []);
    ctx.beginPath(); ctx.moveTo(a[0], a[1]); ctx.lineTo(b[0], b[1]); ctx.stroke();
  }
  ctx.restore();
}

function trazar(ctx: CanvasRenderingContext2D, pts: Array<[number, number]>) {
  ctx.beginPath();
  ctx.moveTo(pts[0][0], pts[0][1]);
  for (let i = 1; i < pts.length; i++) ctx.lineTo(pts[i][0], pts[i][1]);
  ctx.stroke();
}

function dibujarUnidad(ctx: CanvasRenderingContext2D, v: VehiculoSnapshot, x: number, y: number, rangos: RangosSemaforo) {
  // La avería usa exactamente la misma forma y paleta de la leyenda. No se
  // dibuja el círculo oscuro que llevan los vehículos normales, porque altera
  // la silueta y hace que el aviso se vea distinto al símbolo de referencia.
  if (estaAveriado(v.estado)) {
    dibujarForma(ctx, obtenerFormaAveria(v.tipoAveria), x, y, undefined, 0.90);
    return;
  }

  ctx.save();
  ctx.globalAlpha = 1;
  ctx.fillStyle = BORDE;
  ctx.beginPath();
  ctx.arc(x, y, RADIO_MARCA, 0, Math.PI * 2);
  ctx.fill();
  ctx.restore();

  if (estaEnMantenimiento(v.estado)) {
    dibujarForma(ctx, 'mantenimiento', x, y, undefined, 0.73);
    return;
  }

  const tipo = tipoDesdeCodigo(v.idVehiculo) ?? 'AUTO';
  const color = COLOR_SEMAFORO[clasificarVehiculo(v, rangos)];
  // La retícula representa kilómetros. Se aumenta ligeramente el icono sin
  // permitir que invada de forma excesiva los nodos contiguos.
  if (tipo === 'AUTO') dibujarForma(ctx, 'auto', x, y, color, 0.75);
  else if (tipo === 'MOTO') dibujarForma(ctx, 'moto', x, y, color, 0.75);
  else if (tipo === 'BICICLETA') dibujarForma(ctx, 'bicicleta', x, y, color, 0.75);
  else {
    ctx.fillStyle = color;
    ctx.strokeStyle = BORDE;
    ctx.beginPath();
    ctx.arc(x, y, 3.5, 0, Math.PI * 2);
    ctx.fill();
    ctx.stroke();
  }
}

function etiqueta(ctx: CanvasRenderingContext2D, texto: string, x: number, y: number, color: string) {
  ctx.font = '600 9px system-ui, "Segoe UI", sans-serif';
  const w = ctx.measureText(texto).width;
  ctx.fillStyle = 'rgba(8,14,25,0.98)';
  ctx.fillRect(x - w / 2 - 3, y - 6, w + 6, 12);
  ctx.fillStyle = color;
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  ctx.fillText(texto, x, y);
}

function insignia(ctx: CanvasRenderingContext2D, x: number, y: number, texto: string, resaltada: boolean) {
  ctx.font = 'bold 9px ui-monospace, Consolas, monospace';
  const w = Math.max(14, ctx.measureText(texto).width + 7);
  ctx.fillStyle = resaltada ? '#ffffff' : '#e8eef7';
  ctx.strokeStyle = BORDE;
  ctx.lineWidth = 1.5;
  ctx.beginPath();
  ctx.roundRect(x - w / 2, y - 7, w, 14, 7);
  ctx.fill();
  ctx.stroke();
  ctx.fillStyle = '#0a111e';
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  ctx.fillText(texto, x, y + 0.5);
}