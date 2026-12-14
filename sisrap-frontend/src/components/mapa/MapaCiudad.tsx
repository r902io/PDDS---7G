import { memo, type ReactNode } from 'react';
import { FiltroFlujoVisual, useSimulacion } from '../../estado/SimulacionContext';
import type { AlmacenOperativo, BloqueoRespuesta, PedidoOperativo, VehiculoSnapshot } from '../../types/api';
import { useMapCanvas, type Dimensiones, type Enfoque, type Objetivo, type Seleccion } from '../../hooks/useMapaOperacion';
import type { PantallaCompleta } from '../../hooks/usePantallaCompleta';
import type { RegistroEnMapa } from '../../hooks/useRegistroEnMapa';
import { ControlesMapa } from './ControlesMapa';
import { LeyendaMapa } from './LeyendaMapa';
import { PuntosElegidos } from './PuntosElegidos';
import {
    formatoCoordenada,
    formatoEntero,
    formatoKm,
    longitudCaminoKm,
    NO_DISPONIBLE,
} from '../../utilitarios/formato';
import {
    ETIQUETA_TIPO,
    etiquetaEstadoVehiculo,
    tipoDesdeCodigo,
} from '../../utilitarios/vehiculos';
import { esIlimitado } from '../../utilitarios/almacenes';
import { etiquetaAveria } from '../../utilitarios/averias';
import type { RutaDestacada } from '../../utilitarios/envios';
import type { CanalReloj } from '../../utilitarios/canalReloj';

interface Props {
    dimensiones: Dimensiones;
    almacenes: AlmacenOperativo[];
    vehiculos: VehiculoSnapshot[];
    corridaId: number | null;
    pedidos: PedidoOperativo[];
    bloqueos: BloqueoRespuesta[];
    seleccion: Seleccion;
    alSeleccionar: (s: Seleccion) => void;
    enfoque: Enfoque | null;
    atenuado: boolean;
    animar: boolean;
    rutasDestacadas?: RutaDestacada[];
    vehiculoVisible?: (vehiculo: VehiculoSnapshot) => boolean;
    canalReloj: CanalReloj;
    pantalla: PantallaCompleta;
    /** Contenido de la ventana "Filtros" y cuántos hay activos. */
    filtros: ReactNode;
    filtrosActivos: number;
    registro: RegistroEnMapa;
}


const SIN_RUTAS: RutaDestacada[] = [];

export const MapaCiudad = memo(function MapaCiudad(props: Props) {
    return <FiltroFlujoVisual visible={props.vehiculoVisible}>
        <MapaCiudadCanvas {...props} />
    </FiltroFlujoVisual>;
});

function MapaCiudadCanvas(props: Props) {
    const { registro } = props;
    const { canvasRef, rutasCanvasRef, vehiculosCanvasRef, almacenesCanvasRef, hover, cursorKm, zoom, encuadrado, proyectarPunto, encuadrar, acercar, alejar, manejadores } = useMapCanvas({
        ...props,
        rutasDestacadas: props.rutasDestacadas ?? SIN_RUTAS,
        modoCapturaCoordenada: registro.capturando,
        alCapturarCoordenada: registro.elegirPunto,
    });

    return (
        <div className="absolute inset-0 overflow-clip bg-bg">

            <canvas
                ref={canvasRef}
                className="absolute inset-0 z-0 block touch-none cursor-crosshair"
                role="img"
                aria-label={`Mapa de la ciudad de ${props.dimensiones.anchoKm} por ${props.dimensiones.altoKm} km con ${props.vehiculos.length} unidades`}
                {...manejadores}
            />

            <canvas ref={rutasCanvasRef} className="absolute inset-0 z-[1] pointer-events-none" aria-hidden="true" />
            <canvas ref={vehiculosCanvasRef} className="absolute inset-0 z-[2] pointer-events-none" aria-hidden="true" />
            <canvas ref={almacenesCanvasRef} className="absolute inset-0 z-[3] pointer-events-none" aria-hidden="true" />
            <PuntosElegidos puntos={registro.puntos.map(proyectarPunto)} unidos={registro.tipo === 'BLOQUEO'} valido={registro.trazadoListo} />

            <ControlesMapa
                zoom={zoom}
                encuadrado={encuadrado}
                encuadrar={encuadrar}
                acercar={acercar}
                alejar={alejar}
                pantalla={props.pantalla}
                leyenda={<LeyendaMapa />}
                filtros={props.filtros}
                filtrosActivos={props.filtrosActivos}
                registrar={registro.abrir}
                motivoSinRegistro={registro.motivoBloqueo}
            />

            {/* Coordenadas del cursor */}
            <div className="pointer-events-none absolute bottom-3 right-3 z-10 rounded-lg border border-borde bg-panel/90 px-2.5 py-1 font-mono text-xs text-texto shadow-lg">
                {cursorKm ? `x ${cursorKm.x} · y ${cursorKm.y} km` : 'x — · y —'}
            </div>

            {hover && (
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
    const reloj = useSimulacion().snapshot?.relojSimulado ?? null;
    const estilo = { left: x + 14, top: y + 14 };
    const clase =
        'absolute z-30 pointer-events-none max-w-[350px] bg-[#0d1729] border border-mint rounded-lg px-3 py-2 text-xs shadow-2xl';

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
                        ['Estado', v.averia ? etiquetaAveria(v.averia, reloj) : etiquetaEstadoVehiculo(v.estado)],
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
                        ['Stock', esIlimitado(a) ? 'Stock ilimitado' : `${formatoEntero(a.stockActual)} de ${formatoEntero(a.capacidadMaxima)} paquetes`],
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
                    Stock: <span className="font-mono text-texto">{esIlimitado(almacen) ? 'ilimitado' : `${formatoEntero(almacen.stockActual)} de ${formatoEntero(almacen.capacidadMaxima)} paquetes`}</span>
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