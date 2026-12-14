import type { ReactNode } from 'react';
import type { PedidoOperativo, SnapshotSimulacion, VehiculoOperativo } from '../../types/api';
import { navegar } from '../../estado/NavegacionApp';
import { useRangosSemaforo } from '../../estado/SemaforoVehiculos';
import { AVERIAS, ORDEN_AVERIAS } from '../../utilitarios/averias';
import { ESCENARIOS, enColapso, hayCorrida } from '../../utilitarios/escenarios';
import { formatoDecimal, formatoEntero, formatoFechaHora, formatoPorcentaje, NO_DISPONIBLE } from '../../utilitarios/formato';
import { ocupacionFlota } from '../../utilitarios/ocupacion';
import {
  COLOR_TIPO,
  ETIQUETA_TIPO_PLURAL,
  ORDEN_TIPOS,
  estaAveriado,
  estaEnMantenimiento,
  tipoDesdeCodigo,
} from '../../utilitarios/vehiculos';
import { Cargando, ErrorCarga } from '../ui/Avisos';
import { IconoColapso, IconoMapaSvg } from '../iconos';
import { RepartoPorTipo } from '../flota/RepartoPorTipo';
import { ValorOcupacion } from '../panel/ValorOcupacion';

export interface Criticidad {
  idSimulacion: number | null;
  relojSimulado: string | null;
  pedido: PedidoOperativo | null;
}

interface Consulta<T> {
  datos: T | null;
  error: string | null;
  recargar: () => void;
}

/** Pestaña "Indicadores": la corrida, los pedidos, la flota y las incidencias. */
export function PanelIndicadores({
  snapshot,
  flota,
  criticidad,
  bloqueosCargados,
}: {
  snapshot: SnapshotSimulacion;
  flota: Consulta<VehiculoOperativo[]>;
  criticidad: Consulta<Criticidad>;
  bloqueosCargados: boolean;
}) {
  return (
    <div className="space-y-3">
      <Incumplimientos snapshot={snapshot} />
      <DatosCorrida snapshot={snapshot} />
      <PedidosPeriodo snapshot={snapshot} />
      <PedidoCritico snapshot={snapshot} criticidad={criticidad} />
      <RepartoFlota snapshot={snapshot} />
      <UsoFlota snapshot={snapshot} />
      <EstadoFlota snapshot={snapshot} />
      <ComposicionFlota flota={flota} />
      <Incidencias snapshot={snapshot} bloqueosCargados={bloqueosCargados} />
    </div>
  );
}

function Incumplimientos({ snapshot }: { snapshot: SnapshotSimulacion }) {
  if (!enColapso(snapshot)) return null;
  const p = snapshot.pedidos;
  const colapso = snapshot.escenario === 'COLAPSO_LOGISTICO';
  return (
    <section className="flex items-start gap-2 rounded-lg border border-rojo bg-rojo/10 p-3 text-rojo" aria-live="polite">
      <IconoColapso tamano={22} />
      <div>
        <h3 className="text-sm font-bold">{colapso ? 'Colapso logístico' : 'Incumplimiento de plazo registrado'}</h3>
        <p className="text-xs text-texto">
          <span className="font-mono">{p.retrasados}</span> incumplimiento(s) acumulado(s),{' '}
          <span className="font-mono">{p.retrasadosSinEntregar ?? p.retrasados}</span> sin entregar.{' '}
          {colapso ? 'Este escenario termina al primer incumplimiento.' : 'La corrida continúa hasta el final del período.'}
        </p>
      </div>
    </section>
  );
}

function DatosCorrida({ snapshot }: { snapshot: SnapshotSimulacion }) {
  const escenario = snapshot.escenario ? ESCENARIOS[snapshot.escenario] : null;
  return (
    <Bloque titulo="Corrida">
      <Fila k="Escenario" v={escenario?.titulo ?? NO_DISPONIBLE} mono={false} />
      <Fila k="Término" v={escenario?.condicionTermino ?? NO_DISPONIBLE} mono={false} claseValor="max-w-[190px]" />
      <Fila k="Inicio" v={formatoFechaHora(snapshot.fechaHoraInicio)} />
      <Fila k="Fin" v={escenario ? formatoFechaHora(snapshot.fechaHoraFin) : NO_DISPONIBLE} />
    </Bloque>
  );
}

function PedidosPeriodo({ snapshot }: { snapshot: SnapshotSimulacion }) {
  const p = snapshot.pedidos;
  return (
    <Bloque titulo="Pedidos del periodo">
      <div className="mb-2 grid grid-cols-2 gap-2">
        <Cifra etiqueta="Entregados" valor={p.entregados} clase="text-mint" />
        <Cifra etiqueta="En ruta" valor={p.enRuta} clase="text-azul" />
      </div>
      <Fila k="Pendientes" v={formatoEntero(p.pendientes)} />
      <Fila k="Reasignados" v={formatoEntero(p.reasignados)} />
      <Fila k="Ingresados hasta ahora" v={formatoEntero(Math.max(0, p.total - p.futuros))} />
      <div className="mt-1.5 border-t border-borde pt-1.5">
        <Fila k="Total previsto del periodo" v={formatoEntero(p.total)} />
      </div>
    </Bloque>
  );
}

function PedidoCritico({ snapshot, criticidad }: { snapshot: SnapshotSimulacion; criticidad: Consulta<Criticidad> }) {
  const datos = criticidad.datos?.idSimulacion === snapshot.idSimulacion ? criticidad.datos : null;
  const pedido = datos?.pedido;
  const restante = pedido && datos?.relojSimulado
    ? Math.round((Date.parse(pedido.fechaLlegada) + pedido.horasLimite * 3_600_000 - Date.parse(datos.relojSimulado)) / 60_000)
    : null;
  return (
    <Bloque titulo="Pedido de mayor criticidad">
      {criticidad.error ? (
        <ErrorCarga titulo="No se pudo consultar la criticidad" error={criticidad.error} reintentar={criticidad.recargar} />
      ) : !datos && hayCorrida(snapshot) ? (
        <Cargando texto="Consultando pedidos activos…" />
      ) : pedido && restante != null ? (
        <>
          <Fila k="Pedido" v={`#${pedido.idPedido}`} />
          <Fila
            k="Tiempo hasta su plazo"
            v={`${formatoEntero(restante)} min`}
            claseValor={restante < 0 ? '!text-rojo' : restante < 120 ? '!text-ambar' : '!text-mint'}
          />
          <Enlace alPulsar={() => navegar({ nombre: 'mantenimiento', pestana: 'pedidos' })}>Ver todos los pedidos</Enlace>
        </>
      ) : (
        <p className="text-texto2">No hay pedidos activos con plazo pendiente.</p>
      )}
    </Bloque>
  );
}

function RepartoFlota({ snapshot }: { snapshot: SnapshotSimulacion }) {
  const uso = snapshot.indicadores?.usoPorTipo;
  if (!uso?.length) return null;
  return (
    <Bloque titulo="Trabajo por tipo de unidad">
      <RepartoPorTipo uso={uso} />
      <p className="mt-1.5 text-[11px] leading-snug text-texto2">
        Desde el inicio de la corrida. Usadas: salieron al menos una vez.
      </p>
    </Bloque>
  );
}

function UsoFlota({ snapshot }: { snapshot: SnapshotSimulacion }) {
  const rangos = useRangosSemaforo();
  return (
    <Bloque titulo="Uso de la flota por tipo">
      <Tabla encabezados={['Carga actual', 'Uso acum.']}>
        {ORDEN_TIPOS.map((tipo) => {
          const ocupacion = ocupacionFlota(snapshot.vehiculos.filter((v) => tipoDesdeCodigo(v.idVehiculo) === tipo), rangos);
          const uso = snapshot.indicadores?.utilizacionPorTipo.find((u) => u.tipo === tipo);
          return (
            <tr key={tipo} className="text-right text-texto">
              <td className="py-0.5 text-left">{ETIQUETA_TIPO_PLURAL[tipo]}</td>
              <td title={`${formatoEntero(ocupacion.paquetes)} de ${formatoEntero(ocupacion.capacidad)} paquetes en unidades operativas`}>
                <ValorOcupacion ocupacion={ocupacion} medida="unidades" />
              </td>
              <td className="font-mono" title="Parte del tiempo simulado que las unidades del tipo estuvieron en ruta">
                {formatoPorcentaje(uso?.porcentajeUtilizacionAcumulada)}
              </td>
            </tr>
          );
        })}
      </Tabla>
      <p className="mt-1.5 text-[11px] leading-snug text-texto2">
        Uso acumulado: tiempo en ruta sobre el tiempo simulado de todas las unidades del tipo.
      </p>
    </Bloque>
  );
}

function EstadoFlota({ snapshot }: { snapshot: SnapshotSimulacion }) {
  return (
    <Bloque titulo="Estado de la flota">
      <Tabla encabezados={['En ruta', 'Averiadas', 'Mantenim.']}>
        {ORDEN_TIPOS.map((tipo) => {
          const lista = snapshot.vehiculos.filter((v) => tipoDesdeCodigo(v.idVehiculo) === tipo);
          const enRuta = lista.filter((v) => v.estado === 'EN_RUTA' || v.estado === 'RETORNANDO_ALMACEN').length;
          const averiadas = lista.filter((v) => estaAveriado(v.estado)).length;
          const mantenimiento = lista.filter((v) => estaEnMantenimiento(v.estado)).length;
          return (
            <tr key={tipo} className="text-right font-mono text-texto">
              <td className="py-0.5 text-left font-sans">{ETIQUETA_TIPO_PLURAL[tipo]}</td>
              <td>{enRuta} / {lista.length}</td>
              <td className={averiadas ? 'text-ambar' : ''}>{averiadas}</td>
              <td className={mantenimiento ? 'text-[#38bdf8]' : ''}>{mantenimiento}</td>
            </tr>
          );
        })}
      </Tabla>
    </Bloque>
  );
}

function ComposicionFlota({ flota }: { flota: Consulta<VehiculoOperativo[]> }) {
  return (
    <Bloque titulo="Composición de la flota">
      {flota.error && !flota.datos ? (
        <ErrorCarga titulo="No se pudo leer la flota" error={flota.error} reintentar={flota.recargar} />
      ) : !flota.datos ? (
        <Cargando />
      ) : (
        <Tabla encabezados={['Cant.', 'Paq.', 'km/h', 'S/ km']}>
          {ORDEN_TIPOS.map((tipo) => {
            const lista = flota.datos!.filter((v) => tipoDesdeCodigo(v.idVehiculo) === tipo);
            const modelo = lista[0];
            return (
              <tr key={tipo} className="text-right font-mono text-texto">
                <td className="py-0.5 text-left font-sans">
                  <span className="inline-flex items-center gap-1">
                    <IconoMapaSvg forma={tipo === 'AUTO' ? 'auto' : tipo === 'MOTO' ? 'moto' : 'bicicleta'} color={COLOR_TIPO[tipo]} tamano={18} />
                    {ETIQUETA_TIPO_PLURAL[tipo]}
                  </span>
                </td>
                <td>{lista.length}</td>
                <td>{modelo?.capacidadPaquetes ?? '—'}</td>
                <td>{modelo?.velocidadKmh ?? '—'}</td>
                <td>{modelo ? formatoDecimal(modelo.costoPorKm, 2) : '—'}</td>
              </tr>
            );
          })}
        </Tabla>
      )}
    </Bloque>
  );
}

function Incidencias({ snapshot, bloqueosCargados }: { snapshot: SnapshotSimulacion; bloqueosCargados: boolean }) {
  const averias = snapshot.vehiculos.flatMap((v) => v.averia ?? []);
  const enTaller = averias.filter((a) => a.enTaller).length;
  return (
    <Bloque titulo="Incidencias">
      <Fila k="Bloqueos activos" v={formatoEntero(snapshot.bloqueosActivos)} />
      {!bloqueosCargados && hayCorrida(snapshot) && <p className="text-[11px] text-texto2">Cargando el trazado de los bloqueos…</p>}
      {ORDEN_AVERIAS.map((tipo) => {
        const cantidad = averias.filter((a) => a.tipo === tipo).length;
        return <Fila key={tipo} k={`Averías tipo ${AVERIAS[tipo].numero}`} v={formatoEntero(cantidad)} claseValor={cantidad ? 'font-bold' : ''} />;
      })}
      <Fila k="Unidades en taller" v={formatoEntero(enTaller)} />
      <div className="mt-2 flex flex-wrap gap-x-3 gap-y-1">
        <Enlace alPulsar={() => navegar({ nombre: 'mantenimiento', pestana: 'bloqueos' })}>Gestionar bloqueos</Enlace>
        <Enlace alPulsar={() => navegar({ nombre: 'mantenimiento', pestana: 'vehiculos' })}>Averías y mantenimientos</Enlace>
      </div>
    </Bloque>
  );
}

// ---------------------------------------------------------------------------
// Piezas
// ---------------------------------------------------------------------------

function Bloque({ titulo, children }: { titulo: string; children: ReactNode }) {
  return (
    <section className="rounded-lg border border-borde bg-panel2 p-3">
      <h3 className="mb-2 text-sm font-semibold text-texto">{titulo}</h3>
      {children}
    </section>
  );
}

function Fila({ k, v, mono = true, claseValor = '' }: { k: string; v: string; mono?: boolean; claseValor?: string }) {
  const sinDato = v === NO_DISPONIBLE;
  return (
    <div className="flex items-baseline justify-between gap-3 py-0.5">
      <span className="text-texto2">{k}</span>
      <span className={`text-right text-[13px] ${sinDato ? 'italic text-texto2' : `text-texto ${mono ? 'font-mono' : ''}`} ${claseValor}`}>{v}</span>
    </div>
  );
}

function Tabla({ encabezados, children }: { encabezados: string[]; children: ReactNode }) {
  return (
    <table className="w-full">
      <thead>
        <tr className="text-right text-texto2">
          <th className="pb-1 text-left font-semibold">Tipo</th>
          {encabezados.map((e) => (
            <th key={e} className="pb-1 font-semibold">{e}</th>
          ))}
        </tr>
      </thead>
      <tbody>{children}</tbody>
    </table>
  );
}

function Enlace({ alPulsar, children }: { alPulsar: () => void; children: ReactNode }) {
  return (
    <button type="button" className="mt-1 text-azul underline" onClick={alPulsar}>
      {children}
    </button>
  );
}

function Cifra({ etiqueta, valor, clase }: { etiqueta: string; valor: number; clase: string }) {
  return (
    <div className="rounded-md border border-borde bg-bg px-2 py-1.5">
      <div className="text-[11px] text-texto2">{etiqueta}</div>
      <div className={`font-mono text-2xl font-bold ${clase}`}>{formatoEntero(valor)}</div>
    </div>
  );
}
