import { useEffect, useMemo, useRef, useState, type ChangeEvent, type FormEvent } from 'react';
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

type PedidoDesdeArchivo = {
  linea: number;
  x: number;
  y: number;
  cliente: string;
  cantidad: number;
  plazoHoras: number;
};

type LecturaArchivoPedidos = {
  nombre: string;
  pedidos: PedidoDesdeArchivo[];
  errores: string[];
};

const FORMATO_ARCHIVO_PEDIDOS =
  'ubicacion;cliente;cantidad;plazo\n69,49;c9999;90;36\n68,49;c9998;90;36';

function analizarArchivoPedidos(
  contenido: string,
  dimensiones: { anchoKm: number; altoKm: number },
): Omit<LecturaArchivoPedidos, 'nombre'> {
  const lineas = contenido.replace(/^\uFEFF/, '').split(/\r?\n/);
  const pedidos: PedidoDesdeArchivo[] = [];
  const errores: string[] = [];
  let primeraLineaConDatos = true;

  lineas.forEach((linea, indice) => {
    const limpia = linea.trim();
    if (!limpia) return;

    const columnas = limpia.split(';').map(valor => valor.trim().replace(/^"(.*)"$/, '$1'));
    if (primeraLineaConDatos && columnas[0]?.toLowerCase() === 'ubicacion') {
      primeraLineaConDatos = false;
      return;
    }
    primeraLineaConDatos = false;

    if (columnas.length !== 4) {
      errores.push(`Línea ${indice + 1}: se esperaban 4 campos separados por punto y coma.`);
      return;
    }

    const [ubicacion, cliente, cantidadTexto, plazoTexto] = columnas;
    const coordenadas = ubicacion.split(',').map(valor => valor.trim());
    if (coordenadas.length !== 2) {
      errores.push(`Línea ${indice + 1}: la ubicación debe tener el formato X,Y (por ejemplo, 69,49).`);
      return;
    }

    const x = Number(coordenadas[0]);
    const y = Number(coordenadas[1]);
    const cantidad = Number(cantidadTexto);
    const plazoHoras = Number(plazoTexto);
    const erroresLinea: string[] = [];

    if (!Number.isInteger(x) || !Number.isInteger(y)
      || x < 0 || x > dimensiones.anchoKm || y < 0 || y > dimensiones.altoKm) {
      erroresLinea.push(`ubicación fuera del mapa (X: 0–${dimensiones.anchoKm}, Y: 0–${dimensiones.altoKm})`);
    }
    if (!cliente || cliente.length > 20) erroresLinea.push('cliente debe tener entre 1 y 20 caracteres');
    if (!Number.isInteger(cantidad) || cantidad < 1 || cantidad > 100_000) {
      erroresLinea.push('cantidad debe ser un entero entre 1 y 100000');
    }
    if (!PLAZOS.some(plazo => plazo.horas === plazoHoras)) {
      erroresLinea.push('plazo debe ser 4, 8, 12, 18 o 36 horas');
    }

    if (erroresLinea.length) {
      errores.push(`Línea ${indice + 1}: ${erroresLinea.join('; ')}.`);
      return;
    }

    pedidos.push({ linea: indice + 1, x, y, cliente, cantidad, plazoHoras });
  });

  if (pedidos.length === 0 && errores.length === 0) {
    errores.push('El archivo no contiene pedidos para registrar.');
  }
  return { pedidos, errores };
}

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
  const [archivoPedidos, setArchivoPedidos] = useState<LecturaArchivoPedidos | null>(null);
  const [leyendoArchivo, setLeyendoArchivo] = useState(false);
  const inputArchivoRef = useRef<HTMLInputElement | null>(null);
  const fechaIngresoEditadaRef = useRef(false);

  useEffect(() => {
    fechaIngresoEditadaRef.current = false;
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
    setArchivoPedidos(null);
    if (inputArchivoRef.current) inputArchivoRef.current.value = '';
  }, [tipoInicial]);

  useEffect(() => {
    if (!isOpen) {
      fechaIngresoEditadaRef.current = false;
      setArchivoPedidos(null);
      if (inputArchivoRef.current) inputArchivoRef.current.value = '';
      return;
    }
    setError(null);
    setExito(null);
  }, [isOpen]);

  // Mientras el usuario no edite la fecha, mantenerla sincronizada con el
  // reloj de la simulación. Así el pedido ingresa como una llegada actual,
  // aunque el modal permanezca abierto mientras avanza el tiempo simulado.
  useEffect(() => {
    if (!isOpen || tipoInicial !== 'PEDIDO' || fechaIngresoEditadaRef.current) return;
    const fechaActualSimulada = redondearAlSiguienteMinuto(relojSimulado);
    if (fechaActualSimulada) setFechaIngresoPedido(fechaActualSimulada);
  }, [isOpen, tipoInicial, relojSimulado]);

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
  const archivoListo = Boolean(archivoPedidos
    && archivoPedidos.pedidos.length > 0
    && archivoPedidos.errores.length === 0);

  async function leerArchivoPedidos(e: ChangeEvent<HTMLInputElement>) {
    const archivo = e.target.files?.[0];
    if (!archivo) return;
    setError(null);
    setExito(null);
    setLeyendoArchivo(true);
    try {
      if (!/\.(txt|csv)$/i.test(archivo.name)) {
        throw new Error('Selecciona un archivo con extensión .txt o .csv.');
      }
      const contenido = await archivo.text();
      const resultado = analizarArchivoPedidos(contenido, dimensiones);
      setArchivoPedidos({ nombre: archivo.name, ...resultado });
    } catch (e) {
      setArchivoPedidos(null);
      setError(`${textoError(e)}\nFormato esperado:\n${FORMATO_ARCHIVO_PEDIDOS}`);
    } finally {
      setLeyendoArchivo(false);
    }
  }

  function limpiarArchivoPedidos() {
    setArchivoPedidos(null);
    if (inputArchivoRef.current) inputArchivoRef.current.value = '';
  }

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
        if (archivoPedidos) {
          if (!archivoListo) throw new Error('Corrige los errores del archivo antes de registrar los pedidos.');
          const pedidosLote = archivoPedidos.pedidos.map(pedido => {
            const prioridadPedido = PLAZOS.find(p => p.horas === pedido.plazoHoras);
            if (!prioridadPedido) {
              throw new Error(`Línea ${pedido.linea}: plazo no válido.`);
            }
            return {
              idCliente: pedido.cliente,
              cantidadQq: pedido.cantidad,
              prioridad: prioridadPedido.prioridad,
              x: pedido.x,
              y: pedido.y,
            };
          });

          // Una sola petición: el backend captura el reloj simulado una vez
          // para todas las filas y registra el archivo dentro de una transacción.
          const registrados = await apiFetch<PedidoOperativo[]>('/api/pedidos/manual/lote', {
            metodo: 'POST',
            cuerpo: { pedidos: pedidosLote },
          });
          setExito(`${registrados.length} pedidos registrados desde ${archivoPedidos.nombre}.`);
          limpiarArchivoPedidos();
          alRegistrado('PEDIDO');
        } else {
          if (!ingresoFechaValida) throw new Error('La fecha de ingreso debe estar entre el reloj simulado y las próximas 36 horas, sin superar el fin de la operación.');
          if (!cliente.trim() || cliente.trim().length > 20) throw new Error('El identificador del cliente debe tener entre 1 y 20 caracteres.');
          if (!cantidadValida) throw new Error('La cantidad debe ser un número entero entre 1 y 100000.');
          if (!plazo || !coordenadaValida) throw new Error('Completa el plazo y una ubicación válida dentro del mapa.');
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
        }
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
            <div className="rounded-lg border border-borde bg-panel p-3 space-y-2">
              <div>
                <span className="text-xs font-semibold text-texto">Leer pedidos desde archivo</span>
                <p className="text-[11px] text-texto2 mt-1">Selecciona un archivo TXT o CSV. Cada pedido ingresará con el reloj simulado vigente al procesar su fila.</p>
              </div>
              <input
                ref={inputArchivoRef}
                type="file"
                accept=".txt,.csv,text/plain,text/csv"
                onChange={leerArchivoPedidos}
                disabled={guardando || leyendoArchivo}
                className="block w-full text-xs text-texto2 file:mr-3 file:rounded-md file:border file:border-borde file:bg-bg file:px-3 file:py-2 file:text-xs file:font-semibold file:text-texto"
              />
              {leyendoArchivo && <p className="text-xs text-texto2">Leyendo archivo…</p>}
              {archivoPedidos && (
                <div className="space-y-2">
                  <div className="flex items-center justify-between gap-2 text-xs">
                    <span className="text-texto">{archivoPedidos.nombre}: {archivoPedidos.pedidos.length} filas válidas</span>
                    <button type="button" className="text-azul underline" onClick={limpiarArchivoPedidos} disabled={guardando}>Quitar archivo</button>
                  </div>
                  {archivoPedidos.errores.length > 0 && (
                    <div role="alert" className="rounded-md border border-rojo/50 bg-rojo/10 p-2 text-[11px] text-rojo space-y-1">
                      <p>Se encontraron {archivoPedidos.errores.length} errores. No se registrará ninguna fila hasta corregir el archivo.</p>
                      {archivoPedidos.errores.slice(0, 8).map((detalle, i) => <p key={`${i}-${detalle}`}>{detalle}</p>)}
                      {archivoPedidos.errores.length > 8 && <p>Y {archivoPedidos.errores.length - 8} errores más.</p>}
                      <div className="pt-1">
                        <p>Formato esperado:</p>
                        <pre className="mt-1 overflow-x-auto rounded-md bg-bg px-2 py-1.5 text-[10px] text-texto2">{FORMATO_ARCHIVO_PEDIDOS}</pre>
                      </div>
                    </div>
                  )}
                  {archivoPedidos.errores.length === 0 && (
                    <p className="text-[11px] text-mint">Archivo válido. Se registrarán los {archivoPedidos.pedidos.length} pedidos de forma secuencial.</p>
                  )}
                </div>
              )}
            </div>
            <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
              <label>
                <span className={ETIQUETA}>Cliente</span>
                <input className={CAMPO} value={cliente} onChange={e => setCliente(e.target.value)} placeholder="Ej. c9985" maxLength={20} required={!archivoPedidos} />
              </label>
              <label>
                <span className={ETIQUETA}>Cantidad (paquetes)</span>
                <input className={CAMPO} type="number" min="1" max="100000" step="1" value={cantidad} onChange={e => setCantidad(e.target.value)} placeholder="Ej. 90" required={!archivoPedidos} />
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
                <span className={ETIQUETA}>{archivoPedidos ? 'Fecha y hora de ingreso (automática en archivo)' : 'Fecha y hora de ingreso'}</span>
                <input
                  className={CAMPO}
                  type="datetime-local"
                  step="60"
                  min={ingresoMinimo}
                  max={ingresoMaximo}
                  value={fechaIngresoPedido}
                  disabled={Boolean(archivoPedidos)}
                  onChange={e => {
                    fechaIngresoEditadaRef.current = Boolean(e.target.value);
                    setFechaIngresoPedido(e.target.value);
                  }}
                  required
                />
              </label>
            </div>
            <div className="rounded-lg border border-borde bg-panel px-3 py-2">
              <div className="grid grid-cols-1 items-end gap-2 md:grid-cols-[auto_minmax(0,1fr)_minmax(0,1fr)_auto]">
                <span className="pb-2 text-xs font-semibold text-texto whitespace-nowrap">Ubicación del cliente</span>
                <label className="flex min-w-0 items-center gap-2">
                  <span className="text-xs text-texto2 whitespace-nowrap">X (km)</span>
                  <input className={`${CAMPO} min-w-0 flex-1`} type="number" min="0" max={dimensiones.anchoKm} step="1" value={x} onChange={e => { setX(e.target.value); alLimpiarCoordenadaPedido(); }} placeholder="65" required={!archivoPedidos} />
                </label>
                <label className="flex min-w-0 items-center gap-2">
                  <span className="text-xs text-texto2 whitespace-nowrap">Y (km)</span>
                  <input className={`${CAMPO} min-w-0 flex-1`} type="number" min="0" max={dimensiones.altoKm} step="1" value={y} onChange={e => { setY(e.target.value); alLimpiarCoordenadaPedido(); }} placeholder="47" required={!archivoPedidos} />
                </label>
                <Boton type="button" variant="secundario" onClick={alSolicitarCapturaPedido}>Elegir en el mapa</Boton>
              </div>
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

        {error && <p role="alert" className="whitespace-pre-line rounded-md border border-rojo/50 bg-rojo/10 px-3 py-2 text-xs text-rojo">{error}</p>}
        {exito && <p role="status" className="rounded-md border border-mint/40 bg-mint/10 px-3 py-2 text-xs text-mint">{exito}</p>}

        <div className="flex justify-end gap-2 border-t border-borde pt-3">
          <Boton type="button" variant="secundario" onClick={onClose} disabled={guardando}>Cerrar</Boton>
          <Boton
            type="submit"
            disabled={guardando || leyendoArchivo
              || (tipo === 'PEDIDO' && (archivoPedidos
                ? !archivoListo
                : (!cliente.trim() || !cantidadValida || !coordenadaValida || !plazo || !ingresoFechaValida)))
              || (tipo === 'BLOQUEO' && (!bloqueoValido || !bloqueoFechasValidas))}
            disabledReason={tipo === 'PEDIDO'
              ? (archivoPedidos && !archivoListo
                ? 'Selecciona un archivo válido, sin errores y con al menos un pedido.'
                : undefined)
              : (!bloqueoValido ? 'El trazado requiere al menos dos puntos consecutivos alineados.' : motivoFechasBloqueo)}
          >
            {guardando ? 'Registrando…' : tipo === 'PEDIDO'
              ? archivoPedidos ? `Registrar ${archivoPedidos.pedidos.length} pedidos` : 'Registrar pedido'
              : 'Registrar bloqueo'}
          </Boton>
        </div>
      </form>
    </Modal>
  );
}
