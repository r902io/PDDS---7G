import { SemaforoProvider, useRangosSemaforo, clasificarVehiculo, type RangosSemaforo } from '../estado/SemaforoVehiculos';
import { useCallback, useEffect, useMemo, useRef, useState, type PointerEvent, type ReactNode } from 'react';
import type { AlmacenOperativo, PedidoOperativo, SnapshotSimulacion, VehiculoOperativo, VehiculoSnapshot } from '../types/api';
import { useSimulacion } from '../estado/SimulacionContext';
import { navegar } from '../estado/navegacion';
import { catalogoService } from '../services/catalogoService';
import { apiFetch } from '../services/apiClient';
import { useConsulta } from '../hooks/useConsulta';
import { usePreferencia } from '../hooks/usePreferencia';
import { useRutasEnvio } from '../hooks/useRutasEnvio';
import type { Seleccion } from '../hooks/useMapaOperacion';
import { MapaCiudad } from '../components/mapa/MapaCiudad';
import { PanelDetalle } from '../components/mapa/PanelDetalle';
import { Boton } from '../components/ui/Boton';
import { Modal } from '../components/ui/Modal';
import { Cargando, ErrorCarga, Nota } from '../components/ui/Avisos';
import {
  IconoAlerta,
  IconoCerrar,
  IconoChevronDer,
  IconoChevronIzq,
  IconoColapso,
  IconoCorrecto,
  IconoDetener,
  IconoInfo,
  IconoMapaSvg,
} from '../components/iconos';
import {
  ESCENARIOS,
  corridaActiva,
  enColapso,
  hayCorrida,
  tipoResultado,
} from '../utilitarios/escenarios';
import {
  formatoDecimal,
  formatoEntero,
  formatoFechaHora,
  formatoSoles,
  horaNavegador,
  NO_DISPONIBLE
} from '../utilitarios/formato';
import {
  COLOR_TIPO,
  ETIQUETA_TIPO_PLURAL,
  ORDEN_TIPOS,
  estaAveriado,
  estaEnMantenimiento,
  tipoDesdeCodigo,
  type TipoVehiculo,
} from '../utilitarios/vehiculos';

import { ListaAlmacenes, esAlmacenVisible, type SemaforoFiltro } from '../components/panel/ListaAlmacenes';
import { ListaEnvios } from '../components/panel/ListaEnvios';
import { ListaVehiculos } from '../components/panel/ListaVehiculos';

/** Dimensiones del enunciado; se reemplazan por las de /api/mapa cuando responde. */
const SIN_VEHICULOS: VehiculoSnapshot[] = [];
const SIN_ALMACENES: AlmacenOperativo[] = [];
const SIN_PEDIDOS: PedidoOperativo[] = [];
type Criticidad = { idSimulacion: number | null; relojSimulado: string | null; pedido: PedidoOperativo | null };
const CIUDAD_ENUNCIADO = { anchoKm: 70, altoKm: 50 };
const ANCHO_PANEL_INICIAL = { izq: 314, der: 338 };
const ANCHO_PANEL_MINIMO = 300;
const ANCHO_PANEL_MAXIMO_VW = 40;
const HORAS_ENTREGADOS_ALMACENES = 24;

interface FiltrosOperacion {
  tiposVehiculo: TipoVehiculo[];
  semaforoVehiculos: SemaforoFiltro[];
  semaforoAlmacenes: SemaforoFiltro[];
}

function esVehiculoVisible(v: VehiculoSnapshot, filtros: FiltrosOperacion, rangos: RangosSemaforo): boolean {
  const tipo = tipoDesdeCodigo(v.idVehiculo);
  if (tipo && !filtros.tiposVehiculo.includes(tipo)) return false;
  return filtros.semaforoVehiculos.includes(clasificarVehiculo(v, rangos));
}

export function EscenarioDashboard() {
  const { snapshot } = useSimulacion();
  return <SemaforoProvider key={`${snapshot?.idSimulacion}-${snapshot?.escenario}`} escenario={snapshot?.escenario ?? null}><OperacionConSemaforo /></SemaforoProvider>;
}

function OperacionConSemaforo() {
  const rangos = useRangosSemaforo();
  const sim = useSimulacion();
  const { snapshot, datosVigentes, recibidoEn, errorEstado } = sim;
  const activa = corridaActiva(snapshot);
  const corrida = hayCorrida(snapshot);

  const angosta = typeof window !== 'undefined' && window.innerWidth < 1024;
  const [izqColapsado, setIzqColapsado] = useState(angosta);
  const [derColapsado, setDerColapsado] = useState(angosta);
  const [seleccion, setSeleccion] = useState<Seleccion>(null);
  const alternarSeleccion = useCallback((siguiente: Seleccion) => {
    setSeleccion(actual => {
      if (!actual || !siguiente || actual.tipo !== siguiente.tipo) return siguiente;
      const igual = actual.tipo === 'nodo' && siguiente.tipo === 'nodo'
        ? actual.x === siguiente.x && actual.y === siguiente.y
        : 'id' in actual && 'id' in siguiente && actual.id === siguiente.id;
      return igual ? null : siguiente;
    });
  }, []);
  useEffect(() => setSeleccion(null), [snapshot?.idSimulacion]);
  const [pedidoResaltado, setPedidoResaltado] = useState<number | null>(null);
  const rutasDestacadas = useRutasEnvio(pedidoResaltado, snapshot?.idSimulacion ?? null, activa);
  const [confirmarDetener, setConfirmarDetener] = useState(false);

  const [filtros, setFiltros] = useState<FiltrosOperacion>({
    tiposVehiculo: [...ORDEN_TIPOS],
    semaforoVehiculos: ['VERDE', 'AMARILLO', 'ROJO', 'VACIO'],
    semaforoAlmacenes: ['VERDE', 'AMARILLO', 'ROJO', 'VACIO'],
  });
  const toggleTipoVehiculo = (tipo: TipoVehiculo) => setFiltros(prev => ({
    ...prev, tiposVehiculo: prev.tiposVehiculo.includes(tipo)
      ? prev.tiposVehiculo.filter(t => t !== tipo) : [...prev.tiposVehiculo, tipo],
  }));
  const toggleSemaforo = (campo: 'semaforoVehiculos' | 'semaforoAlmacenes', valor: SemaforoFiltro) =>
    setFiltros(prev => ({ ...prev, [campo]: prev[campo].includes(valor)
      ? prev[campo].filter(s => s !== valor) : [...prev[campo], valor] }));
  const vehiculoVisible = useCallback((v: VehiculoSnapshot) => esVehiculoVisible(v, filtros, rangos), [filtros, rangos]);

  // Datos complementarios del backend.
  const mapa = useConsulta((s) => catalogoService.mapa(s), `mapa-${snapshot?.idSimulacion}`);
  const almacenes = useConsulta((s) => catalogoService.almacenes(s), `almacenes-${snapshot?.idSimulacion}-${snapshot?.estado}`, activa ? 15_000 : null);
  const flota = useConsulta((s) => catalogoService.vehiculos(s),
    `vehiculos-${snapshot?.idSimulacion}-${snapshot?.revisionOperativa ?? 0}`);
  const reloj = useRef<string | null>(null);
  reloj.current = snapshot?.relojSimulado ?? null;
  const bloqueos = useConsulta(
    (s) => catalogoService.bloqueos(reloj.current ? reloj.current.slice(0, 19) : null, s),
    `bloqueos-${snapshot?.idSimulacion}-${snapshot?.estado}-${snapshot?.bloqueosActivos}-${snapshot?.revisionOperativa ?? 0}`,
    activa ? 2_000 : null
  );
  const pedidosMap = useConsulta(
    (s) => corrida ? catalogoService.pedidosVigentes(HORAS_ENTREGADOS_ALMACENES, s) : Promise.resolve(SIN_PEDIDOS),
    `mapa-pedidos-${snapshot?.idSimulacion}-${snapshot?.estado}`,
    activa ? 8_000 : null
  );
  // El listado de pedidos se consulta periódicamente, pero la entrega se
  // confirma antes en el snapshot SSE. Al aumentar el contador, refrescar
  // inmediatamente para que el marcador del pedido no quede rezagado.
  const ultimoConteoEntregados = useRef<{ idSimulacion: number | null; total: number } | null>(null);
  useEffect(() => {
    const idSimulacion = snapshot?.idSimulacion ?? null;
    const total = snapshot?.pedidos?.entregados;
    if (total == null) {
      ultimoConteoEntregados.current = null;
      return;
    }

    const anterior = ultimoConteoEntregados.current;
    if (anterior && anterior.idSimulacion === idSimulacion && total > anterior.total) {
      pedidosMap.recargar();
    }
    ultimoConteoEntregados.current = { idSimulacion, total };
  }, [snapshot?.idSimulacion, snapshot?.pedidos?.entregados, pedidosMap.recargar]);
  const criticidad = useConsulta(s => corrida
    ? apiFetch<Criticidad>('/api/pedidos/criticidad', { autenticar: false, senal: s })
    : Promise.resolve({ idSimulacion: null, relojSimulado: null, pedido: null }),
    `criticidad-${snapshot?.idSimulacion}-${snapshot?.estado}`, activa ? 8_000 : null);
  const bloqueosActivos = useMemo(() => {
    if (!corrida || !snapshot?.relojSimulado) return [];
    const instante = snapshot.relojSimulado.slice(0, 19);
    return (bloqueos.datos ?? []).filter((b) =>
      b.estado !== 'CANCELADO' && b.inicio.slice(0, 19) <= instante && instante < b.fin.slice(0, 19)
    );
  }, [bloqueos.datos, corrida, snapshot?.relojSimulado]);

  // Esc cancela la selección y el resaltado del envío.
  useEffect(() => {
    const alTeclear = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return;
      setSeleccion(null);
      setPedidoResaltado(null);
    };
    window.addEventListener('keydown', alTeclear);
    return () => window.removeEventListener('keydown', alTeclear);
  }, []);

  useEffect(() => setPedidoResaltado(null), [snapshot?.idSimulacion]);

  // Si la unidad seleccionada desaparece del snapshot, se mantiene: el panel lo explica.
  const vehiculos: VehiculoSnapshot[] = snapshot?.vehiculos ?? SIN_VEHICULOS;

  const vehiculosVisibles = useMemo(() => vehiculos.filter(vehiculoVisible), [vehiculos, vehiculoVisible]);
  const almacenesVisibles = useMemo(() => (almacenes.datos ?? SIN_ALMACENES)
    .filter(a => esAlmacenVisible(a, filtros.semaforoAlmacenes)), [almacenes.datos, filtros.semaforoAlmacenes]);

  if (!snapshot) {
    return (
      <div className="flex-1 flex items-center justify-center p-6">
        {errorEstado ? (
          <div className="max-w-lg w-full space-y-3">
            <ErrorCarga
              titulo="No se pudo obtener el estado de la simulación"
              error={errorEstado}
              reintentar={() => window.location.reload()}
            />
            <Nota>
              No hay datos de simulación disponibles todavía. El mapa se mostrará cuando se recupere la conexión.
            </Nota>
          </div>
        ) : (
          <Cargando texto="Conectando con SisRap…" />
        )}
      </div>
    );
  }

  const dimensiones = useMemo(
    () => mapa.datos ? { anchoKm: mapa.datos.anchoKm, altoKm: mapa.datos.altoKm } : CIUDAD_ENUNCIADO,
    [mapa.datos?.anchoKm, mapa.datos?.altoKm]
  );

  return (
    <div className="flex-1 flex min-h-0 relative">
      {/* Panel izquierdo: parámetros */}
      <PanelLateral
          lado="izq"
          titulo="Control de la operación"
          colapsado={izqColapsado}
          alternar={() => setIzqColapsado((v) => !v)}
      >
        <PanelParametros
            snapshot={snapshot}
            almacenes={almacenes.datos}
            errorAlmacenes={almacenes.error}
            recargarAlmacenes={almacenes.recargar}
            pedirDetener={() => setConfirmarDetener(true)}
            seleccionarVehiculo={(id) => alternarSeleccion({ tipo: 'vehiculo', id })}
            pedidos={pedidosMap.datos ?? SIN_PEDIDOS}
            seleccion={seleccion}
            alSeleccionar={alternarSeleccion}
            pedidoResaltado={pedidoResaltado}
            alResaltarPedido={setPedidoResaltado}
            filtros={filtros}
            vehiculosVisibles={vehiculosVisibles}
            onToggleTipoVehiculo={(tipo) => { setSeleccion(null); toggleTipoVehiculo(tipo); }}
            onToggleSemaforoVehiculo={(s) => { setSeleccion(null); toggleSemaforo('semaforoVehiculos', s); }}
            onToggleSemaforoAlmacen={(s) => { setSeleccion(null); toggleSemaforo('semaforoAlmacenes', s); }}
        />
      </PanelLateral>




      {/* Mapa */}
      <main className="flex-1 min-w-0 flex flex-col relative">
        <Banners
          snapshot={snapshot}
          datosVigentes={datosVigentes}
          recibidoEn={recibidoEn}
          errorMapa={mapa.error}
          errorBloqueos={bloqueos.error}
        />
        <div className="relative flex-1 min-h-0">
          <MapaCiudad
            dimensiones={dimensiones}
            almacenes={almacenesVisibles}
            vehiculos={vehiculosVisibles}
            vehiculoVisible={vehiculoVisible}
            corridaId={snapshot.idSimulacion}
            pedidos={pedidosMap.datos ?? SIN_PEDIDOS}
            bloqueos={bloqueosActivos}
            seleccion={seleccion}
            alSeleccionar={alternarSeleccion}
            atenuado={corrida && !datosVigentes}
            animar={snapshot.estado === 'EJECUTANDO'}
            rutasDestacadas={rutasDestacadas}
          />
          {pedidoResaltado != null && (
            <button
              onClick={() => setPedidoResaltado(null)}
              className="absolute left-1/2 -translate-x-1/2 bottom-2.5 z-10 bg-panel/95 border border-mint rounded px-2.5 py-1 text-xs text-texto"
            >
              {rutasDestacadas.length > 0
                ? `Envío #${pedidoResaltado} resaltado. Clic para quitar`
                : `Envío #${pedidoResaltado} sin ruta todavía. Clic para quitar`}
            </button>
          )}
          {seleccion && (
            <PanelDetalle
              seleccion={seleccion}
              vehiculos={vehiculos}
              pedidos={pedidosMap.datos ?? SIN_PEDIDOS}
              catalogo={flota.datos}
              almacenes={almacenes.datos ?? SIN_ALMACENES}
              alSeleccionar={alternarSeleccion}
            />
          )}
        </div>
      </main>

      {/* Panel derecho: indicadores */}
      <PanelLateral
        lado="der"
        titulo="Indicadores"
        colapsado={derColapsado}
        alternar={() => setDerColapsado((v) => !v)}
      >
        <PanelIndicadores
          flota={flota.datos}
          errorFlota={flota.error}
          recargarFlota={flota.recargar}
          snapshot={snapshot}
          bloqueosCargados={bloqueos.datos != null}
          criticidad={criticidad.datos?.idSimulacion === snapshot.idSimulacion ? criticidad.datos : null}
          errorCriticidad={criticidad.error}
          recargarCriticidad={criticidad.recargar}
        />
      </PanelLateral>

      <Modal isOpen={confirmarDetener} onClose={() => setConfirmarDetener(false)} titulo="Detener la corrida">
        <p className="text-sm text-texto">
          La corrida terminará para todos los dispositivos que la están viendo. Esta acción no se puede deshacer.
        </p>
        <div className="flex justify-end gap-2">
          <Boton variant="secundario" onClick={() => setConfirmarDetener(false)}>
            Cancelar
          </Boton>
          <Boton
            variant="peligro"
            icono={<IconoDetener tamano={14} />}
            disabled={sim.accionEnCurso === 'DETENER'}
            disabledReason="Solicitud de detención en curso."
            onClick={async () => {
              await sim.detener();
              setConfirmarDetener(false);
            }}
          >
            Detener corrida
          </Boton>
        </div>
      </Modal>
    </div>
  );
}

// ---------------------------------------------------------------------------
// Estructura
// ---------------------------------------------------------------------------

function PanelLateral({
  lado,
  titulo,
  colapsado,
  alternar,
  children,
}: {
  lado: 'izq' | 'der';
  titulo: string;
  colapsado: boolean;
  alternar: () => void;
  children: ReactNode;
}) {
  const borde = lado === 'izq' ? 'border-r' : 'border-l';
  const [ancho, setAncho] = usePreferencia(`sisrap.panel-${lado}.ancho`, ANCHO_PANEL_INICIAL[lado], anchoPanelValido);
  const Flecha = (lado === 'izq') !== colapsado ? IconoChevronIzq : IconoChevronDer;
  return (
    <aside
      className={`relative bg-panel border-borde ${borde} flex flex-col min-h-0 shrink-0 ${colapsado ? 'w-[34px]' : ''}`}
      style={colapsado ? undefined : { width: ancho, maxWidth: `max(${ANCHO_PANEL_MINIMO}px, ${ANCHO_PANEL_MAXIMO_VW}vw)` }}
      aria-label={titulo}
    >
      {!colapsado && <BordePanel lado={lado} titulo={titulo} ancho={ancho} alCambiar={setAncho} />}
      <div className={`flex items-center px-2 py-2 border-b border-borde ${colapsado ? 'justify-center border-b-0' : 'justify-between'}`}>
        {!colapsado && <h2 className="text-xs uppercase tracking-wider text-texto2 font-semibold pl-1">{titulo}</h2>}
        <button
          onClick={alternar}
          className={`w-6 h-6 flex items-center justify-center rounded border ${colapsado ? 'border-mint text-mint' : 'border-borde text-texto2 hover:text-texto'}`}
          aria-label={colapsado ? `Mostrar ${titulo.toLowerCase()}` : `Ocultar ${titulo.toLowerCase()}`}
          aria-expanded={!colapsado}
          title={colapsado ? `Mostrar ${titulo.toLowerCase()}` : `Ocultar ${titulo.toLowerCase()}`}
        >
          <Flecha tamano={14} />
        </button>
      </div>
      {!colapsado && <div className="flex-1 min-h-0 overflow-y-auto p-3 space-y-3 text-xs">{children}</div>}
    </aside>
  );
}

function anchoPanelValido(valor: unknown): boolean {
  return typeof valor === 'number' && valor >= ANCHO_PANEL_MINIMO;
}

/** Borde interior del panel: arrastrarlo cambia su ancho y el mapa ocupa lo que queda. */
function BordePanel({ lado, titulo, ancho, alCambiar }: {
  lado: 'izq' | 'der';
  titulo: string;
  ancho: number;
  alCambiar: (ancho: number) => void;
}) {
  const arrastre = useRef<{ x: number; ancho: number } | null>(null);

  const alMover = (e: PointerEvent<HTMLDivElement>) => {
    if (!arrastre.current) return;
    const delta = e.clientX - arrastre.current.x;
    const deseado = arrastre.current.ancho + (lado === 'izq' ? delta : -delta);
    const maximo = Math.max(ANCHO_PANEL_MINIMO, (window.innerWidth * ANCHO_PANEL_MAXIMO_VW) / 100);
    alCambiar(Math.round(Math.min(maximo, Math.max(ANCHO_PANEL_MINIMO, deseado))));
  };

  return (
    <div
      role="separator"
      aria-orientation="vertical"
      aria-label={`Cambiar el ancho de ${titulo.toLowerCase()}`}
      title="Arrastrar para cambiar el ancho"
      onPointerDown={(e) => {
        e.preventDefault();
        e.currentTarget.setPointerCapture(e.pointerId);
        arrastre.current = { x: e.clientX, ancho };
      }}
      onPointerMove={alMover}
      onLostPointerCapture={() => { arrastre.current = null; }}
      className={`absolute top-0 bottom-0 z-30 w-2 cursor-col-resize touch-none hover:bg-mint/40 active:bg-mint/60 ${
        lado === 'izq' ? '-right-1' : '-left-1'
      }`}
    />
  );
}

function Bloque({
  titulo,
  children,
  aclaracion,
  className = '',
  contenidoClassName = '',
}: {
  titulo: string;
  children: ReactNode;
  aclaracion?: string;
  className?: string;
  contenidoClassName?: string;
}) {
  return (
    <section className={`bg-panel2 border border-borde rounded-lg p-3 ${className}`}>
      <h3 className="shrink-0 text-sm text-texto font-semibold mb-2">{titulo}</h3>
      {aclaracion && <p className="shrink-0 text-sm text-texto2 -mt-1 mb-2 leading-relaxed">{aclaracion}</p>}
      {contenidoClassName ? <div className={contenidoClassName}>{children}</div> : children}
    </section>
  );
}

function Fila({ k, v, mono = true, claseValor = '' }: { k: ReactNode; v: ReactNode; mono?: boolean; claseValor?: string }) {
  const noDisp = v === NO_DISPONIBLE;
  return (
    <div className="flex justify-between items-baseline gap-3 py-0.5">
      <span className="text-texto2">{k}</span>
      <span className={`${mono && !noDisp ? 'font-mono' : ''} ${noDisp ? 'text-texto2 italic' : 'text-texto'} text-[13px] text-right ${claseValor}`}>
        {v}
      </span>
    </div>
  );
}

// ---------------------------------------------------------------------------
// Banners sobre el mapa
// ---------------------------------------------------------------------------

function Banners({
  snapshot,
  datosVigentes,
  recibidoEn,
  errorMapa,
  errorBloqueos,
}: {
  snapshot: SnapshotSimulacion;
  datosVigentes: boolean;
  recibidoEn: number | null;
  errorMapa: string | null;
  errorBloqueos: string | null;
}) {
  const { aviso, cerrarAviso } = useSimulacion();
  const resultado = tipoResultado(snapshot);
  const corrida = hayCorrida(snapshot);

  return (
    <div className="shrink-0 flex flex-col">
      {aviso && (
        <div
          role="status"
          className={`flex items-start gap-2 px-4 py-2 text-xs border-b ${
            aviso.tipo === 'error' ? 'bg-rojo/10 border-rojo/60 text-texto' : 'bg-azul/10 border-azul/60 text-texto'
          }`}
        >
          <span className={aviso.tipo === 'error' ? 'text-rojo' : 'text-azul'}>
            <IconoInfo tamano={16} />
          </span>
          <p className="flex-1">{aviso.texto}</p>
          <button onClick={cerrarAviso} aria-label="Cerrar aviso" className="text-texto2 hover:text-texto">
            <IconoCerrar tamano={14} />
          </button>
        </div>
      )}

      {corrida && !datosVigentes && (
        <div role="alert" className="flex items-center gap-2 px-4 py-2 text-xs bg-ambar/10 border-b border-ambar text-texto">
          <span className="text-ambar">
            <IconoAlerta tamano={16} />
          </span>
          <p>
            <b className="text-ambar">Conexión en tiempo real perdida.</b> Se muestra el último estado recibido a las{' '}
            <span className="font-mono">{horaNavegador(recibidoEn)}</span> (hora de este dispositivo); puede no estar
            vigente. Reconectando automáticamente…
          </p>
        </div>
      )}

      {!corrida && (
        <div className="flex flex-wrap items-center gap-3 px-4 py-2 text-xs bg-panel2 border-b border-borde text-texto">
          <span className="text-texto2">
            <IconoInfo tamano={16} />
          </span>
          <p className="flex-1">No hay una corrida en curso. El mapa muestra la ciudad y los almacenes.</p>
          <Boton variant="secundario" className="text-xs py-1" onClick={() => navegar({ nombre: 'selector' })}>
            Elegir escenario
          </Boton>
        </div>
      )}

      {resultado && <BannerResultado tipo={resultado} snapshot={snapshot} />}

      {(errorMapa || errorBloqueos) && (
        <div className="px-4 py-1.5 text-[11px] bg-panel border-b border-borde text-texto2 flex flex-col gap-0.5">
          {errorMapa && (
            <span>
              <b className="text-ambar">No se pudo cargar el mapa:</b> se muestra temporalmente la retícula de 70 × 50 km. {errorMapa}
            </span>
          )}
          {errorBloqueos && (
            <span>
              <b className="text-ambar">Bloqueos no disponibles:</b> {errorBloqueos}
            </span>
          )}
        </div>
      )}
    </div>
  );
}

function BannerResultado({ tipo, snapshot }: { tipo: NonNullable<ReturnType<typeof tipoResultado>>; snapshot: SnapshotSimulacion }) {
  const conf = {
    COLAPSO: {
      clase: 'bg-rojo/15 border-rojo text-rojo',
      icono: <IconoColapso tamano={18} />,
      titulo: 'COLAPSO LOGÍSTICO',
      texto: 'Un pedido no se entregó dentro de su plazo.',
    },
    COMPLETADA_CON_INCIDENCIAS: {
      clase: 'bg-rojo/15 border-rojo text-rojo',
      icono: <IconoColapso tamano={18} />,
      titulo: 'JORNADA COMPLETADA CON INCUMPLIMIENTOS',
      texto: 'El período terminó; durante la jornada se detectó al menos un vencimiento.',
    },
    COMPLETADA: {
      clase: 'bg-mint/10 border-mint text-mint',
      icono: <IconoCorrecto tamano={18} />,
      titulo: 'CORRIDA COMPLETADA',
      texto: 'El escenario alcanzó su condición de término sin incumplimientos.',
    },
    ERROR: {
      clase: 'bg-ambar/10 border-ambar text-ambar',
      icono: <IconoAlerta tamano={18} />,
      titulo: 'DETENIDA POR ERROR O FALTA DE DATOS',
      texto: snapshot.mensaje ?? 'No se informó la causa.',
    },
    DETENIDA_MANUAL: {
      clase: 'bg-panel2 border-texto2 text-texto',
      icono: <IconoDetener tamano={16} />,
      titulo: 'CORRIDA DETENIDA',
      texto: 'La sesión controladora detuvo la corrida.',
    },
  }[tipo];
  return (
    <div className={`flex flex-wrap items-center gap-3 px-4 py-2 border-b ${conf.clase}`} role="status">
      {conf.icono}
      <p className="text-sm font-bold tracking-wide">{conf.titulo}</p>
      <p className="text-xs text-texto flex-1 min-w-[200px]">
        {conf.texto} Reloj al detenerse: <span className="font-mono">{formatoFechaHora(snapshot.relojSimulado)}</span>.
      </p>
      <Boton variant="secundario" className="text-xs py-1" onClick={() => navegar({ nombre: 'resultado' })}>
        Ver resultado
      </Boton>
    </div>
  );
}

// ---------------------------------------------------------------------------
// Panel izquierdo
// ---------------------------------------------------------------------------


function PanelParametros({
                           snapshot,
                           almacenes,
                           errorAlmacenes,
                           recargarAlmacenes,
                           pedirDetener,
                           seleccionarVehiculo,
                           pedidos = [],
                           seleccion = null,
                           alSeleccionar,
                           pedidoResaltado,
                           alResaltarPedido,
                           filtros,
                           vehiculosVisibles,
                           onToggleTipoVehiculo,
                           onToggleSemaforoVehiculo,
                           onToggleSemaforoAlmacen,
                         }: {
  snapshot: SnapshotSimulacion;
  almacenes: AlmacenOperativo[] | null;
  errorAlmacenes: string | null;
  recargarAlmacenes: () => void;
  pedirDetener: () => void;
  seleccionarVehiculo: (id: string) => void;
  pedidos?: PedidoOperativo[];
  seleccion?: Seleccion;
  alSeleccionar?: (s: Seleccion) => void;
  pedidoResaltado: number | null;
  alResaltarPedido: (idPedido: number | null) => void;
  filtros: FiltrosOperacion;
  vehiculosVisibles: VehiculoSnapshot[];
  onToggleTipoVehiculo: (tipo: TipoVehiculo) => void;
  onToggleSemaforoVehiculo: (estado: SemaforoFiltro) => void;
  onToggleSemaforoAlmacen: (estado: SemaforoFiltro) => void;
}) {
  const { rol, accionEnCurso } = useSimulacion();
  const fechaReloj = snapshot.relojSimulado?.slice(0, 10) ?? null;
  const activa = corridaActiva(snapshot);
  const esc = snapshot.escenario ? ESCENARIOS[snapshot.escenario] : null;

  return (
      <>
        <Bloque titulo="Control">
          {rol === 'CONTROLADOR' ? (
              <div className="space-y-2">
                <p className="text-texto2 leading-snug">Esta sesión inició la corrida y es la única que puede detenerla.</p>
                <Boton
                    variant="peligro"
                    icono={<IconoDetener tamano={14} />}
                    onClick={pedirDetener}
                    disabled={accionEnCurso === 'DETENER'}
                    disabledReason="Solicitud de detención en curso."
                    className="w-full"
                >
                  Detener corrida
                </Boton>
              </div>
          ) : rol === 'OBSERVADOR' ? (
              <p className="text-texto2 leading-snug">
                Modo <b className="text-azul">observador</b>: otra sesión controla esta corrida. Usted ve el mismo estado en
                tiempo real, sin controles.
              </p>
          ) : (
              <p className="text-texto2 leading-snug">
                No hay una corrida activa. Puede iniciar una desde{' '}
                <button className="text-azul underline" onClick={() => navegar({ nombre: 'selector' })}>
                  el selector de escenario
                </button>
                .
              </p>
          )}
          {snapshot.estado === 'PAUSADA' && (
              <Nota tono="aviso" className="mt-2">
                La corrida está pausada. Esta pantalla se mantiene en modo de consulta.
              </Nota>
          )}
        </Bloque>

        <Bloque titulo="Corrida">
          <Fila k="Escenario" v={esc ? esc.titulo : NO_DISPONIBLE} mono={false} />
          <Fila k="Término" v={esc ? esc.condicionTermino : NO_DISPONIBLE} mono={false} claseValor="max-w-[170px]" />
          <Fila k="Inicio" v={formatoFechaHora(snapshot.fechaHoraInicio)} />
          <Fila
              k="Fin"
              v={
                snapshot.escenario
                    ? formatoFechaHora(snapshot.fechaHoraFin)
                    : NO_DISPONIBLE
              }
              mono={!!snapshot.escenario}
          />

        </Bloque>



          {/* BOTONERAS DE FILTRADO D05 Y D06 */}
          {filtros && (
              <div className="mt-3 bg-panel2/80 border border-borde p-2 rounded-md space-y-2 text-xs">
                {/* D05: Tipo de vehículo */}
                <div>
                  <span className="text-[10px] font-bold text-texto2 block mb-1">Filtrar por tipo:</span>
                  <div className="flex gap-1">
                    {(['AUTO', 'MOTO', 'BICICLETA'] as TipoVehiculo[]).map((tipo) => {
                      const activo = filtros.tiposVehiculo.includes(tipo);
                      return (
                          <button
                              key={tipo}
                              aria-pressed={activo}
                              type="button"
                              onClick={() => onToggleTipoVehiculo(tipo)}
                              className={`flex-1 py-1 rounded text-[10px] font-semibold border transition-colors ${
                                  activo ? 'bg-azul border-azul text-white' : 'bg-panel border-borde text-texto2 hover:bg-panel2'
                              }`}
                          >
                            {tipo === 'AUTO' ? 'Auto' : tipo === 'MOTO' ? 'Moto' : 'Bicicleta'}
                          </button>
                      );
                    })}
                  </div>
                </div>

                {/* D06: Estado de Carga */}
                <div>
                  <span className="text-[10px] font-bold text-texto2 block mb-1">Estado de carga:</span>
                  <div className="flex gap-1">
                    {[
                      { id: 'VERDE', label: 'Baja', color: 'text-mint', fondoActivo: 'bg-mint/10' },
                      { id: 'AMARILLO', label: 'Media', color: 'text-ambar', fondoActivo: 'bg-ambar/10' },
                      { id: 'ROJO', label: 'Alta', color: 'text-rojo', fondoActivo: 'bg-rojo/10' },
                      { id: 'VACIO', label: 'Vacío', color: 'text-texto2', fondoActivo: 'bg-panel2' },
                    ].map((item) => {
                      const activo = filtros.semaforoVehiculos.includes(item.id as SemaforoFiltro);
                      return (
                          <button
                              key={item.id}
                              aria-pressed={activo}
                              type="button"
                              onClick={() => onToggleSemaforoVehiculo(item.id as SemaforoFiltro)}
                              className={`flex-1 flex items-center justify-center py-1 rounded text-[10px] font-semibold border transition-colors ${item.color} ${
                                  activo
                                    ? `${item.fondoActivo} border-current shadow-sm`
                                    : 'bg-panel border-borde hover:bg-panel2'
                              }`}
                          >
                            {item.label}
                          </button>
                      );
                    })}
                  </div>
                </div>
              </div>
          )}

        {snapshot.vehiculos.length > 0 && (
            <Bloque
              titulo="Vehículos"
              aclaracion="Selecciona un vehículo para ver su ubicación y detalle."
              className="h-[490px] min-h-[490px] max-h-[490px] shrink-0 flex flex-col overflow-hidden"
              contenidoClassName="flex-1 min-h-0 overflow-hidden"
            >
              <ListaVehiculos
                  vehiculos={vehiculosVisibles}
                  vehiculosGlobales={snapshot.vehiculos}
                  fechaReloj={fechaReloj}
                  {...{ reloj: snapshot.relojSimulado }}
                  idSeleccionado={seleccion?.tipo === 'vehiculo' ? seleccion.id : null}
                  alSeleccionar={seleccionarVehiculo}
              />
            </Bloque>
        )}

        <Bloque
          titulo="Envíos"
          aclaracion="Clic en un envío para resaltar en el mapa la ruta de cada unidad."
          className="h-[530px] min-h-[530px] max-h-[530px] shrink-0 flex flex-col overflow-hidden"
          contenidoClassName="flex-1 min-h-0 overflow-hidden"
        >
          <ListaEnvios
              idSimulacion={snapshot.idSimulacion}
              estadoCorrida={snapshot.estado}
              activa={activa}
              fechaReloj={fechaReloj}
              pedidoResaltado={pedidoResaltado}
              alResaltar={alResaltarPedido}
          />
        </Bloque>

        <Bloque titulo="Almacenes">
          {errorAlmacenes && !almacenes ? (
              <ErrorCarga titulo="No se pudieron leer los almacenes" error={errorAlmacenes} reintentar={recargarAlmacenes} />
          ) : !almacenes ? (
              <Cargando />
          ) : (
              <ListaAlmacenes
                  almacenes={almacenes}
                  pedidos={pedidos}
                  relojSimulado={snapshot.relojSimulado}
                  seleccion={seleccion}
                  alSeleccionar={(s) => alSeleccionar?.(s)}
                  semaforoAlmacenes={filtros.semaforoAlmacenes}
                  onToggleSemaforoAlmacen={onToggleSemaforoAlmacen}
              />
          )}
        </Bloque>
      </>
  );
}





// ---------------------------------------------------------------------------
// Panel derecho
// ---------------------------------------------------------------------------

function PanelIndicadores({
  flota,
  errorFlota,
  recargarFlota,
  snapshot,
  bloqueosCargados,
  criticidad,
  errorCriticidad,
  recargarCriticidad,
}: {
  flota: VehiculoOperativo[] | null;
  errorFlota: string | null;
  recargarFlota: () => void;
  snapshot: SnapshotSimulacion;
  bloqueosCargados: boolean;
  criticidad: Criticidad | null;
  errorCriticidad: string | null;
  recargarCriticidad: () => void;
}) {
  const p = snapshot.pedidos;
  const relojMs = criticidad?.relojSimulado ? Date.parse(criticidad.relojSimulado) : NaN;
  const pedido = criticidad?.pedido;
  const critico = pedido ? { id: pedido.idPedido,
    restante: (Date.parse(pedido.fechaLlegada) + pedido.horasLimite * 3_600_000 - relojMs) / 60_000 } : null;
  const colapso = enColapso(snapshot);
  const corrida = hayCorrida(snapshot);

  const porTipo = ORDEN_TIPOS.map((t) => {
    const lista = snapshot.vehiculos.filter((v) => tipoDesdeCodigo(v.idVehiculo) === t);
    return {
      tipo: t,
      total: lista.length,
      enRuta: lista.filter((v) => v.estado === 'EN_RUTA' || v.estado === 'RETORNANDO_ALMACEN').length,
      averiadas: lista.filter((v) => estaAveriado(v.estado)).length,
      mantenimiento: lista.filter((v) => estaEnMantenimiento(v.estado)).length,
    };
  });


  return (
    <>
      {colapso && <section className="rounded-lg border border-rojo bg-rojo/10 p-3" aria-live="polite">
        <h3 className="text-sm font-semibold text-rojo mb-2">Situación</h3>
          <div className="flex items-start gap-2 text-rojo">
            <IconoColapso tamano={22} />
            <div>
              <p className="font-bold text-sm">{snapshot.escenario === 'COLAPSO_LOGISTICO' ? 'Colapso logístico' : 'Incumplimiento de plazo registrado'}</p>
              <p className="text-texto text-xs">
                <span className="font-mono">{p.retrasados}</span> incumplimiento(s) acumulado(s), de los cuales <span className="font-mono">{p.retrasadosSinEntregar ?? p.retrasados}</span> todavía no se entregaron.
                {snapshot.escenario !== 'COLAPSO_LOGISTICO' ? ' La corrida continúa hasta el final del período.' : ' Este escenario termina al primer incumplimiento.'}
              </p>
            </div>
          </div>
      </section>}

      <Bloque titulo="Pedidos del periodo" aclaracion="Resumen actualizado de la corrida.">
        <div className="grid grid-cols-2 gap-2 mb-2">
          <Cifra etiqueta="Entregados" valor={p.entregados} clase="text-mint" />
          <Cifra etiqueta="En ruta" valor={p.enRuta} clase="text-azul" />
        </div>
        <Fila k="Pendientes" v={formatoEntero(p.pendientes)} />
        <Fila k="Reasignados" v={formatoEntero(p.reasignados)} />
        <Fila k="Ingresados hasta ahora" v={formatoEntero(Math.max(0, p.total - p.futuros))} />
        <div className="border-t border-borde mt-1.5 pt-1.5">
          <Fila k="Total previsto del periodo" v={formatoEntero(p.total)} />
        </div>
      </Bloque>


      <Bloque titulo="Pedido de mayor criticidad">
        {errorCriticidad ? <ErrorCarga titulo="No se pudo consultar la criticidad" error={errorCriticidad} reintentar={recargarCriticidad} /> :
          !criticidad && corrida ? <Cargando texto="Consultando pedidos activos…" /> :
          critico ? <>
            <Fila k="Pedido" v={`#${critico.id}`} />
            <Fila k="Tiempo hasta su plazo" v={`${Math.round(critico.restante)} min`} claseValor={critico.restante < 0 ? '!text-rojo' : critico.restante < 120 ? '!text-ambar' : '!text-mint'} />
            <button className="text-xs text-azul underline mt-2" onClick={() => navegar({ nombre: 'mantenimiento', pestana: 'pedidos' })}>Ver todos los pedidos</button>
          </> : <p className="text-xs text-texto2">No hay pedidos activos con plazo pendiente.</p>}
      </Bloque>

      <Bloque titulo="Estado de la flota">
        <table className="w-full text-xs">
          <thead>
            <tr className="text-texto2 text-right">
              <th className="text-left font-semibold pb-1">Tipo</th>
              <th className="font-semibold pb-1">En ruta</th>
              <th className="font-semibold pb-1" title="Averiadas">Aver.</th>
              <th className="font-semibold pb-1" title="En mantenimiento">Mant.</th>
            </tr>
          </thead>
          <tbody>
            {porTipo.map((f) => (
              <tr key={f.tipo} className="text-right">
                <td className="text-left py-0.5 text-texto">{ETIQUETA_TIPO_PLURAL[f.tipo as TipoVehiculo]}</td>
                <td className="font-mono text-texto">
                  {f.enRuta} / {f.total}
                </td>
                <td className={`font-mono ${f.averiadas ? 'text-ambar' : 'text-texto'}`}>{f.averiadas}</td>
                <td className={`font-mono ${f.mantenimiento ? 'text-[#38bdf8]' : 'text-texto'}`}>{f.mantenimiento}</td>
              </tr>
            ))}
          </tbody>
        </table>
        <div className="border-t border-borde mt-2 pt-1.5">
          <Fila k="Distancia recorrida" v={snapshot.indicadores ? `${formatoDecimal(snapshot.indicadores.distanciaRecorridaKm)} km` : NO_DISPONIBLE} />
          <Fila k="Costo acumulado" v={snapshot.indicadores ? `S/ ${formatoDecimal(snapshot.indicadores.costoTransporteAcumuladoSoles)}` : NO_DISPONIBLE} />
        </div>
      </Bloque>


      <Bloque
            titulo="Composición de la flota"
        >
          {errorFlota && !flota ? (
              <ErrorCarga titulo="No se pudo leer la flota" error={errorFlota} reintentar={recargarFlota} />
          ) : !flota ? (
              <Cargando />
          ) : (
              <table className="w-full text-xs">
                <thead>
                <tr className="text-texto2 text-right">
                  <th className="text-left font-semibold pb-1">Tipo</th>
                  <th className="font-semibold pb-1">Cant.</th>
                  <th className="font-semibold pb-1">Paq.</th>
                  <th className="font-semibold pb-1">km/h</th>
                  <th className="font-semibold pb-1">S/ km</th>
                </tr>
                </thead>
                <tbody>
                {ORDEN_TIPOS.map((t) => {
                  const lista = flota.filter((v) => tipoDesdeCodigo(v.idVehiculo) === t);
                  const m = lista[0];
                  return (
                      <tr key={t} className="text-right">
                        <td className="text-left py-0.5">
                      <span className="inline-flex items-center gap-1 text-texto">
                        <IconoMapaSvg forma={t === 'AUTO' ? 'auto' : t === 'MOTO' ? 'moto' : 'bicicleta'} color={COLOR_TIPO[t]} tamano={18} />
                        {ETIQUETA_TIPO_PLURAL[t]}
                      </span>
                        </td>
                        <td className="font-mono text-texto">{lista.length}</td>
                        <td className="font-mono text-texto">{m ? m.capacidadPaquetes : '—'}</td>
                        <td className="font-mono text-texto">{m ? m.velocidadKmh : '—'}</td>
                        <td className="font-mono text-texto">{m ? formatoSoles(m.costoPorKm).replace('S/ ', '') : '—'}</td>
                      </tr>
                  );
                })}
                </tbody>
              </table>
          )}
        </Bloque>

      <Bloque titulo="Incidencias">
        <Fila k="Bloqueos activos" v={formatoEntero(snapshot.bloqueosActivos)} />
        {!bloqueosCargados && corrida && <p className="text-[11px] text-texto2">Cargando el trazado de los bloqueos…</p>}
        <div className="flex flex-wrap gap-2 mt-2">
          <button className="text-azul underline text-xs" onClick={() => navegar({ nombre: 'mantenimiento', pestana: 'bloqueos' })}>Gestionar bloqueos</button>
          <button className="text-azul underline text-xs" onClick={() => navegar({ nombre: 'mantenimiento', pestana: 'vehiculos' })}>Averías y mantenimientos</button>
        </div>
      </Bloque>
    </>
  );
}

function Cifra({ etiqueta, valor, clase }: { etiqueta: string; valor: number; clase: string }) {
  return (
    <div className="bg-bg border border-borde rounded-md px-2 py-1.5">
      <div className="text-[11px] text-texto2">{etiqueta}</div>
      <div className={`font-mono text-2xl font-bold ${clase}`}>{formatoEntero(valor)}</div>
    </div>
  );
}
