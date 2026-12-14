import { memo, useEffect, useState, type ReactNode } from 'react';
import type { AsignacionEnvio, EnvioSimulacion, PaginaEnvios, VentanaEnvios, VistaListado } from '../../types/api';
import { simulacionService } from '../../services/simulacionService';
import { useConsulta } from '../../hooks/useConsulta';
import { usePreferencia } from '../../hooks/usePreferencia';
import { Cargando, ErrorCarga } from '../ui/Avisos';
import { formatoCoordenada, formatoEntero, horaEnContexto } from '../../utilitarios/formato';
import {
  ETIQUETA_ASIGNACION,
  esVigente,
  formatoProductos,
  formatoRuta,
  rutaReal,
} from '../../utilitarios/envios';
import { colorDeVehiculo } from '../../utilitarios/vehiculos';
import { TablaProductos } from './TablaProductos';

interface Props {
  idSimulacion: number | null;
  /** Cambia cuando la corrida cambia de estado, para recargar al terminar. */
  estadoCorrida: string;
  activa: boolean;
  /** Fecha del reloj simulado, para mostrar la fecha solo cuando es otra. */
  fechaReloj: string | null;
  pedidoResaltado: number | null;
  alResaltar: (idPedido: number | null) => void;
}

interface Filtros {
  /** Falta en las preferencias guardadas antes de agregar la vista por productos. */
  vista?: VistaListado;
  ventana: VentanaEnvios;
  horasEntregados: number;
  horasPorEntregar: number;
}

const FILTROS_INICIALES: Filtros = { ventana: 'TODOS', horasEntregados: 4, horasPorEntregar: 4 };
const HORAS_MAXIMAS = 720;
// El backend admite hasta 2.000 registros por consulta. Se usa ese máximo
// para mostrar la lista completa sin controles de paginación.
const TAMANIO_PAGINA = 2_000;
const PRODUCTOS_POR_PAGINA = 50;
const REFRESCO_MS = 4_000;

const VISTAS: Array<{ id: VistaListado; etiqueta: string }> = [
  { id: 'PEDIDOS', etiqueta: 'Pedidos' },
  { id: 'PRODUCTOS', etiqueta: 'Productos' },
];

const PAGINA_VACIA: PaginaEnvios = {
  idSimulacion: null,
  relojSimulado: null,
  vista: 'PEDIDOS',
  ventana: 'TODOS',
  horas: 4,
  totalPedidos: 0,
  totalProductos: 0,
  pagina: 0,
  tamanio: 0,
  envios: [],
  productos: [],
};

const horasValidas = (n: unknown) => Number.isInteger(n) && (n as number) >= 1 && (n as number) <= HORAS_MAXIMAS;

function filtrosValidos(valor: unknown): boolean {
  const f = valor as Partial<Filtros> | null;
  return !!f && ['TODOS', 'ENTREGADOS', 'POR_ENTREGAR'].includes(f.ventana as string)
    && horasValidas(f.horasEntregados) && horasValidas(f.horasPorEntregar);
}

/** Recupera todos los resultados, incluso si superan el máximo por página del API. */
async function consultarTodosLosEnvios(
  filtros: { ventana: VentanaEnvios; horas: number; buscar: string },
  senal: AbortSignal,
): Promise<PaginaEnvios> {
  const primera = await simulacionService.envios({ ...filtros, pagina: 0, tamanio: TAMANIO_PAGINA }, senal);
  const paginas = Math.ceil(primera.totalPedidos / TAMANIO_PAGINA);
  if (paginas <= 1) return primera;

  const adicionales: PaginaEnvios[] = [];
  // Se consultan en grupos pequeños para no saturar el backend si el escenario
  // contiene muchos pedidos.
  for (let inicio = 1; inicio < paginas; inicio += 4) {
    const indices = Array.from({ length: Math.min(4, paginas - inicio) }, (_, i) => inicio + i);
    const lote = await Promise.all(indices.map((pagina) =>
      simulacionService.envios({ ...filtros, pagina, tamanio: TAMANIO_PAGINA }, senal)
    ));
    adicionales.push(...lote);
  }

  const unicos = new Map<number, EnvioSimulacion>();
  for (const envio of [...primera.envios, ...adicionales.flatMap((pagina) => pagina.envios)]) {
    unicos.set(envio.idPedido, envio);
  }

  return {
    ...primera,
    totalPedidos: Math.max(primera.totalPedidos, ...adicionales.map((pagina) => pagina.totalPedidos)),
    envios: [...unicos.values()],
  };
}

export const ListaEnvios = memo(function ListaEnvios({
  idSimulacion,
  estadoCorrida,
  activa,
  fechaReloj,
  pedidoResaltado,
  alResaltar,
}: Props) {
  const [filtros, setFiltros] = usePreferencia<Filtros>('sisrap.lista-envios.filtros', FILTROS_INICIALES, filtrosValidos);
  const [textoBusqueda, setTextoBusqueda] = useState('');
  const [busqueda, setBusqueda] = useState('');
  const [pagina, setPagina] = useState(0);
  const vista = filtros.vista ?? 'PEDIDOS';

  // La búsqueda se aplica al dejar de escribir y es independiente de los filtros.
  useEffect(() => {
    const id = setTimeout(() => { setBusqueda(textoBusqueda.trim()); setPagina(0); }, 300);
    return () => clearTimeout(id);
  }, [textoBusqueda]);

  const horas = filtros.ventana === 'POR_ENTREGAR' ? filtros.horasPorEntregar : filtros.horasEntregados;
  const consulta = useConsulta(
    (s) => vista === 'PRODUCTOS'
      ? simulacionService.envios({ vista, ventana: filtros.ventana, horas, buscar: busqueda, pagina, tamanio: PRODUCTOS_POR_PAGINA }, s)
      : consultarTodosLosEnvios({ ventana: filtros.ventana, horas, buscar: busqueda }, s),
    `envios-${vista}-${idSimulacion}-${estadoCorrida}-${filtros.ventana}-${horas}-${busqueda}-${vista === 'PRODUCTOS' ? pagina : 0}`,
    activa ? REFRESCO_MS : null
  );

  // El envío seleccionado se consulta por ID, aparte del listado general. Así
  // no desaparece cuando entran pedidos nuevos o cambia el orden del resultado.
  const consultaSeleccionado = useConsulta(
    (s) => pedidoResaltado == null
      ? Promise.resolve(PAGINA_VACIA)
      : simulacionService.envio(pedidoResaltado, s),
    `envio-seleccionado-${idSimulacion}-${pedidoResaltado}`,
    pedidoResaltado != null && activa ? REFRESCO_MS : null
  );

  // Al cambiar de vista se espera la respuesta nueva: la anterior trae otra lista.
  const datos = consulta.datos?.vista === vista ? consulta.datos : null;
  // Los filtros de tiempo se mueven con el reloj: la última página puede dejar de existir.
  const ultimaPagina = datos && vista === 'PRODUCTOS' ? Math.max(0, Math.ceil(datos.totalProductos / PRODUCTOS_POR_PAGINA) - 1) : null;
  useEffect(() => {
    if (ultimaPagina != null && pagina > ultimaPagina) setPagina(ultimaPagina);
  }, [pagina, ultimaPagina]);
  const envioSeleccionado = pedidoResaltado == null
    ? null
    : consultaSeleccionado.datos?.envios.find((envio) => envio.idPedido === pedidoResaltado)
      ?? datos?.envios.find((envio) => envio.idPedido === pedidoResaltado)
      ?? null;
  // El pedido seleccionado permanece al inicio de la misma lista. No ocupa
  // una franja independiente y sigue visible cuando llegan nuevos pedidos.
  const enviosLista = datos?.envios ?? [];
  const enviosOrdenados = envioSeleccionado
    ? [envioSeleccionado, ...enviosLista.filter((envio) => envio.idPedido !== envioSeleccionado.idPedido)]
    : enviosLista;

  const cambiarFiltros = (cambio: Partial<Filtros>) => {
    setPagina(0);
    setFiltros({ ...filtros, ...cambio });
  };

  return (
    <div className="h-full min-h-0 flex flex-col gap-2 overflow-hidden">
      <div role="radiogroup" aria-label="Ver envíos por" className="flex shrink-0 items-center gap-1.5 text-[11px] text-texto2">
        Ver:
        {VISTAS.map(({ id, etiqueta }) => (
          <button
            key={id}
            type="button"
            role="radio"
            aria-checked={vista === id}
            onClick={() => cambiarFiltros({ vista: id })}
            className={`flex-1 rounded border px-2 py-1 font-semibold ${vista === id ? 'border-mint bg-mint/10 text-texto' : 'border-borde hover:border-texto2'}`}
          >
            {etiqueta}
          </button>
        ))}
      </div>

      <fieldset className="shrink-0 space-y-1">
        <legend className="sr-only">Filtrar envíos por tiempo</legend>
        <OpcionFiltro
          activa={filtros.ventana === 'TODOS'}
          alElegir={() => cambiarFiltros({ ventana: 'TODOS' })}
          texto={vista === 'PRODUCTOS' ? 'Todos los productos' : 'Todos los envíos'}
        />
        <OpcionFiltro
          activa={filtros.ventana === 'ENTREGADOS'}
          alElegir={() => cambiarFiltros({ ventana: 'ENTREGADOS' })}
          texto="Entregados en las últimas"
          horas={filtros.horasEntregados}
          alCambiarHoras={(h) => cambiarFiltros({ ventana: 'ENTREGADOS', horasEntregados: h })}
        />
        <OpcionFiltro
          activa={filtros.ventana === 'POR_ENTREGAR'}
          alElegir={() => cambiarFiltros({ ventana: 'POR_ENTREGAR' })}
          texto="Por entregar en las próximas"
          horas={filtros.horasPorEntregar}
          alCambiarHoras={(h) => cambiarFiltros({ ventana: 'POR_ENTREGAR', horasPorEntregar: h })}
        />
      </fieldset>
      <p className="shrink-0 text-[10px] leading-snug text-texto2">
        Horas del reloj simulado. Por entregar usa la llegada estimada y, si todavía no hay unidad, el plazo del pedido.
      </p>

      <input
        type="search"
        value={textoBusqueda}
        onChange={(e) => setTextoBusqueda(e.target.value)}
        placeholder={vista === 'PRODUCTOS' ? 'Buscar producto, pedido, cliente o unidad' : 'Buscar pedido, cliente o unidad'}
        aria-label={vista === 'PRODUCTOS' ? 'Buscar productos por código, pedido, cliente o unidad' : 'Buscar envíos por pedido, cliente o unidad'}
        className="w-full shrink-0 rounded-md border border-borde bg-bg px-2 py-1 text-xs text-texto placeholder:text-texto2 focus:outline-none focus:border-mint"
      />

      {consulta.error && (
        <div className="shrink-0 max-h-14 overflow-y-auto">
          <ErrorCarga titulo="No se pudieron actualizar los envíos" error={consulta.error} reintentar={consulta.recargar} />
        </div>
      )}

      <p className="h-4 shrink-0 flex justify-between gap-2 text-[11px] text-texto2" role="status">
        <span>
          <span className="font-mono text-texto">{formatoEntero(datos?.totalPedidos ?? 0)}</span>{' '}
          {(datos?.totalPedidos ?? 0) === 1 ? 'pedido' : 'pedidos'}
        </span>
        <span>
          <span className="font-mono text-texto">{formatoEntero(datos?.totalProductos ?? 0)}</span>{' '}
          {(datos?.totalProductos ?? 0) === 1 ? 'producto' : 'productos'}
        </span>
      </p>

      {vista === 'PRODUCTOS' && datos ? (
        <TablaProductos datos={datos} fechaReloj={fechaReloj} pedidoResaltado={pedidoResaltado} alResaltar={alResaltar} alCambiarPagina={setPagina} />
      ) : (
      <div className="flex-1 min-h-0 overflow-y-auto overscroll-contain rounded-md border border-borde p-1">
        {!datos ? (
          !consulta.error && <Cargando texto="Cargando envíos…" />
        ) : enviosOrdenados.length === 0 && pedidoResaltado == null ? (
          <p className="px-2 py-3 text-center text-[11px] text-texto2">
            No hay envíos que cumplan el filtro.
          </p>
        ) : (
          <ul className="space-y-1.5">
            {pedidoResaltado != null && !envioSeleccionado && (
              <li className="sticky top-0 z-10 rounded-md border border-mint/60 bg-panel2 px-2 py-2 text-[11px] text-texto2">
                <Cargando texto={`Actualizando pedido #${pedidoResaltado}…`} />
              </li>
            )}
            {enviosOrdenados.map((envio) => (
              <TarjetaEnvio
                key={envio.idPedido}
                envio={envio}
                fechaReloj={fechaReloj}
                resaltado={pedidoResaltado === envio.idPedido}
                fijado={pedidoResaltado === envio.idPedido}
                alResaltar={alResaltar}
              />
            ))}
          </ul>
        )}
      </div>
      )}
    </div>
  );
});

function OpcionFiltro({
  activa,
  alElegir,
  texto,
  horas,
  alCambiarHoras,
}: {
  activa: boolean;
  alElegir: () => void;
  texto: string;
  horas?: number;
  alCambiarHoras?: (horas: number) => void;
}) {
  return (
    <div className={`min-h-[30px] flex items-center gap-1.5 rounded border px-1.5 py-1 ${activa ? 'border-mint bg-mint/10' : 'border-borde'}`}>
      <label className="min-w-0 flex items-center gap-1.5 cursor-pointer whitespace-nowrap text-[11px] text-texto">
        <input type="radio" name="ventana-envios" checked={activa} onChange={alElegir} className="accent-mint" />
        {texto}
      </label>
      {horas != null && alCambiarHoras && (
        <span className="ml-auto flex items-center gap-1 text-texto">
          <CampoHoras valor={horas} etiqueta={`${texto} horas`} alCambiar={alCambiarHoras} alEnfocar={alElegir} />
          horas
        </span>
      )}
    </div>
  );
}

/** Conserva lo que se escribe; solo aplica valores válidos para no consultar con un campo a medias. */
function CampoHoras({
  valor,
  etiqueta,
  alCambiar,
  alEnfocar,
}: {
  valor: number;
  etiqueta: string;
  alCambiar: (horas: number) => void;
  alEnfocar: () => void;
}) {
  const [texto, setTexto] = useState(String(valor));
  useEffect(() => setTexto(String(valor)), [valor]);

  return (
    <input
      type="number"
      min={1}
      max={HORAS_MAXIMAS}
      value={texto}
      aria-label={etiqueta}
      onFocus={alEnfocar}
      onChange={(e) => {
        setTexto(e.target.value);
        const n = Number(e.target.value);
        if (horasValidas(n)) alCambiar(n);
      }}
      onBlur={() => setTexto(String(valor))}
      className="w-11 rounded border border-borde bg-bg px-1 py-0.5 font-mono text-xs text-texto text-right focus:outline-none focus:border-mint"
    />
  );
}

function TarjetaEnvio({
  envio,
  fechaReloj,
  resaltado,
  fijado = false,
  alResaltar,
}: {
  envio: EnvioSimulacion;
  fechaReloj: string | null;
  resaltado: boolean;
  fijado?: boolean;
  alResaltar: (idPedido: number | null) => void;
}) {
  return (
    <li className={fijado ? 'sticky top-0 z-10 pb-1 bg-panel2' : undefined}>
      <button
        type="button"
        aria-pressed={resaltado}
        onClick={() => alResaltar(resaltado ? null : envio.idPedido)}
        title={resaltado ? 'Quitar el resaltado del mapa' : 'Resaltar en el mapa la ruta de cada unidad'}
        className={`block w-full text-left rounded-md border px-2 py-1.5 ${
          resaltado ? 'border-mint bg-panel' : 'border-borde bg-bg hover:border-texto2'
        }`}
      >
        <span className="flex items-baseline gap-1.5">
          <span className="font-mono font-semibold text-texto">#{envio.idPedido}</span>
          <span className="font-mono text-[11px] text-texto2 truncate">{envio.idCliente}</span>
          <span className="ml-auto font-mono text-[11px] text-texto2 whitespace-nowrap">{envio.cantidad} paq</span>
        </span>
        <span className="block text-[11px] text-texto2">
          Destino <span className="font-mono text-texto">{formatoCoordenada(envio.destino.x, envio.destino.y)}</span>,{' '}
          plazo <span className="font-mono text-texto">{horaEnContexto(envio.fechaLimite, fechaReloj)}</span>
        </span>
        {envio.entregaParcial && (
          <Marca clase="text-ambar border-ambar/60">
            Entrega parcial: {envio.cantidadEntregada} de {envio.cantidad} productos
          </Marca>
        )}
        {envio.estado === 'RETRASADO' && <Marca clase="text-rojo border-rojo/60">Fuera de plazo</Marca>}
        {envio.asignaciones.map((a, i) => (
          <LineaAsignacion key={i} a={a} fechaLimite={envio.fechaLimite} fechaReloj={fechaReloj} />
        ))}
      </button>
    </li>
  );
}

function Marca({ clase, children }: { clase: string; children: ReactNode }) {
  return <span className={`inline-block mt-0.5 mr-1 rounded border px-1 text-[10px] font-semibold ${clase}`}>{children}</span>;
}

function LineaAsignacion({
  a,
  fechaLimite,
  fechaReloj,
}: {
  a: AsignacionEnvio;
  fechaLimite: string;
  fechaReloj: string | null;
}) {
  const real = rutaReal(a);
  const vigente = esVigente(a);
  return (
    <span className={`block mt-1 border-t border-borde/60 pt-1 text-[11px] ${vigente ? 'text-texto' : 'text-texto2'}`}>
      <span className="flex items-center gap-1.5">
        <span
          className="font-mono font-semibold"
          style={a.idVehiculo && vigente ? { color: colorDeVehiculo(a.idVehiculo) } : undefined}
        >
          {a.idVehiculo ?? 'Sin unidad'}
        </span>
        <span className="text-texto2">{ETIQUETA_ASIGNACION[a.estado]}</span>
        <span className="ml-auto font-mono whitespace-nowrap">{a.cantidad} paq</span>
      </span>
      <span className="block text-texto2 break-words">
        Productos <span className="font-mono text-texto">{formatoProductos(a.productos)}</span>
      </span>
      {a.estado === 'SIN_ASIGNAR' ? (
        <span className="block text-texto2">
          Sin asignar, plazo <span className="font-mono text-texto">{horaEnContexto(fechaLimite, fechaReloj)}</span>
        </span>
      ) : (
        <Horarios a={a} fechaReloj={fechaReloj} />
      )}
      {real.length > 1 && (
        <span className="block text-texto2 break-words">
          Ruta <span className="font-mono text-texto">{formatoRuta(real)}</span>
        </span>
      )}
      {a.rutaEstimada.length > 1 && (
        <span className="block mt-0.5 border-l-2 border-dashed border-ambar pl-1.5 text-texto2 break-words">
          <span className="font-semibold text-ambar">Ruta estimada</span>{' '}
          <span className="font-mono italic">{formatoRuta(a.rutaEstimada)}</span>
        </span>
      )}
    </span>
  );
}

function Horarios({ a, fechaReloj }: { a: AsignacionEnvio; fechaReloj: string | null }) {
  return (
    <span className="block text-texto2">
      Salida{' '}
      <span className="font-mono text-texto">
        {a.horaSalida ? horaEnContexto(a.horaSalida, fechaReloj) : 'pendiente'}
      </span>
      , llegada{' '}
      {a.horaLlegada ? (
        <>
          <span className={`font-mono ${a.llegadaReal ? 'text-texto' : 'text-ambar italic'}`}>
            {horaEnContexto(a.horaLlegada, fechaReloj)}
          </span>
          {!a.llegadaReal && <span className="text-ambar"> estimada</span>}
        </>
      ) : (
        <span className="text-texto">sin hora</span>
      )}
      {a.horaEntrega && (
        <>
          , entrega <span className="font-mono text-texto">{horaEnContexto(a.horaEntrega, fechaReloj)}</span>
        </>
      )}
    </span>
  );
}
