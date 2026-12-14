import { memo, useEffect, useRef, useState } from 'react';
import { FiltroFlujoVisual } from '../../estado/SimulacionContext';
import type { AlmacenOperativo, BloqueoRespuesta, PedidoOperativo, PuntoSimulacion, VehiculoOperativo, VehiculoSnapshot } from '../../types/api';
import { useMapCanvas, ZOOM_MAXIMO, type Dimensiones, type Objetivo, type Seleccion } from '../../hooks/useMapaOperacion';
import { IconoEncuadrar, IconoMapaSvg } from '../iconos';
import { FichaVehiculoMapa } from './FichaVehiculoMapa';
import {
    formatoCoordenada,
    formatoEntero,
    formatoKm,
    longitudCaminoKm,
    NO_DISPONIBLE,
} from '../../utilitarios/formato';
import {
    COLOR_TIPO,
    ETIQUETA_TIPO,
    etiquetaEstadoVehiculo,
    tipoDesdeCodigo,
} from '../../utilitarios/vehiculos';
import type { RutaDestacada } from '../../utilitarios/envios';

interface Props {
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
    refrigerio?: boolean;
    rutasDestacadas?: RutaDestacada[];
    vehiculoVisible?: (vehiculo: VehiculoSnapshot) => boolean;
    modoCaptura?: 'PEDIDO' | 'BLOQUEO' | null;
    puntosCapturados?: PuntoSimulacion[];
    alCapturarCoordenada?: (punto: PuntoSimulacion) => void;
    alFinalizarCaptura?: () => void;
    alDeshacerUltimoPunto?: () => void;
    bloqueoCapturaValida?: boolean;
    alCancelarCaptura?: () => void;
    catalogoVehiculos?: VehiculoOperativo[] | null;
    relojSimulado?: string | null;
    puedeGestionarVehiculos?: boolean;
    alActualizarFlota?: () => void;
}


const SIN_RUTAS: RutaDestacada[] = [];

export const MapaCiudad = memo(function MapaCiudad(props: Props) {
    return <FiltroFlujoVisual visible={props.vehiculoVisible}>
        <MapaCiudadCanvas {...props} />
    </FiltroFlujoVisual>;
});

function MapaCiudadCanvas(props: Props) {
    const { canvasRef, rutasCanvasRef, vehiculosCanvasRef, almacenesCanvasRef, hover, cursorKm, zoom, anchoPx, altoPx, encuadrar, acercar, alejar, manejadores, proyectarPunto } = useMapCanvas({ ...props, modoCapturaCoordenada: props.modoCaptura != null, alCapturarCoordenada: props.alCapturarCoordenada, rutasDestacadas: props.rutasDestacadas ?? SIN_RUTAS });
    const contenedorMapaRef = useRef<HTMLDivElement>(null);
    const puntosCapturados = props.puntosCapturados ?? [];
    const puntosPantalla = puntosCapturados.map(p => proyectarPunto(p.x, p.y));
    const [leyendaAbierta, setLeyendaAbierta] = useState(false);
    const idVehiculoSeleccionado = props.seleccion?.tipo === 'vehiculo' ? props.seleccion.id : null;
    const idVehiculoSobrevolado = hover?.objetivo.tipo === 'vehiculo' ? hover.objetivo.id : null;
    const [vehiculoHoverOculto, setVehiculoHoverOculto] = useState<string | null>(null);
    useEffect(() => setVehiculoHoverOculto(null), [idVehiculoSobrevolado]);

    // Una sola ficha y un solo diseño: aparece al pasar el cursor y permanece
    // al seleccionar el vehículo. La selección actúa como respaldo al salir del pin.
    const idVehiculoFicha = idVehiculoSobrevolado && vehiculoHoverOculto !== idVehiculoSobrevolado
        ? idVehiculoSobrevolado
        : idVehiculoSeleccionado;
    const vehiculoFicha = idVehiculoFicha != null
        ? props.vehiculos.find(v => v.idVehiculo === idVehiculoFicha) ?? null
        : null;
    const posicionFicha = (() => {
        if (!vehiculoFicha || anchoPx <= 0 || altoPx <= 0) return null;
        const punto = proyectarPunto(vehiculoFicha.xVisual ?? vehiculoFicha.x, vehiculoFicha.yVisual ?? vehiculoFicha.y);
        const anchoFicha = 286;
        const altoFicha = 238;
        let left = punto.x + 18;
        if (left + anchoFicha > anchoPx - 8) left = punto.x - anchoFicha - 18;
        left = Math.max(8, Math.min(left, Math.max(8, anchoPx - anchoFicha - 8)));
        let top = punto.y - 24;
        if (top + altoFicha > altoPx - 8) top = punto.y - altoFicha - 18;
        top = Math.max(8, Math.min(top, Math.max(8, altoPx - altoFicha - 8)));
        return { left, top };
    })();
    const cerrarFichaVehiculo = () => {
        if (idVehiculoFicha && idVehiculoSeleccionado === idVehiculoFicha) props.alSeleccionar(null);
        if (idVehiculoFicha && idVehiculoSobrevolado === idVehiculoFicha) setVehiculoHoverOculto(idVehiculoFicha);
    };


    return (
        <div onPointerLeave={manejadores.onPointerLeave} className={`relative w-full h-full overflow-hidden bg-bg ${props.refrigerio ? 'ring-2 ring-inset ring-amber-300/50' : ''}`}>

            <canvas
                ref={canvasRef}
                className={`absolute inset-0 z-0 block touch-none ${props.modoCaptura ? 'cursor-crosshair' : 'cursor-crosshair'}`} 
                role="img"
                aria-label={`Mapa de la ciudad de ${props.dimensiones.anchoKm} por ${props.dimensiones.altoKm} km con ${props.vehiculos.length} unidades`}
                {...manejadores}
            />

            <canvas ref={rutasCanvasRef} className="absolute inset-0 z-[1] pointer-events-none" aria-hidden="true" />
            <canvas ref={vehiculosCanvasRef} className="absolute inset-0 z-[2] pointer-events-none" aria-hidden="true" />
            <canvas ref={almacenesCanvasRef} className="absolute inset-0 z-[3] pointer-events-none" aria-hidden="true" />

            {puntosPantalla.length > 0 && (
                <svg className="absolute inset-0 z-[6] h-full w-full pointer-events-none" aria-hidden="true">
                    {props.modoCaptura === 'BLOQUEO' && puntosPantalla.length > 1 && (
                        <polyline
                            points={puntosPantalla.map(p => `${p.x},${p.y}`).join(' ')}
                            fill="none"
                            stroke={props.bloqueoCapturaValida ? "#34d399" : "#f87171"}
                            strokeWidth="4"
                            strokeDasharray="8 5"
                            strokeLinecap="round"
                            strokeLinejoin="round"
                        />
                    )}
                    {puntosPantalla.map((p, i) => (
                        <g key={`${p.x}-${p.y}-${i}`}>
                            <circle cx={p.x} cy={p.y} r="9" fill="#7f1d1d" stroke="#fecaca" strokeWidth="2" />
                            <text x={p.x} y={p.y + 3.5} textAnchor="middle" fontSize="10" fontWeight="700" fill="#fff">{i + 1}</text>
                        </g>
                    ))}
                </svg>
            )}

            {props.modoCaptura && (
                <div className="absolute left-1/2 top-3 z-20 -translate-x-1/2 pointer-events-none max-w-[min(94%,520px)]">
                    <div className="pointer-events-auto rounded-lg border border-azul/70 bg-panel/95 px-3 py-2 shadow-xl">
                        <p className="text-xs font-semibold text-texto">
                            {props.modoCaptura === 'PEDIDO' ? 'Selecciona la ubicación del pedido' : `Selecciona los puntos del bloqueo (${puntosCapturados.length})`}
                        </p>
                        <p className="mt-0.5 text-[11px] text-texto2">
                            {props.modoCaptura === 'PEDIDO' ? 'Haz clic en una intersección de la cuadrícula.' : 'Haz clic en puntos consecutivos de una misma calle; puedes marcar varios tramos.'}
                        </p>
                        {props.modoCaptura === 'BLOQUEO' && (
                            <p className={`mt-2 text-[11px] ${puntosCapturados.length < 2 ? 'text-texto2' : props.bloqueoCapturaValida ? 'text-mint' : 'text-rojo'}`} role="status">
                                {puntosCapturados.length < 2
                                    ? 'Selecciona al menos dos puntos para formar un tramo.'
                                    : props.bloqueoCapturaValida
                                        ? 'Recorrido válido: todos los tramos siguen calles horizontales o verticales.'
                                        : 'Recorrido inválido: cada par de puntos consecutivos debe estar alineado. Deshaz el último punto para corregirlo.'}
                            </p>
                        )}
                        <div className="mt-2 flex flex-wrap justify-end gap-2">
                            {props.modoCaptura === 'BLOQUEO' && (
                                <>
                                    <button
                                        type="button"
                                        onClick={props.alDeshacerUltimoPunto}
                                        disabled={puntosCapturados.length === 0}
                                        className="rounded border border-borde px-2 py-1 text-[11px] font-semibold text-texto2 hover:text-texto disabled:cursor-not-allowed disabled:opacity-40"
                                    >
                                        Deshacer último punto
                                    </button>
                                    <button
                                        type="button"
                                        onClick={props.alFinalizarCaptura}
                                        disabled={!props.bloqueoCapturaValida}
                                        className="rounded border border-mint px-2 py-1 text-[11px] font-semibold text-mint disabled:cursor-not-allowed disabled:opacity-40"
                                    >
                                        Finalizar puntos
                                    </button>
                                </>
                            )}
                            <button type="button" onClick={props.alCancelarCaptura} className="rounded border border-borde px-2 py-1 text-[11px] text-texto2 hover:text-texto">Cancelar</button>
                        </div>
                    </div>
                </div>
            )}

            {props.refrigerio && (
                <>
                    <div className="absolute inset-0 z-[4] pointer-events-none bg-amber-300/[0.075]" aria-hidden="true" />
                    <div className="absolute left-1/2 top-4 z-[11] w-[min(92%,440px)] -translate-x-1/2 pointer-events-none">
                        <div className="flex items-center gap-3 rounded-xl border border-amber-300/70 bg-[#211a10]/95 px-4 py-3 text-amber-100 shadow-xl shadow-black/30 backdrop-blur-sm">
                            <span className="flex h-10 w-10 shrink-0 items-center justify-center rounded-lg bg-amber-300/15 text-amber-300" aria-hidden="true">
                                <svg viewBox="0 0 32 32" className="h-7 w-7" fill="none" stroke="currentColor" strokeWidth="2" strokeLinecap="round" strokeLinejoin="round">
                                    <path d="M7 3v9M11 3v9M15 3v9M7 12h8M11 12v17" />
                                    <path d="M23 3c-3 4-4 8-4 12h4v16M23 3v28" />
                                </svg>
                            </span>
                            <div className="min-w-0">
                                <p className="text-xs font-extrabold uppercase tracking-[0.12em] text-amber-300">Horario de refrigerio</p>
                                <p className="mt-0.5 text-xs leading-snug text-amber-50/90">Las unidades están en pausa. La operación se reanuda al finalizar el descanso.</p>
                            </div>
                        </div>
                    </div>
                </>
            )}

            {/* Leyenda */}
            <div className="absolute left-2.5 top-2.5 z-10 bg-panel/95 border border-borde rounded-lg px-3 py-2 text-xs max-w-[390px]">
                <div className="flex items-center gap-2">
                    <span className="text-[11px] uppercase tracking-wider text-texto2 font-semibold">Leyenda</span>
                    <button
                        className="ml-auto text-[11px] text-texto2 border border-borde rounded px-1.5 py-0.5 hover:text-texto"
                        onClick={() => setLeyendaAbierta(abierta => !abierta)}
                        aria-expanded={leyendaAbierta}
                    >
                        {leyendaAbierta ? 'Ocultar' : 'Mostrar'}
                    </button>
                </div>
                {leyendaAbierta && (
                    <>
                        <div className="grid grid-cols-2 gap-x-4 gap-y-1 mt-1.5">
                            <ItemLeyenda forma="auto" color={COLOR_TIPO.AUTO} texto="Auto (TA)" />
                            <ItemLeyenda forma="almacenCentral" texto="Almacén central" />
                            <ItemLeyenda forma="moto" color={COLOR_TIPO.MOTO} texto="Moto (TM)" />
                            <ItemLeyenda forma="almacenIntermedio" texto="Almacén intermedio" />
                            <ItemLeyenda forma="bicicleta" color={COLOR_TIPO.BICICLETA} texto="Bicicleta (TB)" />
                            <ItemLeyenda forma="destinoCliente" color={COLOR_TIPO.AUTO} texto="Destino de ruta" />
                            <span className="text-ambar">● Pedido pendiente</span>
                            <span className="text-azul">● Pedido en ruta</span>
                            <div className="col-span-2 flex flex-col gap-y-1">
                                <ItemLeyenda forma="averiaTipo1" texto="Avería tipo 1 · Leve" />
                                <ItemLeyenda forma="averiaTipo2" texto="Avería tipo 2 · Moderada" />
                                <ItemLeyenda forma="averiaTipo3" texto="Avería tipo 3 · Grave" />
                            </div>
                            <ItemLeyenda forma="bloqueo" texto="Tramo bloqueado" />
                            <ItemLeyenda forma="mantenimiento" texto="En mantenimiento" />
                            <LineaLeyenda texto="Ruta real del envío" />
                            <LineaLeyenda texto="Ruta estimada" discontinua />
                            <span className="col-span-2 text-texto2">Punteado sobre bloqueo: tramo previsto, aún no transitable.</span>
                            <div className="flex items-center gap-1.5 text-texto2 whitespace-nowrap">
                <span className="w-6 h-5 flex items-center justify-center">
                  <span className="w-[18px] h-[18px] rounded-full border border-texto bg-panel2 text-[10px] font-mono text-texto flex items-center justify-center">
                    3
                  </span>
                </span>
                                Unidades en un nodo
                            </div>
                        </div>
                    </>
                )}
            </div>

            {/* Controles del mapa */}
            <div className="absolute left-2.5 bottom-2.5 z-10 flex items-end gap-2">
                <button
                    onClick={encuadrar}
                    disabled={zoom === 1}
                    title={zoom === 1 ? 'El mapa ya muestra la ciudad completa' : 'Volver a mostrar la ciudad completa'}
                    className="bg-panel/95 border border-borde rounded px-2 py-1.5 text-xs text-texto flex items-center gap-1.5 disabled:text-texto2 disabled:cursor-not-allowed"
                >
                    <IconoEncuadrar tamano={14} /> Ciudad completa
                </button>
                <div className="flex gap-1">
                    <BotonZoom
                        etiqueta="Acercar"
                        simbolo="+"
                        alPulsar={acercar}
                        motivoBloqueo={zoom >= ZOOM_MAXIMO ? 'El mapa ya está en el zoom máximo' : null}
                    />
                    <BotonZoom
                        etiqueta="Alejar"
                        simbolo="−"
                        alPulsar={alejar}
                        motivoBloqueo={zoom === 1 ? 'El mapa ya muestra la ciudad completa' : null}
                    />
                </div>
            </div>

            {/* Coordenadas del cursor */}
            <div className="absolute right-2.5 bottom-2.5 z-10 bg-panel/95 border border-borde rounded px-2.5 py-1 font-mono text-xs text-texto">
                {cursorKm ? `x ${cursorKm.x} · y ${cursorKm.y} km` : 'x — · y —'}
            </div>

            {vehiculoFicha && posicionFicha && (
                <FichaVehiculoMapa
                    vehiculo={vehiculoFicha}
                    catalogo={props.catalogoVehiculos?.find(v => v.idVehiculo === vehiculoFicha.idVehiculo) ?? null}
                    relojSimulado={props.relojSimulado ?? null}
                    puedeGestionar={props.puedeGestionarVehiculos ?? false}
                    posicion={posicionFicha}
                    cerrar={cerrarFichaVehiculo}
                    alActualizado={() => props.alActualizarFlota?.()}
                    alSalir={(destino) => {
                        if (idVehiculoSeleccionado === vehiculoFicha.idVehiculo) return;
                        if (!(destino instanceof Node && contenedorMapaRef.current?.contains(destino))) {
                            setVehiculoHoverOculto(vehiculoFicha.idVehiculo);
                        }
                    }}
                />
            )}

            {hover && hover.objetivo.tipo !== 'vehiculo' && (
                <Tooltip
                    objetivo={hover.objetivo}
                    x={hover.px}
                    y={hover.py}
                    vehiculos={props.vehiculos}
                    almacenes={props.almacenes}
                    pedidos={props.pedidos}
                />
            )}
        </div>
    );
}

function BotonZoom({ etiqueta, simbolo, alPulsar, motivoBloqueo }: {
    etiqueta: string;
    simbolo: string;
    alPulsar: () => void;
    motivoBloqueo: string | null;
}) {
    return (
        <button
            onClick={alPulsar}
            disabled={motivoBloqueo != null}
            aria-label={etiqueta}
            title={motivoBloqueo ?? etiqueta}
            className="w-7 bg-panel/95 border border-borde rounded py-1.5 text-xs font-bold text-texto disabled:text-texto2 disabled:cursor-not-allowed"
        >
            {simbolo}
        </button>
    );
}

function LineaLeyenda({ texto, discontinua = false }: { texto: string; discontinua?: boolean }) {
    return (
        <div className="flex items-center gap-1.5 text-texto2 whitespace-nowrap">
            <svg width={22} height={10} aria-hidden="true">
                <line x1={1} y1={5} x2={21} y2={5} stroke="currentColor" strokeWidth={2.4} strokeDasharray={discontinua ? '5 4' : undefined} />
            </svg>
            {texto}
        </div>
    );
}

function ItemLeyenda({ forma, color, texto, tamano = 22 }: { forma: Parameters<typeof IconoMapaSvg>[0]['forma']; color?: string; texto: string; tamano?: number }) {
    return (
        <div className="flex items-center gap-1.5 text-texto2 text-[11px] leading-tight">
            <IconoMapaSvg forma={forma} color={color} tamano={tamano} />
            {texto}
        </div>
    );
}

function Tooltip({
                     objetivo,
                     x,
                     y,
                     vehiculos,
                     almacenes,
                     pedidos,
                 }: {
    objetivo: Objetivo;
    x: number;
    y: number;
    vehiculos: VehiculoSnapshot[];
    almacenes: AlmacenOperativo[];
    pedidos: PedidoOperativo[];
}) {
    const estilo = { left: x + 14, top: y + 14 };
    const clase =
        'absolute z-30 pointer-events-none max-w-[300px] bg-[#0d1729] border border-mint rounded-lg px-3 py-2 text-xs shadow-2xl';

    if (objetivo.tipo === 'vehiculo') {
        const v = vehiculos.find((u) => u.idVehiculo === objetivo.id);
        if (!v) return null;
        const tipo = tipoDesdeCodigo(v.idVehiculo);
        return (
            <div className={clase} style={estilo}>
                <div className="font-mono font-semibold text-sm text-texto mb-1">{v.idVehiculo}</div>
                <Tabla
                    filas={[
                        ['Tipo', tipo ? ETIQUETA_TIPO[tipo] : NO_DISPONIBLE],
                        ['Estado', etiquetaEstadoVehiculo(v.estado)],
                        ['Carga a bordo', `${formatoEntero(v.cargaActualPaquetes ?? 0)} / ${formatoEntero(v.capacidadPaquetes ?? 0)} paquetes`],
                        ['Pedido objetivo', v.pedidoObjetivo != null ? String(v.pedidoObjetivo) : 'Sin pedido asignado'],
                        ['Coordenadas', formatoCoordenada(v.x, v.y)],
                        ['Camino pendiente', formatoKm(longitudCaminoKm(v, v.caminoActual))],
                    ]}
                    mono={[false, false, true, v.pedidoObjetivo != null, true, true]}
                />
            </div>
        );
    }

    if (objetivo.tipo === 'pedido') {
        const p = pedidos.find(p => p.idPedido === objetivo.id);
        if (!p) return null;
        return <div className={clase} style={estilo}>
            <strong className="text-sm text-texto">Pedido #{p.idPedido}</strong>
            <Tabla filas={[
                ['Estado', p.estado], ['Cantidad', `${p.cantidadQq} paquetes`],
                ['Prioridad', p.prioridad], ['Ubicación', formatoCoordenada(p.ubicacionX, p.ubicacionY)],
            ]} mono={[false, true, false, true]} />
        </div>;
    }

    if (objetivo.tipo === 'almacen') {
        const a = almacenes.find((al) => al.idAlmacen === objetivo.id);
        if (!a) return null;
        return (
            <div className={clase} style={estilo}>
                <div className="font-semibold text-sm text-texto mb-1">Almacén {a.nombre}</div>
                <Tabla
                    filas={[
                        ['Coordenadas', formatoCoordenada(a.ubicacionX, a.ubicacionY)],
                        ['Stock', a.stockActual == null ? 'Ilimitado' : formatoEntero(a.stockActual)],
                        ['Unidades dentro', '0'],
                    ]}
                    mono={[true, true, true]}
                />
            </div>
        );
    }

    const almacen = objetivo.idAlmacen ? almacenes.find((a) => a.idAlmacen === objetivo.idAlmacen) : null;
    const porTipo = new Map<string, number>();
    for (const id of objetivo.ids) {
        const t = tipoDesdeCodigo(id);
        const k = t ? ETIQUETA_TIPO[t] : 'Otro';
        porTipo.set(k, (porTipo.get(k) ?? 0) + 1);
    }
    return (
        <div className={clase} style={estilo}>
            <div className="font-semibold text-sm text-texto mb-1">
                {almacen ? `Almacén ${almacen.nombre}` : 'Nodo con varias unidades'}{' '}
                <span className="font-mono text-texto2">{formatoCoordenada(objetivo.x, objetivo.y)}</span>
            </div>
            <p className="text-texto2 mb-1">
                <span className="font-mono text-texto">{objetivo.ids.length}</span> unidades{' '}
                {almacen ? 'dentro del almacén' : 'en este nodo'}:{' '}
                {[...porTipo].map(([k, n]) => `${n} ${k.toLowerCase()}`).join(', ')}.
            </p>
            {almacen && (
                <p className="text-texto2 mb-1">
                    Stock: <span className="font-mono text-texto">{almacen.stockActual == null ? 'ilimitado' : formatoEntero(almacen.stockActual)}</span>
                </p>
            )}
            <p className="font-mono text-texto leading-relaxed break-words">{objetivo.ids.join(' ')}</p>
            <p className="text-texto2 mt-1">Haga clic para ver el detalle de cada unidad.</p>
        </div>
    );
}

function Tabla({ filas, mono }: { filas: Array<[string, string]>; mono: boolean[] }) {
    return (
        <table className="border-collapse">
            <tbody>
            {filas.map(([k, v], i) => (
                <tr key={k}>
                    <td className="text-texto2 pr-3 py-0.5 align-top whitespace-nowrap">{k}</td>
                    <td className={`py-0.5 text-texto ${mono[i] ? 'font-mono' : ''}`}>{v}</td>
                </tr>
            ))}
            </tbody>
        </table>
    );
}