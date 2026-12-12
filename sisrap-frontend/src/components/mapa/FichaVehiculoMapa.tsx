import { useState, type FormEvent } from 'react';
import type {
  AveriaVehiculo,
  MantenimientoVehiculo,
  TipoAveria,
  TipoMantenimiento,
  VehiculoOperativo,
  VehiculoSnapshot,
} from '../../types/api';
import { apiFetch, textoError } from '../../services/apiClient';
import { Boton } from '../ui/Boton';
import { Modal } from '../ui/Modal';
import { IconoCerrar, IconoMapaSvg } from '../iconos';
import { formatoEntero, formatoCoordenada, formatoKm, longitudCaminoKm } from '../../utilitarios/formato';
import {
  colorDeVehiculo,
  ETIQUETA_TIPO,
  estaAveriado,
  estaEnMantenimiento,
  etiquetaEstadoVehiculo,
  obtenerFormaAveria,
  tipoDesdeCodigo,
} from '../../utilitarios/vehiculos';

interface Props {
  vehiculo: VehiculoSnapshot;
  catalogo: VehiculoOperativo | null;
  relojSimulado: string | null;
  puedeGestionar: boolean;
  posicion: { left: number; top: number };
  cerrar: () => void;
  alActualizado: () => void;
  alSalir?: (destino: EventTarget | null) => void;
}

function ahoraLocalInput(): string {
  const fecha = new Date();
  fecha.setMinutes(fecha.getMinutes() - fecha.getTimezoneOffset());
  return fecha.toISOString().slice(0, 16);
}

function conSegundos(valor: string): string {
  return valor.length === 16 ? `${valor}:00` : valor;
}

function etiquetaAveria(tipo?: string | null): string {
  const normalizado = String(tipo ?? '').toUpperCase();
  if (normalizado.includes('3') || normalizado.includes('MAYOR')) return 'Tipo 3 · Grave';
  if (normalizado.includes('2') || normalizado.includes('INTERMEDIA')) return 'Tipo 2 · Moderada';
  if (normalizado.includes('1') || normalizado.includes('MENOR')) return 'Tipo 1 · Leve';
  return 'Averiado';
}

export function FichaVehiculoMapa({
  vehiculo,
  catalogo,
  relojSimulado,
  puedeGestionar,
  posicion,
  cerrar,
  alActualizado,
  alSalir,
}: Props) {
  const [modalAveria, setModalAveria] = useState(false);
  const [modalMantenimiento, setModalMantenimiento] = useState(false);
  const [guardando, setGuardando] = useState<'AVERIA' | 'MANTENIMIENTO' | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [mensaje, setMensaje] = useState<string | null>(null);

  const tipo = tipoDesdeCodigo(vehiculo.idVehiculo);
  const capacidad = vehiculo.capacidadPaquetes || catalogo?.capacidadPaquetes || 0;
  const carga = vehiculo.cargaActualPaquetes ?? 0;
  const averiado = estaAveriado(vehiculo.estado);
  const enMantenimiento = estaEnMantenimiento(vehiculo.estado);
  const tipoVisual = averiado
    ? obtenerFormaAveria(vehiculo.tipoAveria)
    : enMantenimiento
      ? 'mantenimiento'
      : tipo === 'MOTO'
        ? 'moto'
        : tipo === 'BICICLETA'
          ? 'bicicleta'
          : 'auto';
  const baseReloj = relojSimulado?.slice(0, 16) || ahoraLocalInput();
  const kmPendientes = longitudCaminoKm(vehiculo, vehiculo.caminoActual);

  const abrirAveria = () => {
    setError(null);
    setMensaje(null);
    setModalAveria(true);
  };
  const abrirMantenimiento = () => {
    setError(null);
    setMensaje(null);
    setModalMantenimiento(true);
  };

  const registrarAveria = async (datos: {
    tipoAveria: TipoAveria;
    fechaOcurrencia: string;
    horaRetornoEstimada: string | null;
  }) => {
    setGuardando('AVERIA');
    setError(null);
    try {
      await apiFetch<AveriaVehiculo>(`/api/vehiculos/${encodeURIComponent(vehiculo.idVehiculo)}/averias`, {
        metodo: 'POST',
        cuerpo: datos,
      });
      setModalAveria(false);
      setMensaje('Avería registrada correctamente.');
      alActualizado();
    } catch (e) {
      setError(textoError(e));
    } finally {
      setGuardando(null);
    }
  };

  const registrarMantenimiento = async (datos: {
    tipo: TipoMantenimiento;
    fechaInicio: string;
    fechaFin: string;
  }) => {
    setGuardando('MANTENIMIENTO');
    setError(null);
    try {
      await apiFetch<MantenimientoVehiculo>(`/api/vehiculos/${encodeURIComponent(vehiculo.idVehiculo)}/mantenimientos`, {
        metodo: 'POST',
        cuerpo: datos,
      });
      setModalMantenimiento(false);
      setMensaje('Mantenimiento programado correctamente.');
      alActualizado();
    } catch (e) {
      setError(textoError(e));
    } finally {
      setGuardando(null);
    }
  };

  const cerrarModalAveria = () => {
    if (guardando !== 'AVERIA') setModalAveria(false);
  };
  const cerrarModalMantenimiento = () => {
    if (guardando !== 'MANTENIMIENTO') setModalMantenimiento(false);
  };

  return (
    <>
      <section
        className="absolute z-30 w-[286px] max-w-[calc(100%-16px)] rounded-xl border border-mint/70 bg-panel/98 shadow-2xl shadow-black/40 backdrop-blur-sm"
        style={{ left: posicion.left, top: posicion.top }}
        aria-label={`Detalle rápido de ${vehiculo.idVehiculo}`}
        data-ficha-vehiculo="true"
        onPointerLeave={(e) => alSalir?.(e.relatedTarget)}
        onPointerDown={(e) => e.stopPropagation()}
        onPointerUp={(e) => e.stopPropagation()}
        onClick={(e) => e.stopPropagation()}
      >
        <div className="flex items-center gap-2 px-3 py-2 border-b border-borde">
          <IconoMapaSvg forma={tipoVisual} color={colorDeVehiculo(vehiculo.idVehiculo)} tamano={23} />
          <div className="min-w-0 flex-1">
            <div className="font-mono text-sm font-semibold text-texto leading-tight">{vehiculo.idVehiculo}</div>
            <div className="text-[11px] text-texto2">{tipo ? ETIQUETA_TIPO[tipo] : 'Vehículo'}</div>
          </div>
          <span className={`text-[10px] rounded px-1.5 py-0.5 font-semibold ${averiado ? 'text-ambar bg-ambar/10' : enMantenimiento ? 'text-[#38bdf8] bg-[#38bdf8]/10' : 'text-mint bg-mint/10'}`}>
            {averiado ? etiquetaAveria(vehiculo.tipoAveria) : etiquetaEstadoVehiculo(vehiculo.estado)}
          </span>
          <button type="button" onClick={cerrar} className="ml-1 p-1 rounded text-texto2 hover:text-texto hover:bg-panel2" aria-label="Cerrar ficha del vehículo">
            <IconoCerrar tamano={15} />
          </button>
        </div>

        <div className="px-3 py-2 text-xs">
          <div className="grid grid-cols-2 gap-x-3 gap-y-1.5">
            <Dato etiqueta="Carga" valor={`${formatoEntero(carga)} / ${formatoEntero(capacidad)} paq`} />
            <Dato etiqueta="Coordenadas" valor={formatoCoordenada(vehiculo.xVisual ?? vehiculo.x, vehiculo.yVisual ?? vehiculo.y)} />
            <Dato etiqueta="Camino pendiente" valor={formatoKm(kmPendientes)} />
            <Dato etiqueta="Pedido objetivo" valor={vehiculo.pedidoObjetivo == null ? 'Sin asignar' : String(vehiculo.pedidoObjetivo)} />
          </div>
          {mensaje && <p role="status" className="mt-2 text-[11px] text-mint">{mensaje}</p>}
          {error && <p role="alert" className="mt-2 rounded-md border border-rojo/40 bg-rojo/10 px-2 py-1.5 text-[11px] text-rojo">{error}</p>}
        </div>

        <div className="flex gap-2 px-3 pb-3">
          <Boton
            type="button"
            variant="secundario"
            className="flex-1 px-2 py-1.5 text-[11px]"
            onClick={abrirAveria}
            disabled={!puedeGestionar || averiado || enMantenimiento || guardando != null}
            disabledReason={!puedeGestionar ? 'Las incidencias solo se registran durante una simulación activa.' : 'La unidad no está disponible para registrar otra avería.'}
          >
            Registrar avería
          </Boton>
          <Boton
            type="button"
            variant="secundario"
            className="flex-1 px-2 py-1.5 text-[11px]"
            onClick={abrirMantenimiento}
            disabled={!puedeGestionar || averiado || enMantenimiento || guardando != null}
            disabledReason={!puedeGestionar ? 'Los mantenimientos se programan durante una simulación activa.' : 'La unidad no está disponible para programar mantenimiento.'}
          >
            Programar mantenimiento
          </Boton>
        </div>
      </section>

      <Modal
        isOpen={modalAveria}
        onClose={cerrarModalAveria}
        titulo="Registrar avería"
        subtitulo={`Vehículo ${vehiculo.idVehiculo}`}
      >
        {error && modalAveria && <p role="alert" className="mb-3 text-xs text-rojo">{error}</p>}
        <FormularioAveria
          relojSim={baseReloj}
          guardando={guardando === 'AVERIA'}
          cancelar={cerrarModalAveria}
          guardar={registrarAveria}
        />
      </Modal>

      <Modal
        isOpen={modalMantenimiento}
        onClose={cerrarModalMantenimiento}
        titulo="Programar mantenimiento"
        subtitulo={`Vehículo ${vehiculo.idVehiculo}`}
      >
        {error && modalMantenimiento && <p role="alert" className="mb-3 text-xs text-rojo">{error}</p>}
        <FormularioMantenimiento
          relojSim={baseReloj}
          guardando={guardando === 'MANTENIMIENTO'}
          cancelar={cerrarModalMantenimiento}
          guardar={registrarMantenimiento}
        />
      </Modal>
    </>
  );
}

function Dato({ etiqueta, valor }: { etiqueta: string; valor: string }) {
  return (
    <div className="min-w-0">
      <div className="text-[10px] uppercase tracking-wide text-texto2">{etiqueta}</div>
      <div className="truncate font-mono text-[11px] text-texto" title={valor}>{valor}</div>
    </div>
  );
}

function FormularioAveria({
  relojSim,
  guardando,
  cancelar,
  guardar,
}: {
  relojSim: string;
  guardando: boolean;
  cancelar: () => void;
  guardar: (datos: { tipoAveria: TipoAveria; fechaOcurrencia: string; horaRetornoEstimada: string | null }) => Promise<void>;
}) {
  const [tipo, setTipo] = useState<TipoAveria>('TIPO1_MENOR');
  const [ocurrencia, setOcurrencia] = useState(relojSim);
  const [error, setError] = useState<string | null>(null);

  const enviar = async (e: FormEvent) => {
    e.preventDefault();
    if (!ocurrencia) {
      setError('Indica cuándo ocurrió la avería.');
      return;
    }
    setError(null);
    await guardar({
      tipoAveria: tipo,
      fechaOcurrencia: conSegundos(ocurrencia),
      // El backend conserva el cálculo automático del retorno según el tipo de avería.
      horaRetornoEstimada: null,
    });
  };

  return (
    <form onSubmit={enviar} className="space-y-3">
      <div className="grid grid-cols-1 sm:grid-cols-2 gap-3 items-end">
        <label className="flex min-w-0 flex-col gap-1 text-xs text-texto2">
          Severidad
          <select value={tipo} onChange={(e) => setTipo(e.target.value as TipoAveria)} className="bg-bg border border-borde rounded-md px-3 py-2 text-sm text-texto focus:outline-none focus:border-mint">
            <option value="TIPO1_MENOR">Tipo 1 · Leve</option>
            <option value="TIPO2_INTERMEDIA">Tipo 2 · Moderada</option>
            <option value="TIPO3_MAYOR">Tipo 3 · Grave</option>
          </select>
        </label>
        <label className="flex min-w-0 flex-col gap-1 text-xs text-texto2">
          Fecha y hora de ocurrencia
          <input type="datetime-local" value={ocurrencia} onChange={(e) => setOcurrencia(e.target.value)} className="bg-bg border border-borde rounded-md px-3 py-2 font-mono text-sm text-texto" required />
        </label>
      </div>
      {error && <p role="alert" className="text-xs text-rojo">{error}</p>}
      <div className="flex justify-end gap-2">
        <Boton type="button" variant="secundario" onClick={cancelar} disabled={guardando}>Cerrar</Boton>
        <Boton type="submit" disabled={guardando}>{guardando ? 'Registrando…' : 'Registrar avería'}</Boton>
      </div>
    </form>
  );
}

function FormularioMantenimiento({
  relojSim,
  guardando,
  cancelar,
  guardar,
}: {
  relojSim: string;
  guardando: boolean;
  cancelar: () => void;
  guardar: (datos: { tipo: TipoMantenimiento; fechaInicio: string; fechaFin: string }) => Promise<void>;
}) {
  const [tipo, setTipo] = useState<TipoMantenimiento>('PREVENTIVO');
  const [inicio, setInicio] = useState(relojSim);
  const [fin, setFin] = useState('');
  const [error, setError] = useState<string | null>(null);

  const enviar = async (e: FormEvent) => {
    e.preventDefault();
    if (!inicio || !fin) {
      setError('Indica la fecha y hora de inicio y fin.');
      return;
    }
    if (fin <= inicio) {
      setError('La fecha de fin debe ser posterior al inicio.');
      return;
    }
    setError(null);
    await guardar({ tipo, fechaInicio: conSegundos(inicio), fechaFin: conSegundos(fin) });
  };

  return (
    <form onSubmit={enviar} className="space-y-4">
      <label className="flex flex-col gap-1 text-xs text-texto2">
        Tipo de mantenimiento
        <select value={tipo} onChange={(e) => setTipo(e.target.value as TipoMantenimiento)} className="bg-bg border border-borde rounded-md px-3 py-2 text-sm text-texto focus:outline-none focus:border-mint">
          <option value="PREVENTIVO">Preventivo</option>
          <option value="CORRECTIVO">Correctivo</option>
        </select>
      </label>
      <div className="grid grid-cols-1 sm:grid-cols-2 gap-3">
        <label className="flex flex-col gap-1 text-xs text-texto2">
          Inicio
          <input type="datetime-local" value={inicio} onChange={(e) => setInicio(e.target.value)} className="bg-bg border border-borde rounded-md px-3 py-2 font-mono text-sm text-texto" />
        </label>
        <label className="flex flex-col gap-1 text-xs text-texto2">
          Fin
          <input type="datetime-local" min={inicio || undefined} value={fin} onChange={(e) => setFin(e.target.value)} className="bg-bg border border-borde rounded-md px-3 py-2 font-mono text-sm text-texto" />
        </label>
      </div>
      {error && <p role="alert" className="text-xs text-rojo">{error}</p>}
      <div className="flex justify-end gap-2">
        <Boton type="button" variant="secundario" onClick={cancelar} disabled={guardando}>Cerrar</Boton>
        <Boton type="submit" disabled={guardando}>{guardando ? 'Guardando…' : 'Programar mantenimiento'}</Boton>
      </div>
    </form>
  );
}
