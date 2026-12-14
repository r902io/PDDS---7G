import { useEffect, useMemo, useState, type FormEvent } from 'react';
import type {
  BloqueoRespuesta,
  CrearBloqueoRequest,
  FechaHoraLocal,
  PedidoOperativo,
  PuntoSimulacion,
  TipoPrioridad,
} from '../../types/api';
import { apiFetch, textoError } from '../../services/apiClient';
import { Modal } from '../ui/Modal';
import { Boton } from '../ui/Boton';

export type TipoRegistro = 'PEDIDO' | 'BLOQUEO';

interface Props {
  isOpen: boolean;
  onClose: () => void;
  relojSimulado: FechaHoraLocal | null;
  finSimulacion: FechaHoraLocal | null;
  dimensiones: { anchoKm: number; altoKm: number };
  tipoInicial: TipoRegistro;
  coordenadaPedido: PuntoSimulacion | null;
  verticesBloqueo: PuntoSimulacion[];
  alSolicitarCapturaPedido: () => void;
  alSolicitarCapturaBloqueo: () => void;
  alLimpiarCoordenadaPedido: () => void;
  alLimpiarVerticesBloqueo: () => void;
  alRegistrado: (tipo: TipoRegistro) => void;
}

const CAMPO = 'w-full rounded-md border border-borde bg-bg px-3 py-2 text-sm text-texto outline-none focus:border-mint';
const ETIQUETA = 'mb-1 block text-xs font-semibold text-texto2';
const PLAZOS: Array<{ horas: number; prioridad: TipoPrioridad }> = [
  { horas: 36, prioridad: 'REGULAR_36H' },
  { horas: 18, prioridad: 'PRIORIZADO_18H' },
  { horas: 12, prioridad: 'PRIORIZADO_12H' },
  { horas: 8, prioridad: 'PRIORIZADO_8H' },
  { horas: 4, prioridad: 'PRIORIZADO_4H' },
];

function partesFechaHoraLocal(fecha: string): [number, number, number, number, number, number] | null {
  const normalizada = fecha.replace(' ', 'T').replace(/Z$/, '');
  const match = normalizada.match(/^(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2}))?/);
  if (!match) return null;
  return [Number(match[1]), Number(match[2]), Number(match[3]), Number(match[4]), Number(match[5]), Number(match[6] ?? 0)];
}

function formatearFechaHoraLocal(fecha: Date): string {
  const dos = (n: number) => String(n).padStart(2, '0');
  return `${fecha.getFullYear()}-${dos(fecha.getMonth() + 1)}-${dos(fecha.getDate())}T${dos(fecha.getHours())}:${dos(fecha.getMinutes())}`;
}

function redondearAlSiguienteMinuto(fecha: string | null | undefined): string {
  if (!fecha) return '';
  const partes = partesFechaHoraLocal(fecha);
  if (!partes) return '';
  const [anio, mes, dia, hora, minuto, segundo] = partes;
  const instante = new Date(anio, mes - 1, dia, hora, minuto, segundo, 0);
  if (!Number.isFinite(instante.getTime())) return '';
  if (segundo > 0) instante.setMinutes(instante.getMinutes() + 1);
  instante.setSeconds(0, 0);
  return formatearFechaHoraLocal(instante);
}

function fechaHoraNavegador(): string {
  const ahora = new Date();
  const dos = (n: number) => String(n).padStart(2, '0');
  return `${ahora.getFullYear()}-${dos(ahora.getMonth() + 1)}-${dos(ahora.getDate())}T${dos(ahora.getHours())}:${dos(ahora.getMinutes())}`;
}

function sumarHorasFechaLocal(fecha: string, horas: number): string {
  const partes = partesFechaHoraLocal(fecha);
  if (!partes) return '';
  const [anio, mes, dia, hora, minuto, segundo] = partes;
  const instante = new Date(anio, mes - 1, dia, hora, minuto, segundo, 0);
  if (!Number.isFinite(instante.getTime())) return '';
  instante.setHours(instante.getHours() + horas);
  return formatearFechaHoraLocal(instante);
}

function fechaHoraLocalValida(fecha: string): boolean {
  const partes = partesFechaHoraLocal(fecha);
  if (!partes) return false;
  const [anio, mes, dia, hora, minuto, segundo] = partes;
  const instante = new Date(anio, mes - 1, dia, hora, minuto, segundo, 0);
  return Number.isFinite(instante.getTime())
    && instante.getFullYear() === anio
    && instante.getMonth() === mes - 1
    && instante.getDate() === dia
    && instante.getHours() === hora
    && instante.getMinutes() === minuto;
}

function comoFechaHoraApi(fecha: string): FechaHoraLocal {
  return `${fecha}:00`;
}

function rutaBloqueoValida(vertices: PuntoSimulacion[]): boolean {
  if (vertices.length < 2) return false;
  for (let i = 1; i < vertices.length; i++) {
    const anterior = vertices[i - 1];
    const actual = vertices[i];
    if (anterior.x === actual.x && anterior.y === actual.y) return false;
    if (anterior.x !== actual.x && anterior.y !== actual.y) return false;
  }
  return true;
}

export function RegistrarEnMapaModal({
  isOpen,
  onClose,
  relojSimulado,
  finSimulacion,
  dimensiones,
  tipoInicial,
  coordenadaPedido,
  verticesBloqueo,
  alSolicitarCapturaPedido,
  alSolicitarCapturaBloqueo,
  alLimpiarCoordenadaPedido,
  alLimpiarVerticesBloqueo,
  alRegistrado,
}: Props) {
  const tipo = tipoInicial;
  const [cliente, setCliente] = useState('');
  const [cantidad, setCantidad] = useState('');
  const [plazoHoras, setPlazoHoras] = useState('36');
  const [fechaIngresoPedido, setFechaIngresoPedido] = useState('');
  const [x, setX] = useState('');
  const [y, setY] = useState('');
  const [inicioBloqueo, setInicioBloqueo] = useState('');
  const [finBloqueo, setFinBloqueo] = useState('');
  const [guardando, setGuardando] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [exito, setExito] = useState<string | null>(null);

  useEffect(() => {
    setCliente('');
    setCantidad('');
    setPlazoHoras('36');
    const ingresoDefecto = redondearAlSiguienteMinuto(relojSimulado)
      || fechaHoraNavegador();
    setFechaIngresoPedido(ingresoDefecto);
    setX('');
    setY('');
    const inicioDefecto = redondearAlSiguienteMinuto(relojSimulado)
      || fechaHoraNavegador();
    setInicioBloqueo(inicioDefecto);
    setFinBloqueo(sumarHorasFechaLocal(inicioDefecto, 4));
    setError(null);
    setExito(null);
  }, [tipoInicial]);

  useEffect(() => {
    if (!isOpen) return;
    setError(null);
    setExito(null);
  }, [isOpen]);

  useEffect(() => {
    if (!coordenadaPedido) return;
    setX(String(coordenadaPedido.x));
    setY(String(coordenadaPedido.y));
  }, [coordenadaPedido]);

  const coordenadaValida = useMemo(() => {
    const px = Number(x), py = Number(y);
    return Number.isInteger(px) && Number.isInteger(py)
      && px >= 0 && px <= dimensiones.anchoKm
      && py >= 0 && py <= dimensiones.altoKm;
  }, [x, y, dimensiones.anchoKm, dimensiones.altoKm]);

  const cantidadValida = Number.isInteger(Number(cantidad)) && Number(cantidad) > 0 && Number(cantidad) <= 100_000;
  const plazo = PLAZOS.find(p => p.horas === Number(plazoHoras));
  const ingresoMinimo = redondearAlSiguienteMinuto(relojSimulado) || fechaHoraNavegador();
  const ingresoMaximo36h = sumarHorasFechaLocal(ingresoMinimo, 36);
  const finSimulacionInput = redondearAlSiguienteMinuto(finSimulacion);
  const ingresoMaximo = finSimulacionInput && finSimulacionInput < ingresoMaximo36h
    ? finSimulacionInput : ingresoMaximo36h;
  const ingresoFechaValida = fechaHoraLocalValida(fechaIngresoPedido)
    && fechaIngresoPedido >= ingresoMinimo
    && fechaIngresoPedido <= ingresoMaximo;
  const pedidoProgramado = ingresoFechaValida && fechaIngresoPedido > ingresoMinimo;
  const bloqueoValido = rutaBloqueoValida(verticesBloqueo);
  const inicioFechaValida = fechaHoraLocalValida(inicioBloqueo);
  const finFechaValida = fechaHoraLocalValida(finBloqueo);
  const finPosteriorAlInicio = inicioFechaValida && finFechaValida && finBloqueo > inicioBloqueo;
  // Se permite registrar bloqueos con inicio anterior al reloj simulado.
  // Solo se validan fechas existentes y que el fin sea posterior al inicio.
  const bloqueoFechasValidas = inicioFechaValida && finFechaValida && finPosteriorAlInicio;

  const motivoFechasBloqueo = !inicioBloqueo
    ? 'Completa la fecha y hora de inicio.'
    : !inicioFechaValida
      ? 'La fecha y hora de inicio no son válidas.'
      : !finBloqueo
        ? 'Completa la fecha y hora de fin.'
        : !finFechaValida
          ? 'La fecha y hora de fin no son válidas.'
          : !finPosteriorAlInicio
            ? 'La fecha y hora de fin debe ser posterior al inicio.'
            : 'Fechas válidas.';

  const registrar = async (e: FormEvent) => {
    e.preventDefault();
    setError(null);
    setExito(null);
    setGuardando(true);
    try {
      if (tipo === 'PEDIDO') {
        if (!cliente.trim() || cliente.trim().length > 20) throw new Error('El identificador del cliente debe tener entre 1 y 20 caracteres.');
        if (!cantidadValida) throw new Error('La cantidad debe ser un número entero entre 1 y 100000.');
        if (!plazo || !coordenadaValida) throw new Error('Completa el plazo y una ubicación válida dentro del mapa.');
        if (!ingresoFechaValida) throw new Error('La fecha de ingreso debe estar entre el reloj simulado y las próximas 36 horas, sin superar el fin de la simulación.');
        const creado = await apiFetch<PedidoOperativo>('/api/pedidos/manual', {
          metodo: 'POST',
          cuerpo: {
            idCliente: cliente.trim(),
            cantidadQq: Number(cantidad),
            prioridad: plazo.prioridad,
            x: Number(x),
            y: Number(y),
            fechaLlegada: comoFechaHoraApi(fechaIngresoPedido),
          },
        });
        setExito(pedidoProgramado
          ? `Pedido #${creado.idPedido} programado para ingresar el ${fechaIngresoPedido.replace('T', ' ')}.`
          : `Pedido #${creado.idPedido} registrado correctamente.`);
        alRegistrado('PEDIDO');
      } else {
        if (!bloqueoFechasValidas || !bloqueoValido) {
          throw new Error(!bloqueoValido ? 'El trazado no es válido: selecciona al menos dos puntos consecutivos alineados en una misma calle.' : motivoFechasBloqueo);
        }
        const creado = await apiFetch<BloqueoRespuesta>('/api/bloqueos', {
          metodo: 'POST',
          cuerpo: {
            inicio: comoFechaHoraApi(inicioBloqueo),
            fin: comoFechaHoraApi(finBloqueo),
            vertices: verticesBloqueo,
          } satisfies CrearBloqueoRequest,
        });
        setExito(`Bloqueo #${creado.idIncidencia} registrado correctamente.`);
        alRegistrado('BLOQUEO');
      }
    } catch (e) {
      setError(textoError(e));
    } finally {
      setGuardando(false);
    }
  };


  return (
    <Modal
      isOpen={isOpen}
      onClose={onClose}
      titulo={tipo === 'PEDIDO' ? 'Registrar pedido' : 'Registrar bloqueo'}
      subtitulo={tipo === 'PEDIDO' ? 'Registra un nuevo pedido en la operación.' : 'Define el tramo de calle que estará bloqueado.'}
      tamano="ancho"
    >
      <form onSubmit={registrar} className="space-y-3">
        {tipo === 'PEDIDO' && (
          <>
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
              <label>
                <span className={ETIQUETA}>Cliente</span>
                <input className={CAMPO} value={cliente} onChange={e => setCliente(e.target.value)} placeholder="Ej. c9985" maxLength={20} required />
              </label>
              <label>
                <span className={ETIQUETA}>Cantidad (paquetes)</span>
                <input className={CAMPO} type="number" min="1" max="100000" step="1" value={cantidad} onChange={e => setCantidad(e.target.value)} placeholder="Ej. 90" required />
              </label>
            </div>
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
              <label>
                <span className={ETIQUETA}>Plazo de entrega</span>
                <select className={CAMPO} value={plazoHoras} onChange={e => setPlazoHoras(e.target.value)}>
                  {PLAZOS.map(p => <option key={p.horas} value={p.horas}>{p.horas} horas</option>)}
                </select>
              </label>
              <label>
                <span className={ETIQUETA}>Fecha y hora de ingreso</span>
                <input
                  className={CAMPO}
                  type="datetime-local"
                  step="60"
                  min={ingresoMinimo}
                  max={ingresoMaximo}
                  value={fechaIngresoPedido}
                  onChange={e => setFechaIngresoPedido(e.target.value)}
                  required
                />
              </label>
            </div>
            <p className="text-[11px] text-texto2">
              Puedes registrar pedidos para el momento actual o programarlos hasta 36 horas después. Los pedidos programados se consideran en la previsión, pero no se despachan antes de su ingreso.
            </p>
            <div className="rounded-lg border border-borde bg-panel p-3 space-y-2">
              <div className="flex items-center justify-between gap-2">
                <span className="text-xs font-semibold text-texto">Ubicación del cliente</span>
                <Boton type="button" variant="secundario" onClick={alSolicitarCapturaPedido}>Elegir en el mapa</Boton>
              </div>
              <div className="grid grid-cols-2 gap-3">
                <label>
                  <span className={ETIQUETA}>X (km)</span>
                  <input className={CAMPO} type="number" min="0" max={dimensiones.anchoKm} step="1" value={x} onChange={e => { setX(e.target.value); alLimpiarCoordenadaPedido(); }} placeholder="65" required />
                </label>
                <label>
                  <span className={ETIQUETA}>Y (km)</span>
                  <input className={CAMPO} type="number" min="0" max={dimensiones.altoKm} step="1" value={y} onChange={e => { setY(e.target.value); alLimpiarCoordenadaPedido(); }} placeholder="47" required />
                </label>
              </div>
              <p className="text-[11px] text-texto2">Puedes escribir las coordenadas o cerrar este formulario temporalmente y seleccionar un nodo del mapa.</p>
            </div>
          </>
        )}


        {tipo === 'BLOQUEO' && (
          <>
            <div className="flex items-center justify-between gap-3">
              <div>
                <span className={ETIQUETA}>Trazado del bloqueo</span>
                <p className="text-xs text-texto2">Marca dos o más nodos consecutivos de una misma calle.</p>
              </div>
              <Boton type="button" variant="secundario" onClick={alSolicitarCapturaBloqueo}>Seleccionar en el mapa</Boton>
            </div>
            <div className="rounded-md border border-borde bg-panel px-3 py-2 text-xs">
              {verticesBloqueo.length === 0 ? <p className="text-texto2">Aún no hay puntos seleccionados.</p> : (
                <div className="flex flex-wrap gap-1.5">
                  {verticesBloqueo.map((p, i) => <span key={`${p.x},${p.y},${i}`} className="rounded border border-borde px-2 py-1 font-mono text-texto">{i + 1}. ({p.x}, {p.y})</span>)}
                </div>
              )}
              <div className="mt-2 flex items-center justify-between gap-2">
                <span className={bloqueoValido ? 'text-mint' : 'text-texto2'}>{bloqueoValido ? 'Trazado válido' : verticesBloqueo.length === 0 ? 'Selecciona al menos 2 puntos de la calle.' : verticesBloqueo.length === 1 ? 'Falta seleccionar un segundo punto.' : 'Hay un tramo diagonal o un punto repetido; deshaz el último punto.'}</span>
                <button type="button" className="text-azul underline" onClick={alLimpiarVerticesBloqueo}>Limpiar puntos</button>
              </div>
            </div>
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
              <label>
                <span className={ETIQUETA}>Fecha y hora de inicio</span>
                <input
                  className={CAMPO}
                  type="datetime-local"
                  step="60"
                  value={inicioBloqueo}
                  onChange={e => {
                    const nuevoInicio = e.target.value;
                    setInicioBloqueo(nuevoInicio);
                    if (nuevoInicio && finBloqueo && finBloqueo <= nuevoInicio) {
                      setFinBloqueo(sumarHorasFechaLocal(nuevoInicio, 4));
                    }
                  }}
                  required
                />
              </label>
              <label>
                <span className={ETIQUETA}>Fecha y hora de fin</span>
                <input
                  className={CAMPO}
                  type="datetime-local"
                  step="60"
                  min={inicioBloqueo || undefined}
                  value={finBloqueo}
                  onChange={e => setFinBloqueo(e.target.value)}
                  required
                />
              </label>
            </div>
            <p
              role="status"
              aria-live="polite"
              className={`text-[11px] ${bloqueoFechasValidas ? 'text-mint' : 'text-ambar'}`}
            >
              {bloqueoFechasValidas ? 'Fechas válidas.' : motivoFechasBloqueo}
            </p>
          </>
        )}

        {error && <p role="alert" className="rounded-md border border-rojo/50 bg-rojo/10 px-3 py-2 text-xs text-rojo">{error}</p>}
        {exito && <p role="status" className="rounded-md border border-mint/40 bg-mint/10 px-3 py-2 text-xs text-mint">{exito}</p>}

        <div className="flex justify-end gap-2 border-t border-borde pt-3">
          <Boton type="button" variant="secundario" onClick={onClose} disabled={guardando}>Cerrar</Boton>
          <Boton
            type="submit"
            disabled={guardando || (tipo === 'PEDIDO' && (!cliente.trim() || !cantidadValida || !coordenadaValida || !plazo)) || (tipo === 'BLOQUEO' && (!bloqueoValido || !bloqueoFechasValidas))}
            disabledReason={tipo === 'BLOQUEO' ? (!bloqueoValido ? 'El trazado requiere al menos dos puntos consecutivos alineados.' : motivoFechasBloqueo) : undefined}
          >
            {guardando ? 'Registrando…' : `Registrar ${tipo === 'PEDIDO' ? 'pedido' : 'bloqueo'}`}
          </Boton>
        </div>
      </form>
    </Modal>
  );
}
