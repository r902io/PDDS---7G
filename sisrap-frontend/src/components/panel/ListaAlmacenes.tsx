import { useEffect, useMemo, useRef, useState } from 'react';
import type { AlmacenOperativo, PedidoOperativo, SemaforoFiltro } from '../../types/api';
import { useRangosAlmacenes } from '../../estado/SemaforoVehiculos';
import type { Seleccion } from '../../hooks/useMapaOperacion';
import { clasificarAlmacen, esAlmacenVisible, esIlimitado } from '../../utilitarios/almacenes';
import { formatoEntero } from '../../utilitarios/formato';
import { COLOR_SEMAFORO, NOMBRE_NIVEL } from '../../utilitarios/semaforo';
import { desplazarEnLista } from '../../utilitarios/desplazar';
import { AvisoOculto } from './AvisoOculto';
import { BotonesSemaforo } from './BotonesSemaforo';

type Categoria = 'POR_SALIR' | 'ENTREGADOS' | 'TRANSITO';
type Grupo = { pedidos: PedidoOperativo[]; paquetes: number };
type Metricas = Record<Categoria, Grupo>;

const HORIZONTES = [4, 8, 12, 24];
const TAMANO_PAGINA_DETALLE = 40;

const CATEGORIAS: Array<{ id: Categoria; clase: string; corto: (horas: number) => string; titulo: (horas: number) => string }> = [
  { id: 'POR_SALIR', clase: 'text-ambar', corto: (h) => `Por salir (+${h} h)`, titulo: (h) => `Por salir en las próximas ${h} h` },
  { id: 'ENTREGADOS', clase: 'text-mint', corto: (h) => `Entregados (−${h} h)`, titulo: (h) => `Entregados en las últimas ${h} h` },
  { id: 'TRANSITO', clase: 'text-azul', corto: () => 'En tránsito', titulo: () => 'En tránsito' },
];

const sinPedidos = (): Metricas => ({
  POR_SALIR: { pedidos: [], paquetes: 0 },
  ENTREGADOS: { pedidos: [], paquetes: 0 },
  TRANSITO: { pedidos: [], paquetes: 0 },
});
const METRICAS_VACIAS = sinPedidos();

const claveUbicacion = (x: number, y: number) => `${x},${y}`;
/** Fechas sin zona llevadas a un mismo eje numérico. */
const instante = (iso: string) => Date.parse(iso.endsWith('Z') ? iso : `${iso}Z`);

interface Props {
  almacenes: AlmacenOperativo[];
  pedidos: PedidoOperativo[];
  relojSimulado: string | null;
  seleccion: Seleccion;
  alSeleccionar: (s: Seleccion) => void;
  /** Niveles visibles: es el mismo filtro que el de la ventana del mapa. */
  niveles: SemaforoFiltro[];
  alternarNivel: (nivel: SemaforoFiltro) => void;
  /** Cambia con cada selección hecha en el mapa: la lista va hasta la tarjeta de ese almacén. */
  seleccionDelMapa: number;
}

export function ListaAlmacenes({ almacenes, pedidos, relojSimulado, seleccion, alSeleccionar, niveles, alternarNivel, seleccionDelMapa }: Props) {
  const rangos = useRangosAlmacenes();
  const [busqueda, setBusqueda] = useState('');
  const [tipo, setTipo] = useState<'TODOS' | AlmacenOperativo['tipo']>('TODOS');
  const [horas, setHoras] = useState(12);
  const [detalle, setDetalle] = useState<{ idAlmacen: string; categoria: Categoria } | null>(null);

  const visibles = useMemo(() => almacenes.filter((a) =>
    a.nombre.toLowerCase().includes(busqueda.trim().toLowerCase())
      && (tipo === 'TODOS' || a.tipo === tipo)
      && esAlmacenVisible(a, niveles, rangos)
  ), [almacenes, busqueda, tipo, niveles, rangos]);

  const tarjeta = useRef<HTMLLIElement | null>(null);
  const [vecesMostrado, setVecesMostrado] = useState(0);
  useEffect(() => {
    desplazarEnLista(tarjeta.current?.closest<HTMLElement>('[data-desplazable]') ?? null, tarjeta.current);
  }, [seleccionDelMapa, vecesMostrado]);
  const idSeleccionado = seleccion?.tipo === 'almacen' ? seleccion.id : null;
  const oculto = idSeleccionado != null && !visibles.some((a) => a.idAlmacen === idSeleccionado)
    ? almacenes.find((a) => a.idAlmacen === idSeleccionado) : undefined;

  const ahora = relojSimulado ? instante(relojSimulado) : null;
  const metricas = useMemo(() => agruparPedidos(pedidos, ahora, horas), [pedidos, ahora, horas]);

  return (
    <div className="space-y-3">
      <div className="space-y-2">
        <div className="flex gap-2">
          <input
            type="search"
            placeholder="Buscar almacén"
            aria-label="Buscar almacén"
            value={busqueda}
            onChange={(e) => setBusqueda(e.target.value)}
            className="min-w-0 flex-1 rounded-md border border-borde bg-bg px-2 py-1.5 text-xs text-texto placeholder:text-texto2 focus:border-mint focus:outline-none"
          />
          <select
            aria-label="Tipo de almacén"
            value={tipo}
            onChange={(e) => setTipo(e.target.value as typeof tipo)}
            className="rounded-md border border-borde bg-bg px-2 py-1.5 text-xs text-texto"
          >
            <option value="TODOS">Todos</option>
            <option value="CENTRAL">Central</option>
            <option value="INTERMEDIO">Intermedio</option>
          </select>
        </div>
        <BotonesSemaforo medida="almacenes" rangos={rangos} activos={niveles} alternar={alternarNivel} />
        <label className="flex items-center justify-between gap-2 text-texto2">
          Horizonte de análisis
          <select value={horas} onChange={(e) => setHoras(Number(e.target.value))} className="rounded-md border border-borde bg-bg px-2 py-1 text-xs text-texto">
            {HORIZONTES.map((h) => <option key={h} value={h}>{h} horas</option>)}
          </select>
        </label>
        <p className="text-[11px] leading-snug text-texto2">
          Horas del reloj simulado que abarcan los envíos por salir, hacia adelante, y los entregados, hacia atrás.
        </p>
      </div>

      {oculto && (
        <AvisoOculto nombre={oculto.nombre} motivo="la búsqueda de esta lista no lo incluye"
          mostrar={() => { setBusqueda(''); setTipo('TODOS'); setVecesMostrado((n) => n + 1); }} />
      )}
      {visibles.length === 0 && <p className="py-3 text-center text-texto2">Ningún almacén cumple los filtros.</p>}
      <ul className="space-y-2">
        {visibles.map((almacen) => (
          <li key={almacen.idAlmacen} ref={almacen.idAlmacen === idSeleccionado ? tarjeta : undefined}>
            <TarjetaAlmacen
              almacen={almacen}
              color={COLOR_SEMAFORO[clasificarAlmacen(almacen, rangos)]}
              nivel={NOMBRE_NIVEL.almacenes[clasificarAlmacen(almacen, rangos)]}
              metricas={almacen.tipo === 'CENTRAL'
                ? metricas.global
                : metricas.porUbicacion.get(claveUbicacion(almacen.ubicacionX, almacen.ubicacionY)) ?? METRICAS_VACIAS}
              horas={horas}
              seleccionado={almacen.idAlmacen === idSeleccionado}
              categoria={detalle?.idAlmacen === almacen.idAlmacen ? detalle.categoria : null}
              alElegirCategoria={(categoria) => setDetalle(categoria && { idAlmacen: almacen.idAlmacen, categoria })}
              alSeleccionar={alSeleccionar}
            />
          </li>
        ))}
      </ul>
    </div>
  );
}

/**
 * Clasifica los pedidos en una sola pasada. El central reúne todos; un
 * almacén intermedio, los que coinciden con su ubicación.
 */
function agruparPedidos(pedidos: PedidoOperativo[], ahora: number | null, horas: number) {
  const global = sinPedidos();
  const porUbicacion = new Map<string, Metricas>();
  if (ahora == null) return { global, porUbicacion };

  const ventana = horas * 3_600_000;
  const categoriaDe = (p: PedidoOperativo): Categoria | null => {
    if (p.estado === 'EN_RUTA') return 'TRANSITO';
    if (p.estado === 'PENDIENTE') {
      const t = instante(p.fechaLlegada);
      return t >= ahora && t <= ahora + ventana ? 'POR_SALIR' : null;
    }
    if (p.estado === 'ENTREGADO' && p.fechaEntregaReal) {
      const t = instante(p.fechaEntregaReal);
      return t <= ahora && t >= ahora - ventana ? 'ENTREGADOS' : null;
    }
    return null;
  };

  for (const pedido of pedidos) {
    const categoria = categoriaDe(pedido);
    if (!categoria) continue;
    const clave = claveUbicacion(pedido.ubicacionX, pedido.ubicacionY);
    let local = porUbicacion.get(clave);
    if (!local) porUbicacion.set(clave, (local = sinPedidos()));
    for (const metricas of [global, local]) {
      metricas[categoria].pedidos.push(pedido);
      metricas[categoria].paquetes += pedido.cantidadQq ?? 0;
    }
  }
  return { global, porUbicacion };
}

function TarjetaAlmacen({ almacen, color, nivel, metricas, horas, seleccionado, categoria, alElegirCategoria, alSeleccionar }: {
  almacen: AlmacenOperativo;
  color: string;
  nivel: string;
  metricas: Metricas;
  horas: number;
  seleccionado: boolean;
  categoria: Categoria | null;
  alElegirCategoria: (categoria: Categoria | null) => void;
  alSeleccionar: (s: Seleccion) => void;
}) {
  const ilimitado = esIlimitado(almacen);
  return (
    <article className={`rounded-lg border bg-panel2 ${seleccionado ? 'border-mint ring-1 ring-mint' : 'border-borde'}`}>
      <button
        type="button"
        onClick={() => alSeleccionar({ tipo: 'almacen', id: almacen.idAlmacen })}
        aria-pressed={seleccionado}
        title="Ubicar en el mapa"
        className="flex w-full items-baseline justify-between gap-3 rounded-t-lg px-3 pt-2.5 pb-2 text-left hover:bg-panel"
      >
        <span className="text-sm font-semibold text-texto">{almacen.nombre}</span>
        <span className="text-texto2">
          {ilimitado ? (
            'Stock ilimitado'
          ) : (
            <>
              <span className="font-semibold tabular-nums" style={{ color }}>{formatoEntero(almacen.stockActual)}</span>
              {' '}de <span className="tabular-nums">{formatoEntero(almacen.capacidadMaxima)}</span> paq ·{' '}
              <span className="font-semibold" style={{ color }}>{nivel}</span>
            </>
          )}
        </span>
      </button>

      <div className="grid grid-cols-3 gap-1.5 px-3 pb-2.5">
        {CATEGORIAS.map((c) => {
          const abierta = categoria === c.id;
          const grupo = metricas[c.id];
          return (
            <button
              key={c.id}
              type="button"
              onClick={() => alElegirCategoria(abierta ? null : c.id)}
              aria-expanded={abierta}
              className={`rounded-md border px-1 py-1.5 text-center text-[11px] text-texto2 ${abierta ? 'border-texto2 bg-panel' : 'border-borde bg-bg hover:border-texto2'}`}
            >
              <span className="block whitespace-nowrap">{c.corto(horas)}</span>
              <span className={`block text-xs font-bold ${c.clase}`}>{formatoEntero(grupo.pedidos.length)} envíos</span>
              <span className="block">{formatoEntero(grupo.paquetes)} paq</span>
            </button>
          );
        })}
      </div>

      {categoria && (
        <DetalleEnvios
          key={categoria}
          titulo={CATEGORIAS.find((c) => c.id === categoria)!.titulo(horas)}
          grupo={metricas[categoria]}
          alElegirPedido={(id) => alSeleccionar({ tipo: 'pedido', id })}
        />
      )}
    </article>
  );
}

function DetalleEnvios({ titulo, grupo, alElegirPedido }: { titulo: string; grupo: Grupo; alElegirPedido: (id: number) => void }) {
  const [pagina, setPagina] = useState(0);
  const paginas = Math.max(1, Math.ceil(grupo.pedidos.length / TAMANO_PAGINA_DETALLE));
  const actual = Math.min(pagina, paginas - 1);
  const inicio = actual * TAMANO_PAGINA_DETALLE;
  return (
    <div className="space-y-2 border-t border-borde px-3 py-2.5">
      <p className="flex items-baseline justify-between gap-2">
        <span className="font-semibold text-texto">{titulo}</span>
        <span className="font-mono text-[11px] text-texto2">{formatoEntero(grupo.pedidos.length)} envíos, {formatoEntero(grupo.paquetes)} paq</span>
      </p>
      {grupo.pedidos.length === 0 ? (
        <p className="py-1 text-center text-[11px] text-texto2">No hay envíos en este rango de tiempo.</p>
      ) : (
        <ul className="max-h-48 space-y-1 overflow-y-auto overscroll-contain pr-1">
          {grupo.pedidos.slice(inicio, inicio + TAMANO_PAGINA_DETALLE).map((p) => (
            <li key={p.idPedido}>
              <button
                type="button"
                onClick={() => alElegirPedido(p.idPedido)}
                className="flex w-full items-baseline justify-between gap-2 rounded-md border border-borde bg-bg px-2 py-1 text-left text-[11px] hover:border-texto2"
              >
                <span className="min-w-0 truncate"><span className="font-mono font-semibold text-texto">#{p.idPedido}</span> <span className="text-texto2">{p.idCliente}</span></span>
                <span className="shrink-0 font-mono text-texto">{formatoEntero(p.cantidadQq)} paq</span>
              </button>
            </li>
          ))}
        </ul>
      )}
      {paginas > 1 && (
        <div className="flex items-center justify-between text-[11px] text-texto2">
          <button type="button" disabled={actual === 0} onClick={() => setPagina(actual - 1)} className="rounded border border-borde px-2 py-1 disabled:opacity-40">Anterior</button>
          <span>Página {actual + 1} de {paginas}</span>
          <button type="button" disabled={actual + 1 >= paginas} onClick={() => setPagina(actual + 1)} className="rounded border border-borde px-2 py-1 disabled:opacity-40">Siguiente</button>
        </div>
      )}
    </div>
  );
}
