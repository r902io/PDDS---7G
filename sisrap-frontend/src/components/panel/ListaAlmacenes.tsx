import { useMemo, useState } from 'react';
import type { AlmacenOperativo, PedidoOperativo } from '../../types/api';
import { obtenerColorSemaforoAlmacen, obtenerColorHexAlmacen } from '../../utilitarios/almacenes';
import type { Seleccion } from '../../hooks/useMapaOperacion';
import { IndicadorSemaforoGlobal } from './IndicadorSemaforoGlobal';
import { formatoEntero } from '../../utilitarios/formato';

export type SemaforoFiltro = 'VERDE' | 'AMARILLO' | 'ROJO' | 'VACIO';

interface MetricasPedidos {
    listaPorSalir: PedidoOperativo[];
    listaEntregados: PedidoOperativo[];
    listaEnTransito: PedidoOperativo[];
    qqPorSalir: number;
    qqEntregados: number;
    qqEnTransito: number;
}

const METRICAS_VACIAS: MetricasPedidos = {
    listaPorSalir: [],
    listaEntregados: [],
    listaEnTransito: [],
    qqPorSalir: 0,
    qqEntregados: 0,
    qqEnTransito: 0,
};

const TAMANO_PAGINA_DETALLE = 40;
const claveUbicacion = (x: number, y: number) => `${x},${y}`;

export function esAlmacenVisible(almacen: AlmacenOperativo, semaforos: SemaforoFiltro[]): boolean {
    const color = obtenerColorSemaforoAlmacen(almacen);
    return semaforos.includes(color === 'AMBAR' ? 'AMARILLO' : color);
}

interface Props {
    almacenes: AlmacenOperativo[];
    pedidos?: PedidoOperativo[];
    relojSimulado?: string | null;
    seleccion: Seleccion;
    alSeleccionar: (s: Seleccion) => void;
    // D07: Props opcionales para integración global de filtros
    semaforoAlmacenes?: SemaforoFiltro[];
    onToggleSemaforoAlmacen?: (estado: SemaforoFiltro) => void;
}

export function ListaAlmacenes({
                                   almacenes,
                                   pedidos = [],
                                   relojSimulado,
                                   seleccion,
                                   alSeleccionar,
                                   semaforoAlmacenes: semaforoProp,
                                   onToggleSemaforoAlmacen,
                               }: Props) {
    const [busqueda, setBusqueda] = useState('');
    const [filtroTipo, setFiltroTipo] = useState<'TODOS' | 'CENTRAL' | 'INTERMEDIO'>('TODOS');
    const [horasVentana, setHorasVentana] = useState<number>(12);
    const [almacenExpandido, setAlmacenExpandido] = useState<string | null>(null);
    const [categoriaActiva, setCategoriaActiva] = useState<'POR_SALIR' | 'ENTREGADOS' | 'TRANSITO'>('POR_SALIR');
    const [paginaDetalle, setPaginaDetalle] = useState(0);

    // D07: Estado local fallback si no viene desde un context/hook superior
    const [semaforoLocal, setSemaforoLocal] = useState<SemaforoFiltro[]>(['VERDE', 'AMARILLO', 'ROJO', 'VACIO']);

    const semaforosActivos = semaforoProp ?? semaforoLocal;
    const toggleSemaforo = (estado: SemaforoFiltro) => {
        if (onToggleSemaforoAlmacen) {
            onToggleSemaforoAlmacen(estado);
        } else {
            setSemaforoLocal(prev =>
                prev.includes(estado) ? prev.filter(s => s !== estado) : [...prev, estado]
            );
        }
    };

    // El indicador global considera únicamente almacenes intermedios con capacidad finita.
    // No depende de los filtros de búsqueda/tipo/semaforo aplicados a las tarjetas.
    const almacenesConCapacidad = useMemo(() => almacenes.filter((a) =>
        a.tipo === 'INTERMEDIO' && a.capacidadMaxima != null && a.capacidadMaxima > 0 && a.stockActual != null
    ), [almacenes]);
    const stockTotalAlmacenes = useMemo(() => almacenesConCapacidad.reduce(
        (total, almacen) => total + Math.max(0, almacen.stockActual ?? 0), 0
    ), [almacenesConCapacidad]);
    const capacidadTotalAlmacenes = useMemo(() => almacenesConCapacidad.reduce(
        (total, almacen) => total + Math.max(0, almacen.capacidadMaxima ?? 0), 0
    ), [almacenesConCapacidad]);
    const llenadoAlmacenesPct = capacidadTotalAlmacenes > 0
        ? (stockTotalAlmacenes / capacidadTotalAlmacenes) * 100
        : null;
    const estadoAlmacenesGlobal = llenadoAlmacenesPct == null ? null
        : llenadoAlmacenesPct >= 80 ? 'ROJO'
            : llenadoAlmacenesPct >= 50 ? 'AMARILLO' : 'VERDE';

    // Convierte fecha ISO/Local a Timestamp
    const ahoraMs = useMemo(() => {
        if (!relojSimulado) return Date.now();
        const iso = relojSimulado.includes('Z') ? relojSimulado : `${relojSimulado}Z`;
        return new Date(iso).getTime();
    }, [relojSimulado]);

    const almacenesFiltrados = useMemo(() => {
        return almacenes.filter((a) => {
            const coincideNombre = a.nombre.toLowerCase().includes(busqueda.toLowerCase());
            const coincideTipo = filtroTipo === 'TODOS' || a.tipo === filtroTipo;
            // D07: Validación del semáforo de capacidad del almacén
            const coincideSemaforo = esAlmacenVisible(a, semaforosActivos);
            return coincideNombre && coincideTipo && coincideSemaforo;
        });
    }, [almacenes, busqueda, filtroTipo, semaforosActivos]);

    // Calcula métricas en una sola pasada por los pedidos. El resultado se
    // reutiliza en cada almacén en vez de filtrar toda la colección por tarjeta.
    const metricasPorUbicacion = useMemo(() => {
        const ventanaMs = horasVentana * 3_600_000;
        const crearVacias = (): MetricasPedidos => ({
            listaPorSalir: [],
            listaEntregados: [],
            listaEnTransito: [],
            qqPorSalir: 0,
            qqEntregados: 0,
            qqEnTransito: 0,
        });
        const global = crearVacias();
        const porUbicacion = new Map<string, MetricasPedidos>();

        const agregar = (metricas: MetricasPedidos, pedido: PedidoOperativo, tipo: 'POR_SALIR' | 'ENTREGADO' | 'TRANSITO') => {
            const cantidad = pedido.cantidadQq ?? 0;
            if (tipo === 'POR_SALIR') {
                metricas.listaPorSalir.push(pedido);
                metricas.qqPorSalir += cantidad;
            } else if (tipo === 'ENTREGADO') {
                metricas.listaEntregados.push(pedido);
                metricas.qqEntregados += cantidad;
            } else {
                metricas.listaEnTransito.push(pedido);
                metricas.qqEnTransito += cantidad;
            }
        };

        for (const pedido of pedidos) {
            let tipo: 'POR_SALIR' | 'ENTREGADO' | 'TRANSITO' | null = null;
            if (pedido.estado === 'PENDIENTE') {
                const fecha = pedido.fechaLlegada;
                const instante = Date.parse(fecha.includes('Z') ? fecha : `${fecha}Z`);
                if (Number.isFinite(instante) && instante >= ahoraMs && instante <= ahoraMs + ventanaMs) {
                    tipo = 'POR_SALIR';
                }
            } else if (pedido.estado === 'ENTREGADO' && pedido.fechaEntregaReal) {
                const fecha = pedido.fechaEntregaReal;
                const instante = Date.parse(fecha.includes('Z') ? fecha : `${fecha}Z`);
                if (Number.isFinite(instante) && instante <= ahoraMs && instante >= ahoraMs - ventanaMs) {
                    tipo = 'ENTREGADO';
                }
            } else if (pedido.estado === 'EN_RUTA') {
                tipo = 'TRANSITO';
            }
            if (!tipo) continue;

            agregar(global, pedido, tipo);
            const clave = claveUbicacion(pedido.ubicacionX, pedido.ubicacionY);
            let local = porUbicacion.get(clave);
            if (!local) {
                local = crearVacias();
                porUbicacion.set(clave, local);
            }
            agregar(local, pedido, tipo);
        }

        // Los almacenes centrales conservan el comportamiento original:
        // contabilizan todos los pedidos, sin filtrar por coordenada.
        return { porUbicacion, global };
    }, [pedidos, ahoraMs, horasVentana]);

    return (
        <div className="flex flex-col gap-3 p-3">
            <IndicadorSemaforoGlobal
                titulo="Llenado de almacenes"
                porcentaje={llenadoAlmacenesPct}
                estado={estadoAlmacenesGlobal}
                detalle={capacidadTotalAlmacenes > 0
                    ? `${formatoEntero(stockTotalAlmacenes)} / ${formatoEntero(capacidadTotalAlmacenes)} paquetes en almacenes intermedios (${almacenesConCapacidad.length})`
                    : 'No hay almacenes intermedios con capacidad finita'}
            />
            {/* Controles: Búsqueda y Selector de Horizonte X Horas */}
            <div className="flex flex-col gap-2">
                <div className="flex gap-2">
                    <input
                        type="text"
                        placeholder="Buscar almacén..."
                        value={busqueda}
                        onChange={(e) => setBusqueda(e.target.value)}
                        className="px-3 py-1.5 text-sm bg-slate-900 border border-slate-700 rounded text-white w-full"
                    />
                    <select
                        value={filtroTipo}
                        onChange={(e) => setFiltroTipo(e.target.value as any)}
                        className="px-2 py-1.5 text-sm bg-slate-900 border border-slate-700 rounded text-white"
                    >
                        <option value="TODOS">Todos</option>
                        <option value="CENTRAL">Central</option>
                        <option value="INTERMEDIO">Intermedio</option>
                    </select>
                </div>

                {/* D07: Botonera interactiva de filtro por Semáforo de Almacén */}
                <div className="flex flex-col gap-1.5 text-xs bg-slate-900/80 p-2 rounded border border-slate-800 text-slate-300">
                    <span className="text-[11px] font-semibold text-slate-400">Estado Capacidad:</span>
                    <div className="flex justify-between gap-1">
                        {[
                            { id: 'VERDE', label: 'Verde', color: '#34d399' },
                            { id: 'AMARILLO', label: 'Amarillo', color: '#fbbf24' },
                            { id: 'ROJO', label: 'Rojo', color: '#fb7185' },
                            { id: 'VACIO', label: 'Vacío', color: '#94a3b8' },
                        ].map((item) => {
                            const activo = semaforosActivos.includes(item.id as SemaforoFiltro);
                            return (
                                <button
                                    key={item.id}
                                    type="button"
                                    onClick={() => toggleSemaforo(item.id as SemaforoFiltro)}
                                    aria-pressed={activo}
                                    className="flex-1 flex items-center justify-center px-2 py-1.5 rounded text-[10px] font-semibold border transition-colors"
                                    style={{
                                        color: item.color,
                                        backgroundColor: activo ? `${item.color}20` : `${item.color}08`,
                                        borderColor: activo ? `${item.color}B3` : `${item.color}45`,
                                        opacity: activo ? 1 : 0.62,
                                    }}
                                >
                                    {item.label}
                                </button>
                            );
                        })}
                    </div>
                </div>

                {/* Requerimiento 1 y 2: Selector de Ventana de X Horas */}
                <div className="flex items-center justify-between text-xs bg-slate-900/80 p-2 rounded border border-slate-800 text-slate-300">
                    <span>Horizonte de análisis (hrs):</span>
                    <select
                        value={horasVentana}
                        onChange={(e) => setHorasVentana(Number(e.target.value))}
                        className="px-2 py-1 bg-slate-800 border border-slate-700 rounded text-white font-bold"
                    >
                        <option value={4}>4 horas</option>
                        <option value={8}>8 horas</option>
                        <option value={12}>12 horas</option>
                        <option value={24}>24 horas</option>
                    </select>
                </div>
            </div>

            {/* Lista de Almacenes con métricas y acceso desplegable */}
            <div className="flex flex-col gap-2 max-h-[520px] overflow-y-auto pr-1">
                {almacenesFiltrados.map((almacen) => {
                    const semaforo = obtenerColorSemaforoAlmacen(almacen);
                    const colorHex = obtenerColorHexAlmacen(semaforo);
                    const esSeleccionado = seleccion?.tipo === 'almacen' && seleccion.id === almacen.idAlmacen;
                    const estaExpandido = almacenExpandido === almacen.idAlmacen;

                    const metricas = almacen.tipo === 'CENTRAL'
                        ? metricasPorUbicacion.global
                        : metricasPorUbicacion.porUbicacion.get(claveUbicacion(almacen.ubicacionX, almacen.ubicacionY)) ?? METRICAS_VACIAS;
                    const { listaPorSalir, listaEntregados, listaEnTransito, qqPorSalir, qqEntregados, qqEnTransito } = metricas;

                    const listaDetalle = categoriaActiva === 'POR_SALIR'
                        ? listaPorSalir
                        : categoriaActiva === 'ENTREGADOS'
                            ? listaEntregados
                            : listaEnTransito;
                    const qqDetalle = categoriaActiva === 'POR_SALIR'
                        ? qqPorSalir
                        : categoriaActiva === 'ENTREGADOS'
                            ? qqEntregados
                            : qqEnTransito;
                    const totalPaginasDetalle = Math.max(1, Math.ceil(listaDetalle.length / TAMANO_PAGINA_DETALLE));
                    const paginaActualDetalle = Math.min(paginaDetalle, totalPaginasDetalle - 1);
                    const listaDetalleVisible = listaDetalle.slice(
                        paginaActualDetalle * TAMANO_PAGINA_DETALLE,
                        (paginaActualDetalle + 1) * TAMANO_PAGINA_DETALLE
                    );

                    return (
                        <div
                            key={almacen.idAlmacen}
                            className={`flex flex-col gap-2 p-3 rounded-lg border cursor-pointer transition-all ${
                                esSeleccionado ? 'bg-slate-800 border-indigo-500 shadow-lg' : 'bg-slate-800/60 border-slate-700/60 hover:bg-slate-800'
                            }`}
                            onClick={() => alSeleccionar({ tipo: 'almacen', id: almacen.idAlmacen })}
                        >
                            {/* El semáforo se representa únicamente en el valor del stock. */}
                            <div className="flex items-center">
                                <div>
                                    <div className="font-semibold text-sm text-white">{almacen.nombre}</div>
                                    <div className="text-xs text-slate-400">
                                        Stock: <span
                                            className="font-semibold"
                                            style={almacen.stockActual == null ? undefined : { color: colorHex }}
                                        >
                                            {almacen.stockActual ?? 'Ilimitado'}
                                        </span>
                                        {almacen.capacidadMaxima ? ` / ${almacen.capacidadMaxima}` : ''}
                                    </div>
                                </div>
                            </div>

                            {/* Botones de acceso rápido a las métricas */}
                            <div className="grid grid-cols-3 gap-1.5 pt-2 border-t border-slate-700/60 text-center text-[11px]">
                                <button
                                    type="button"
                                    onClick={(e) => {
                                        e.stopPropagation();
                                        setAlmacenExpandido(estaExpandido && categoriaActiva === 'POR_SALIR' ? null : almacen.idAlmacen);
                                        setCategoriaActiva('POR_SALIR');
                                        setPaginaDetalle(0);
                                    }}
                                    className={`p-1.5 rounded border transition-colors ${
                                        estaExpandido && categoriaActiva === 'POR_SALIR'
                                            ? 'bg-amber-950/80 border-amber-500 text-amber-300'
                                            : 'bg-slate-900/60 border-slate-800 hover:bg-slate-900 text-slate-300'
                                    }`}
                                >
                                    <span className="block text-[10px] text-slate-400">Por salir (+{horasVentana}h)</span>
                                    <span className="font-bold text-amber-400">{listaPorSalir.length} envíos</span>
                                    <span className="block text-[10px] text-slate-400">{qqPorSalir} qq</span>
                                </button>

                                <button
                                    type="button"
                                    onClick={(e) => {
                                        e.stopPropagation();
                                        setAlmacenExpandido(estaExpandido && categoriaActiva === 'ENTREGADOS' ? null : almacen.idAlmacen);
                                        setCategoriaActiva('ENTREGADOS');
                                        setPaginaDetalle(0);
                                    }}
                                    className={`p-1.5 rounded border transition-colors ${
                                        estaExpandido && categoriaActiva === 'ENTREGADOS'
                                            ? 'bg-emerald-950/80 border-emerald-500 text-emerald-300'
                                            : 'bg-slate-900/60 border-slate-800 hover:bg-slate-900 text-slate-300'
                                    }`}
                                >
                                    <span className="block text-[10px] text-slate-400">Entregados (-{horasVentana}h)</span>
                                    <span className="font-bold text-emerald-400">{listaEntregados.length} envíos</span>
                                    <span className="block text-[10px] text-slate-400">{qqEntregados} qq</span>
                                </button>

                                <button
                                    type="button"
                                    onClick={(e) => {
                                        e.stopPropagation();
                                        setAlmacenExpandido(estaExpandido && categoriaActiva === 'TRANSITO' ? null : almacen.idAlmacen);
                                        setCategoriaActiva('TRANSITO');
                                        setPaginaDetalle(0);
                                    }}
                                    className={`p-1.5 rounded border transition-colors ${
                                        estaExpandido && categoriaActiva === 'TRANSITO'
                                            ? 'bg-sky-950/80 border-sky-500 text-sky-300'
                                            : 'bg-slate-900/60 border-slate-800 hover:bg-slate-900 text-slate-300'
                                    }`}
                                >
                                    <span className="block text-[10px] text-slate-400">En Tránsito</span>
                                    <span className="font-bold text-sky-400">{listaEnTransito.length} envíos</span>
                                    <span className="block text-[10px] text-slate-400">{qqEnTransito} qq</span>
                                </button>
                            </div>

                            {/* PANEL DE ACCESO A LISTADO DE ENVÍOS Y PAQUETES (DESPLEGABLE) */}
                            {estaExpandido && (
                                <div
                                    className="flex flex-col gap-2 mt-1 pt-2 border-t border-slate-700 bg-slate-950 p-2.5 rounded-md text-xs"
                                    onClick={(e) => e.stopPropagation()}
                                >
                                    <div className="flex items-center justify-between border-b border-slate-800 pb-1">
                    <span className="font-semibold text-slate-200">
                      {categoriaActiva === 'POR_SALIR' && `Envíos por Salir (Próximas ${horasVentana}h)`}
                        {categoriaActiva === 'ENTREGADOS' && `Envíos Entregados (Últimas ${horasVentana}h)`}
                        {categoriaActiva === 'TRANSITO' && 'Envíos en Tránsito Activo'}
                    </span>
                                        <span className="text-[11px] text-slate-400 font-mono">
                      {listaDetalle.length} envíos | {qqDetalle} qq
                    </span>
                                    </div>

                                    {listaDetalle.length === 0 ? (
                                        <div className="text-slate-500 italic text-center py-2 text-[11px]">
                                            No hay paquetes ni envíos registrados en este rango de tiempo.
                                        </div>
                                    ) : (
                                        <div className="flex flex-col gap-1 max-h-36 overflow-y-auto pr-1">
                                            {listaDetalleVisible.map((p) => (
                                                <div
                                                    key={p.idPedido}
                                                    onClick={() => alSeleccionar({ tipo: 'pedido', id: p.idPedido })}
                                                    className="flex items-center justify-between bg-slate-900 hover:bg-slate-850 p-1.5 rounded border border-slate-800 text-[11px] transition-colors"
                                                >
                                                    <div>
                                                        <span className="font-semibold text-slate-200">Pedido #{p.idPedido}</span>
                                                        <span className="text-slate-400 ml-2">({p.idCliente})</span>
                                                    </div>
                                                    <div className="text-right">
                                                        <span className="font-bold text-indigo-400">{p.cantidadQq} qq</span>
                                                        <span className="text-slate-500 text-[10px] block">{p.estado}</span>
                                                    </div>
                                                </div>
                                            ))}
                                        </div>
                                    )}
                                    {totalPaginasDetalle > 1 && (
                                        <div className="flex items-center justify-between text-[10px] text-slate-400">
                                            <button
                                                type="button"
                                                disabled={paginaActualDetalle === 0}
                                                onClick={() => setPaginaDetalle((p) => Math.max(0, p - 1))}
                                                className="rounded border border-slate-700 px-2 py-1 disabled:opacity-40"
                                            >Anterior</button>
                                            <span>Página {paginaActualDetalle + 1} de {totalPaginasDetalle}</span>
                                            <button
                                                type="button"
                                                disabled={paginaActualDetalle + 1 >= totalPaginasDetalle}
                                                onClick={() => setPaginaDetalle((p) => Math.min(totalPaginasDetalle - 1, p + 1))}
                                                className="rounded border border-slate-700 px-2 py-1 disabled:opacity-40"
                                            >Siguiente</button>
                                        </div>
                                    )}
                                </div>
                            )}
                        </div>
                    );
                })}
            </div>
        </div>
    );
}