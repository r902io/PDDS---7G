import { useRangosSemaforo, clasificarVehiculo, filtrarPorRangos } from '../../estado/SemaforoVehiculos';
import { memo, useEffect, useMemo, useRef, useState } from 'react';
import type { VehiculoSnapshot } from '../../types/api';
import { etiquetaAveria } from '../../utilitarios/averias';
import { InsigniaAveria } from '../averias/InsigniaAveria';
import { AvisoOculto } from './AvisoOculto';
import { BotonesSemaforo, BotonesTipoUnidad } from './BotonesSemaforo';
import type { SemaforoFiltro } from '../../types/api';
import { usePreferencia } from '../../hooks/usePreferencia';
import { formatoDecimal, formatoEntero, formatoHora, partesFechaHora } from '../../utilitarios/formato';
import { desplazarEnLista } from '../../utilitarios/desplazar';
import { COLOR_SEMAFORO, describirNivel } from '../../utilitarios/semaforo';
import {
  CAMPOS_ORDEN_UNIDADES,
  colorDeVehiculo,
  estaEnMantenimiento,
  etiquetaEstadoVehiculo,
  ordenarUnidades,
  ocupacionVehiculo,
  valorBusqueda,
  RANGOS_DISTANCIA_KM,
  tipoDesdeCodigo,
  FILTROS_LISTA_UT_INICIAL,
  type CampoOrdenUnidad,
  type SentidoOrden,
  type FiltrosListaUT,
  type ReferenciaDistancia,
  type CriterioBusqueda,
  type RangoDistanciaId,
  type TipoVehiculo,
} from '../../utilitarios/vehiculos';

interface Props {
  vehiculos: VehiculoSnapshot[];
  /** Fecha del reloj simulado (AAAA-MM-DD), para mostrar la fecha solo cuando es otra. */
  fechaReloj: string | null;
  
  reloj: string | null;
  idSeleccionado: string | null;
  alSeleccionar: (id: string) => void;
  /** Cambia con cada selección hecha en el mapa: la lista va hasta la fila de esa unidad. */
  seleccionDelMapa: number;
}

interface Orden {
  campo: CampoOrdenUnidad;
  sentido: SentidoOrden;
}

interface Busqueda {
  criterio: CriterioBusqueda;
  referencia: ReferenciaDistancia;
  min: string;
  max: string;
}

const AYUDA_BUSQUEDA: Record<CriterioBusqueda, Record<ReferenciaDistancia, string>> = {
  MINUTOS: {
    DESTINO: 'Unidades a las que les faltan esos minutos para llegar a su destino.',
    ORIGEN: 'Unidades que salieron de su almacén hace esos minutos.',
  },
  KM: {
    DESTINO: 'Unidades a las que les faltan esos kilómetros para llegar a su destino.',
    ORIGEN: 'Unidades que ya recorrieron esos kilómetros desde su salida.',
  },
};

const ORDEN_INICIAL: Orden = { campo: 'horaLlegadaEstimada', sentido: 'asc' };
const BUSQUEDA_INICIAL: Busqueda = { criterio: 'MINUTOS', referencia: 'DESTINO', min: '', max: '' };

const COLUMNAS: Array<{ campo: CampoOrdenUnidad; etiqueta: string; ayuda: string }> = [
  { campo: 'ocupacion', etiqueta: 'Ocup.', ayuda: 'Porcentaje de ocupación (carga sobre capacidad)' },
  { campo: 'horaSalida', etiqueta: 'Salida', ayuda: 'Hora de salida del último almacén' },
  { campo: 'horaLlegadaEstimada', etiqueta: 'Llegada', ayuda: 'Hora de llegada a su destino inmediato, cliente o almacén' },
  { campo: 'distanciaPorRecorrerKm', etiqueta: 'Por rec.', ayuda: 'Kilómetros que faltan para llegar a su destino' },
  { campo: 'distanciaRecorridaKm', etiqueta: 'Recorr.', ayuda: 'Kilómetros recorridos desde su salida' },
];

function ordenValido(valor: unknown): boolean {
  const o = valor as Partial<Orden> | null;
  return !!o && CAMPOS_ORDEN_UNIDADES.includes(o.campo as CampoOrdenUnidad) && (o.sentido === 'asc' || o.sentido === 'desc');
}

function filtrosValidos(valor: unknown): boolean {
  const f = valor as Partial<FiltrosListaUT> | null;
  return !!f && Array.isArray(f.tipos) && Array.isArray(f.rangosKm) && Array.isArray(f.semaforos)
    && (f.referenciaKm === 'DESTINO' || f.referenciaKm === 'ORIGEN');
}


export const ListaVehiculos = memo(function ListaVehiculos({ vehiculos, fechaReloj, reloj, idSeleccionado, alSeleccionar, seleccionDelMapa }: Props) {
  const rangos = useRangosSemaforo();
  const [orden, setOrden] = usePreferencia<Orden>('sisrap.lista-unidades.orden', ORDEN_INICIAL, ordenValido);
  const [filtros, setFiltros] = usePreferencia<FiltrosListaUT>('sisrap.lista-unidades.filtros', FILTROS_LISTA_UT_INICIAL, filtrosValidos);
  const [busqueda, setBusqueda] = useState<Busqueda>(BUSQUEDA_INICIAL);
  const [mostrarFiltros, setMostrarFiltros] = useState(false);
  const minTexto = busqueda.min.trim();
  const maxTexto = busqueda.max.trim();
  const min = minTexto === '' ? null : Number(minTexto);
  const max = maxTexto === '' ? null : Number(maxTexto);
  const minValido = min != null && Number.isFinite(min);
  const maxValido = max != null && Number.isFinite(max);
  const busquedaActiva = minValido || maxValido;

  // Los filtros permanentes y la búsqueda por distancia/minutos reducen la lista.
  // La tabla conserva un contenedor con scroll para no desbordar el panel izquierdo.
  const filas = useMemo(() => {
    const coincide = (v: VehiculoSnapshot) => {
      const valor = valorBusqueda(v, busqueda.criterio, busqueda.referencia, reloj);
      return valor != null && (!minValido || valor >= min!) && (!maxValido || valor <= max!);
    };
    const filtradas = filtrarPorRangos(vehiculos, filtros, rangos);
    return ordenarUnidades(busquedaActiva ? filtradas.filter(coincide) : filtradas, orden.campo, orden.sentido);
  }, [
    vehiculos, filtros, rangos, orden.campo, orden.sentido,
    busqueda.criterio, busqueda.referencia, reloj, min, max, minValido, maxValido, busquedaActiva,
  ]);

  const tabla = useRef<HTMLDivElement | null>(null);
  const filaSeleccionada = useRef<HTMLTableRowElement | null>(null);
  const [vecesMostrada, setVecesMostrada] = useState(0);
  // Solo al elegir en el mapa, al abrir la pestaña o al pedir mostrarla: las filas
  // cambian de orden con la corrida y la lista no debe moverse sola.
  useEffect(() => desplazarEnLista(tabla.current, filaSeleccionada.current), [seleccionDelMapa, vecesMostrada]);

  const oculta = idSeleccionado != null && !filas.some((v) => v.idVehiculo === idSeleccionado)
    ? vehiculos.find((v) => v.idVehiculo === idSeleccionado) : undefined;
  /** Cambia solo los filtros que la excluyen; los demás se conservan. */
  const mostrarOculta = (v: VehiculoSnapshot) => {
    const tipo = tipoDesdeCodigo(v.idVehiculo);
    const nivel = clasificarVehiculo(v, rangos);
    const nuevos: FiltrosListaUT = {
      ...filtros,
      tipos: tipo && !filtros.tipos.includes(tipo) ? [...filtros.tipos, tipo] : filtros.tipos,
      semaforos: filtros.semaforos.includes(nivel) ? filtros.semaforos : [...filtros.semaforos, nivel],
    };
    if (filtrarPorRangos([v], nuevos, rangos).length === 0) nuevos.rangosKm = [];
    setFiltros(nuevos);
    if (busquedaActiva) setBusqueda({ ...busqueda, min: '', max: '' });
    setVecesMostrada((n) => n + 1);
  };

  const alOrdenar = (campo: CampoOrdenUnidad) => {
    const invertir = orden.campo === campo && orden.sentido === 'asc';
    setOrden({ campo, sentido: invertir ? 'desc' : 'asc' });
  };

  const alternarTipo = (tipo: TipoVehiculo) => {
    setFiltros({
      ...filtros,
      tipos: filtros.tipos.includes(tipo) ? filtros.tipos.filter((t) => t !== tipo) : [...filtros.tipos, tipo],
    });
  };
  const alternarSemaforo = (s: SemaforoFiltro) => {
    setFiltros({
      ...filtros,
      semaforos: filtros.semaforos.includes(s) ? filtros.semaforos.filter((x) => x !== s) : [...filtros.semaforos, s],
    });
  };
  const alternarRango = (id: RangoDistanciaId) => {
    setFiltros({
      ...filtros,
      rangosKm: filtros.rangosKm.includes(id) ? filtros.rangosKm.filter((x) => x !== id) : [...filtros.rangosKm, id],
    });
  };

  const unidadMin = busqueda.criterio === 'MINUTOS' ? 'min' : 'km';

  return (
    <div className="h-full min-h-0 flex flex-col gap-2">
      <div className="shrink-0 bg-panel2/70 border border-borde rounded-md p-2 space-y-1.5">
        <span className="text-[10px] font-bold text-texto2 block">BUSCAR POR DISTANCIA</span>
        <div className="flex flex-wrap gap-1">
          <select
            aria-label="Criterio de búsqueda"
            className="flex-1 min-w-[72px] bg-panel border border-borde rounded px-1 py-1 text-[11px] text-texto"
            value={busqueda.criterio}
            onChange={(e) => setBusqueda({ ...busqueda, criterio: e.target.value as CriterioBusqueda })}
          >
            <option value="MINUTOS">Minutos</option>
            <option value="KM">Km</option>
          </select>
          <select
            aria-label="Referencia de la distancia"
            className="flex-1 min-w-[90px] bg-panel border border-borde rounded px-1 py-1 text-[11px] text-texto"
            value={busqueda.referencia}
            onChange={(e) => setBusqueda({ ...busqueda, referencia: e.target.value as ReferenciaDistancia })}
          >
            <option value="DESTINO">Al destino (llegada)</option>
            <option value="ORIGEN">Al origen (salida)</option>
          </select>
        </div>
        <div className="flex items-center gap-1 text-[11px]">
          <input
            type="number"
            inputMode="numeric"
            aria-label={`Mínimo en ${unidadMin}`}
            placeholder={`mín ${unidadMin}`}
            className="w-full bg-panel border border-borde rounded px-1 py-1 text-texto"
            value={busqueda.min}
            onChange={(e) => setBusqueda({ ...busqueda, min: e.target.value })}
          />
          <span className="text-texto2">–</span>
          <input
            type="number"
            inputMode="numeric"
            aria-label={`Máximo en ${unidadMin}`}
            placeholder={`máx ${unidadMin}`}
            className="w-full bg-panel border border-borde rounded px-1 py-1 text-texto"
            value={busqueda.max}
            onChange={(e) => setBusqueda({ ...busqueda, max: e.target.value })}
          />
          {busquedaActiva && (
            <button
              type="button"
              onClick={() => setBusqueda({ ...busqueda, min: '', max: '' })}
              className="shrink-0 border border-borde rounded px-2 py-1 text-texto2 hover:text-texto"
              title="Limpiar la búsqueda"
            >
              ✕
            </button>
          )}
        </div>
        <p className="text-[10px] leading-snug text-texto2">
          {busquedaActiva && <span className="font-semibold text-texto">{filas.length} UT coinciden. </span>}
          {AYUDA_BUSQUEDA[busqueda.criterio][busqueda.referencia]} Un campo vacío no pone límite.
        </p>
      </div>

      
      <div className="shrink-0 bg-panel2/70 border border-borde rounded-md">
        <button
          type="button"
          onClick={() => setMostrarFiltros((v) => !v)}
          aria-expanded={mostrarFiltros}
          className="w-full flex items-center justify-between px-2 py-1.5 text-[10px] font-bold text-texto2"
        >
          <span>FILTROS PERMANENTES · {filas.length}/{vehiculos.length} UT</span>
          <span className="font-normal">{mostrarFiltros ? 'Ocultar ▲' : 'Mostrar ▼'}</span>
        </button>
        {mostrarFiltros && (
          <div className="px-2 pb-2 space-y-2">
            
            <div>
              <span className="text-[11px] text-texto2 block mb-1">Tipo de unidad</span>
              <BotonesTipoUnidad activos={filtros.tipos} alternar={alternarTipo} />
            </div>

            <div>
              <span className="text-[11px] text-texto2 block mb-1">Carga</span>
              <BotonesSemaforo medida="unidades" rangos={rangos} activos={filtros.semaforos} alternar={alternarSemaforo} />
            </div>
            
            <div>
              <div className="flex items-center justify-between mb-1">
                <span className="text-[10px] text-texto2">Rango de distancia</span>
                <select
                  aria-label="Referencia del rango de distancia"
                  className="bg-panel border border-borde rounded px-1 py-0.5 text-[10px] text-texto"
                  value={filtros.referenciaKm}
                  onChange={(e) => setFiltros({ ...filtros, referenciaKm: e.target.value as ReferenciaDistancia })}
                >
                  <option value="DESTINO">al destino</option>
                  <option value="ORIGEN">al origen</option>
                </select>
              </div>
              <div className="grid grid-cols-2 gap-1">
                {RANGOS_DISTANCIA_KM.map((r) => {
                  const activo = filtros.rangosKm.includes(r.id);
                  return (
                    <button
                      key={r.id}
                      type="button"
                      onClick={() => alternarRango(r.id)}
                      aria-pressed={activo}
                      className={`py-1 rounded text-[10px] font-semibold border transition-colors ${
                        activo ? 'bg-azul/20 border-azul text-texto' : 'border-borde text-texto2 opacity-60'
                      }`}
                    >
                      {r.etiqueta}
                    </button>
                  );
                })}
              </div>
              <p className="text-[9px] text-texto2 mt-1">Sin rango seleccionado = sin filtro de distancia.</p>
            </div>
          </div>
        )}
      </div>

      
      {oculta && (
        <AvisoOculto nombre={oculta.idVehiculo} motivo="los filtros de esta lista la ocultan" mostrar={() => mostrarOculta(oculta)} />
      )}
      {/* Sin anclaje: al reordenarse las filas, el navegador movería la lista detrás de una de ellas. */}
      <div ref={tabla} className="flex-1 min-h-0 overflow-y-auto overscroll-contain [overflow-anchor:none] border border-borde rounded-md">
        <table className="w-full table-fixed text-[11px] border-collapse">
          <thead>
            <tr>
              <th className="sticky top-0 z-10 w-[19%] bg-panel text-left font-semibold text-texto2 px-1 py-1 border-b border-borde">UT</th>
              {COLUMNAS.map((c) => {
                const activa = orden.campo === c.campo;
                return (
                  <th
                    key={c.campo}
                    aria-sort={activa ? (orden.sentido === 'asc' ? 'ascending' : 'descending') : 'none'}
                    className="sticky top-0 z-10 bg-panel text-right text-[10px] font-semibold px-0.5 py-1 border-b border-borde"
                  >
                    <button
                      type="button"
                      onClick={() => alOrdenar(c.campo)}
                      title={`${c.ayuda}. Clic para ordenar.`}
                      className={`whitespace-nowrap hover:text-texto ${activa ? 'text-mint' : 'text-texto2'}`}
                    >
                      {c.etiqueta}
                      {activa && <span aria-hidden className="text-[8px]"> {orden.sentido === 'asc' ? '▲' : '▼'}</span>}
                    </button>
                  </th>
                );
              })}
            </tr>
          </thead>
          <tbody>
            {filas.length === 0 ? (
              <tr>
                <td colSpan={COLUMNAS.length + 1} className="px-2 py-3 text-center text-[11px] text-texto2 italic">
                  Ninguna UT pasa los filtros actuales.
                </td>
              </tr>
            ) : (
              filas.map((v) => {
                const seleccionada = idSeleccionado === v.idVehiculo;
                return (
                  <tr
                    key={v.idVehiculo}
                    ref={seleccionada ? filaSeleccionada : undefined}
                    aria-selected={seleccionada}
                    onClick={() => alSeleccionar(v.idVehiculo)}
                    title={`${v.idVehiculo}, ${etiquetaEstadoVehiculo(v.estado)}. Clic para ubicarla en el mapa.`}
                    className={`cursor-pointer border-b border-borde/50 last:border-b-0 hover:bg-panel ${
                      seleccionada ? 'bg-mint/15 outline outline-1 -outline-offset-1 outline-mint' : ''
                    }`}
                  >
                    <td className="px-1 py-1 align-top">
                      <button
                        type="button"
                        onClick={(e) => { e.stopPropagation(); alSeleccionar(v.idVehiculo); }}
                        aria-label={`Seleccionar ${v.idVehiculo} en el mapa`}
                        className="font-mono font-semibold"
                        style={{ color: colorDeVehiculo(v.idVehiculo) }}
                      >
                        {v.idVehiculo}
                      </button>
                      <div className="font-mono text-[10px] text-texto2 whitespace-nowrap" title="Paquetes a bordo y capacidad">
                        {formatoEntero(v.cargaActualPaquetes ?? 0)}/{formatoEntero(v.capacidadPaquetes ?? 0)}
                      </div>
                      {v.averia && <InsigniaAveria averia={v.averia} titulo={etiquetaAveria(v.averia, reloj)} />}
                      {estaEnMantenimiento(v.estado) && <div className="whitespace-nowrap text-[10px] text-[#38bdf8]">En mantenim.</div>}
                    </td>
                    <CeldaOcupacion v={v} />
                    <CeldaHora iso={v.horaSalida} fechaReloj={fechaReloj} />
                    <CeldaHora iso={v.horaLlegadaEstimada} fechaReloj={fechaReloj} />
                    <CeldaKm km={v.distanciaPorRecorrerKm} />
                    <CeldaKm km={v.distanciaRecorridaKm} />
                  </tr>
                );
              })
            )}
          </tbody>
        </table>
      </div>
    </div>
  );
});

const SinDato = () => <span className="text-[10px] text-texto2 italic">Sin dato</span>;

function CeldaOcupacion({ v }: { v: VehiculoSnapshot }) {
  const rangos = useRangosSemaforo();
  const pct = ocupacionVehiculo(v);
  const nivel = clasificarVehiculo(v, rangos);
  return (
    <td className="px-0.5 py-1 text-right align-top whitespace-nowrap">
      {pct == null ? (
        <SinDato />
      ) : (
        <span className="font-mono font-semibold" style={{ color: COLOR_SEMAFORO[nivel] }} title={describirNivel('unidades', nivel, rangos)}>
          {formatoDecimal(pct)}%
        </span>
      )}
    </td>
  );
}

function CeldaHora({ iso, fechaReloj }: { iso?: string | null; fechaReloj: string | null }) {
  const p = partesFechaHora(iso);
  return (
    <td className="px-0.5 py-1 text-right align-top whitespace-nowrap">
      {p ? (
        <>
          <div className="font-mono text-texto">{formatoHora(iso)}</div>
          {iso?.slice(0, 10) !== fechaReloj && (
            <div className="font-mono text-[10px] text-texto2">
              {String(p.dia).padStart(2, '0')}/{String(p.mes).padStart(2, '0')}
            </div>
          )}
        </>
      ) : (
        <SinDato />
      )}
    </td>
  );
}

function CeldaKm({ km }: { km?: number | null }) {
  return (
    <td className="px-0.5 py-1 text-right align-top whitespace-nowrap">
      {km == null ? <SinDato /> : <span className="font-mono text-texto">{formatoDecimal(km)}</span>}
    </td>
  );
}
